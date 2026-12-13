// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Hardening unit tests for the open-read-hardening pass (App 7 — Job 7c).
 * Covers zip-bomb caps ([BookReaderStore.readBoundedBytes], bounded parseDocx/parseEpub),
 * URL import normalization ([BookReaderStore.normalizeImportUrl]) and an XXE regression
 * test for both DOCX and EPUB parsing. Small test-only caps are passed explicitly so no
 * test needs to allocate 64+ MiB in RAM.
 */
class BookReaderStoreHardeningTest {

    // ---------- helpers ----------

    private fun makeZip(entries: Map<String, String>): File {
        val f = File.createTempFile("brs-hardening", ".zip")
        ZipOutputStream(f.outputStream().buffered()).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return f
    }

    private fun docxXml(body: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body><w:p><w:r><w:t>$body</w:t></w:r></w:p></w:body></w:document>"

    private val containerXml =
        "<?xml version=\"1.0\"?>\n" +
            "<container version=\"1.0\"><rootfiles>" +
            "<rootfile full-path=\"OEBPS/content.opf\"/></rootfiles></container>"

    private fun opfXml(chapterHref: String): String =
        "<?xml version=\"1.0\"?>\n" +
            "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
            "<metadata><dc:title xmlns:dc=\"http://purl.org/dc/elements/1.1/\">T</dc:title></metadata>" +
            "<manifest><item id=\"c1\" href=\"$chapterHref\" media-type=\"application/xhtml+xml\"/></manifest>" +
            "<spine><itemref idref=\"c1\"/></spine></package>"

    private fun chapterXml(body: String, doctype: String = ""): String =
        "<?xml version=\"1.0\"?>\n" + doctype +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>X</title></head>" +
            "<body><p>$body</p></body></html>"

    // ---------- 1. readBoundedBytes ----------

    @Test
    fun readBoundedBytesSucceedsAtOrBelowCap() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        val exact = BookReaderStore.readBoundedBytes(ByteArrayInputStream(data), 1000L, "test.bin")
        assertEquals(1000, exact.size)
        assertTrue(exact.contentEquals(data))
        // One byte below the cap still passes.
        val under = BookReaderStore.readBoundedBytes(ByteArrayInputStream(data), 1001L, "test.bin")
        assertEquals(1000, under.size)
        // Empty stream is fine.
        assertEquals(0, BookReaderStore.readBoundedBytes(ByteArrayInputStream(ByteArray(0)), 10L, "empty").size)
    }

    @Test
    fun readBoundedBytesThrowsAboveCap() {
        val data = ByteArray(1000) { (it % 251).toByte() }
        val ex = assertFailsWith<IllegalStateException> {
            BookReaderStore.readBoundedBytes(ByteArrayInputStream(data), 999L, "test.bin")
        }
        assertContains(ex.message!!, "test.bin")
        assertContains(ex.message!!, "too large")
        // Chunk-boundary check: cap of exactly one full 8 KB chunk minus one byte.
        val big = ByteArray(8192 * 3 + 5)
        assertFailsWith<IllegalStateException> {
            BookReaderStore.readBoundedBytes(ByteArrayInputStream(big), 8192 * 3, "big.bin")
        }
    }

    // ---------- 2. parseDocx zip-bomb cap ----------

    @Test
    fun parseDocxRejectsEntryOverTestCap() {
        val xml = docxXml("Hello from DOCX")
        assertTrue(xml.length > 100, "test fixture should exceed the 100-byte cap")
        val docx = makeZip(mapOf("word/document.xml" to xml))
        try {
            // Default cap (64 MiB) still parses fine.
            assertEquals(listOf("Hello from DOCX"), BookReaderStore.parseDocx(docx))
            // Small test cap rejects the same entry.
            val ex = assertFailsWith<IllegalStateException> {
                BookReaderStore.parseDocx(docx, maxEntryBytes = 100L)
            }
            assertContains(ex.message!!, "too large")
        } finally {
            docx.delete()
        }
    }

    // ---------- 3. parseEpub zip-bomb caps ----------

    @Test
    fun parseEpubRejectsEntryOverTestCap() {
        val epub = makeZip(mapOf(
            "META-INF/container.xml" to containerXml,
            "OEBPS/content.opf" to opfXml("chapter.xhtml"),
            "OEBPS/chapter.xhtml" to chapterXml("Some chapter text."),
        ))
        try {
            // Default caps still parse fine.
            val (_, _, chapters) = BookReaderStore.parseEpub(epub, "Fallback")
            assertEquals(1, chapters.size)
            // A tiny per-entry cap rejects the very first entry read.
            val ex = assertFailsWith<IllegalStateException> {
                BookReaderStore.parseEpub(epub, "Fallback", maxEntryBytes = 50L)
            }
            assertContains(ex.message!!, "too large")
        } finally {
            epub.delete()
        }
    }

    @Test
    fun parseEpubRejectsWhenTotalExceedsTestCap() {
        val epub = makeZip(mapOf(
            "META-INF/container.xml" to containerXml,
            "OEBPS/content.opf" to opfXml("chapter.xhtml"),
            "OEBPS/chapter.xhtml" to chapterXml("Some chapter text."),
        ))
        try {
            // Each entry is under the per-entry cap, but container.xml + content.opf
            // together exceed the tiny cumulative cap, so parsing must throw.
            val ex = assertFailsWith<IllegalStateException> {
                BookReaderStore.parseEpub(
                    epub, "Fallback",
                    maxEntryBytes = 10_000L,
                    maxTotalBytes = 300L,
                )
            }
            assertContains(ex.message!!, "too large")
        } finally {
            epub.delete()
        }
    }

    // ---------- 4. normalizeImportUrl ----------

    @Test
    fun normalizeImportUrlPrependsHttpsForBareDomains() {
        assertEquals("https://example.com", BookReaderStore.normalizeImportUrl("example.com"))
        assertEquals("https://example.com/path?q=1", BookReaderStore.normalizeImportUrl("  example.com/path?q=1  "))
        // Ports are kept (the colon is a port, not a foreign scheme).
        assertEquals("https://example.com:8080/book", BookReaderStore.normalizeImportUrl("example.com:8080/book"))
    }

    @Test
    fun normalizeImportUrlAcceptsHttpAndHttps() {
        assertEquals("https://example.com/x", BookReaderStore.normalizeImportUrl("https://example.com/x"))
        assertEquals("https://example.com/x", BookReaderStore.normalizeImportUrl("http://example.com/x"))
        // Case-insensitive scheme handling; plain http upgrades to https (Decision 1).
        assertEquals("HTTPS://example.com", BookReaderStore.normalizeImportUrl("HTTPS://example.com"))
        assertEquals("https://EXAMPLE.com", BookReaderStore.normalizeImportUrl("http://EXAMPLE.com"))
        // Loopback hosts stay on http:// (KeyboardMcpServer, ZonosTts, unit-test HTTP servers).
        assertEquals("http://localhost:8080/feed", BookReaderStore.normalizeImportUrl("http://localhost:8080/feed"))
        assertEquals("http://127.0.0.1:9000/book", BookReaderStore.normalizeImportUrl("http://127.0.0.1:9000/book"))
    }

    @Test
    fun normalizeImportUrlRejectsNonHttpSchemesAndBlank() {
        val rejected = listOf(
            "file:///storage/emulated/0/book.epub",
            "ftp://example.com/book.pdf",
            "javascript:alert(1)",
            "content://provider/item/42",
            "",
            "   ",
        )
        for (raw in rejected) {
            val ex = assertFailsWith<IllegalStateException>(
                "should reject: '$raw'",
            ) { BookReaderStore.normalizeImportUrl(raw) }
            assertContains(ex.message!!, "HTTP/HTTPS")
        }
    }

    // ---------- 5. XXE regression ----------

    @Test
    fun xxeExternalEntityIsNotExpandedInDocx() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<!DOCTYPE w:document [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n" +
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:body><w:p><w:r><w:t>Start &xxe; end</w:t></w:r></w:p></w:body></w:document>"
        val docx = makeZip(mapOf("word/document.xml" to xml))
        try {
            val paras = BookReaderStore.parseDocx(docx)
            // Real text survives, but the external entity must NOT leak local file contents.
            assertTrue(paras.isNotEmpty(), "expected the paragraph text to survive")
            for (p in paras) {
                assertFalse(p.contains("root:"), "xxe leaked /etc/passwd contents: $p")
                assertFalse(p.contains("/bin/"), "xxe leaked /etc/passwd contents: $p")
            }
        } finally {
            docx.delete()
        }
    }

    @Test
    fun xxeExternalEntityIsNotExpandedInEpub() {
        val doctype = "<!DOCTYPE html [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
        val epub = makeZip(mapOf(
            "META-INF/container.xml" to containerXml,
            "OEBPS/content.opf" to opfXml("chapter.xhtml"),
            "OEBPS/chapter.xhtml" to chapterXml("Start &xxe; end", doctype = doctype),
        ))
        try {
            val (_, _, chapters) = BookReaderStore.parseEpub(epub, "Fallback")
            assertTrue(chapters.isNotEmpty(), "expected the chapter to be parsed")
            for (ch in chapters) {
                for (p in ch.paragraphs) {
                    assertFalse(p.contains("root:"), "xxe leaked /etc/passwd contents: $p")
                    assertFalse(p.contains("/bin/"), "xxe leaked /etc/passwd contents: $p")
                }
            }
        } finally {
            epub.delete()
        }
    }
}