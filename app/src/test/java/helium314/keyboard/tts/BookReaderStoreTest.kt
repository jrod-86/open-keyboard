// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Safety-net unit tests for [BookReaderStore] before the Open Read hardening pass.
 * Covers text cleaning, RTF/DOCX/EPUB parsing, charset detection, library operations,
 * bookmarks and [ReaderBook] progress math.
 */
@RunWith(RobolectricTestRunner::class)
class BookReaderStoreTest {

    private val ctx: Context
        get() = ApplicationProvider.getApplicationContext()

    // ---------- helpers ----------

    private fun withTempFile(bytes: ByteArray, use: (File) -> Unit) {
        val f = File.createTempFile("brs-test", ".tmp")
        try {
            f.writeBytes(bytes)
            use(f)
        } finally {
            f.delete()
        }
    }

    private fun makeZip(entries: Map<String, String>): File {
        val f = File.createTempFile("brs-zip", ".zip")
        ZipOutputStream(f.outputStream().buffered()).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return f
    }

    // ---------- 1. dehyphenation ----------

    @Test
    fun dehyphenationMergesBrokenWords() {
        val out = BookReaderStore.textToParagraphs("This is some-\nthing that merged")
        assertEquals(listOf("This is something that merged"), out)
    }

    // ---------- 2. page numbers ----------

    @Test
    fun pageNumbersAreDroppedOnlyWhenAsked() {
        val raw = "14\n\nSome body text.\n\n- 14 -\n\nMore text."
        assertEquals(
            listOf("Some body text.", "More text."),
            BookReaderStore.textToParagraphs(raw, dropPageNumbers = true),
        )
        assertEquals(
            listOf("14", "Some body text.", "- 14 -", "More text."),
            BookReaderStore.textToParagraphs(raw, dropPageNumbers = false),
        )
    }

    // ---------- 3. hard-wrap merging & paragraph breaks ----------

    @Test
    fun hardWrapsAreMergedButSentencesAndBlocksBreak() {
        assertEquals(
            listOf("The quick brown fox jumps over the lazy dog."),
            BookReaderStore.textToParagraphs("The quick brown\nfox jumps over\nthe lazy dog."),
        )
        assertEquals(
            listOf("I am done.", "Next line."),
            BookReaderStore.textToParagraphs("I am done.\nNext line."),
        )
        assertEquals(
            listOf("Some intro.", "\u2022 First bullet", "\u2022 Second bullet"),
            BookReaderStore.textToParagraphs("Some intro.\n\u2022 First bullet\n\u2022 Second bullet"),
        )
        assertEquals(
            listOf("Body text here", "Chapter One"),
            BookReaderStore.textToParagraphs("Body text here\nChapter One"),
        )
    }

    // ---------- 4. markdown, dot leaders, control chars, ligatures ----------

    @Test
    fun markdownDotLeadersAndControlCharsAreCleaned() {
        assertEquals(
            listOf("bold and under text"),
            BookReaderStore.textToParagraphs("**bold** and __under__ text"),
        )
        assertEquals(
            listOf("My Heading"),
            BookReaderStore.textToParagraphs("# My Heading"),
        )
        // Dot leaders collapse to a single em dash (U+2014) separator.
        assertEquals(
            listOf("Chapter 1 \u2014 14"),
            BookReaderStore.textToParagraphs("Chapter 1 . . . . . 14"),
        )
        assertEquals(
            listOf("Text more text"),
            BookReaderStore.textToParagraphs("Text\u0001more text"),
        )
        // Soft hyphen, BOM, replacement char and ligature are removed/expanded.
        assertEquals(
            listOf("software"),
            BookReaderStore.textToParagraphs("so\u00ADft\uFEFFware"),
        )
        assertEquals(
            listOf("office document"),
            BookReaderStore.textToParagraphs("of\uFB01ce document"),
        )
        // Private-use PDF icon glyph removed.
        assertEquals(
            listOf("iconhere"),
            BookReaderStore.textToParagraphs("icon\uE000here"),
        )
        assertEquals(emptyList<String>(), BookReaderStore.textToParagraphs(""))
        assertEquals(emptyList<String>(), BookReaderStore.textToParagraphs("   \n  "))
    }

    // ---------- 5. splitLongParagraphs ----------

    @Test
    fun splitLongParagraphsRespectsMaxLen() {
        val joined = (0..29).joinToString(" ") { "Sentence number $it here." }
        assertTrue(joined.length > 380)
        val out = BookReaderStore.splitLongParagraphs(listOf(joined))
        assertTrue(out.size > 1, "expected the long paragraph to be split")
        assertTrue(out.all { it.length <= 380 })
        assertEquals(joined, out.joinToString(" "))
        // Short paragraphs pass through untouched.
        assertEquals(listOf("short text"), BookReaderStore.splitLongParagraphs(listOf("short text")))
        // Whitespace-only paragraphs are dropped.
        assertEquals(emptyList<String>(), BookReaderStore.splitLongParagraphs(listOf("   ", "\t\n")))
    }

    // ---------- 6. stripRtf ----------

    @Test
    fun stripRtfConvertsControlWordsAndEscapes() {
        val rtf = "{\\rtf1\\ansi {\\*\\generator MSWord}Caf\\'e9 and tea\\u8217 time\\par Next\\par\\line \\tab done\\u-27 end"
        val out = BookReaderStore.stripRtf(rtf)
        assertTrue(out.contains("Caf\u00e9"), "hex escape \\'e9 should decode to e-acute, got: $out")
        assertTrue(out.contains("tea\u2019 time"), "unicode escape \\u8217 should decode, got: $out")
        assertTrue(out.contains("Next"), "paragraph breaks should remain as text, got: $out")
        assertTrue(out.contains('\uFFE5'), "negative unicode escape \\u-27 should decode, got: $out")
        assertFalse(out.contains("generator"), "annotated control group should be removed")
        assertFalse(out.contains("rtf1"), "control word should be removed")
    }

    // ---------- 7. decodeTextFile charsets ----------

    @Test
    fun decodeTextFileDetectsBomAndUtf16() {
        withTempFile("H\u00e9llo w\u00f6rld".toByteArray(Charsets.UTF_8)) {
            assertEquals("H\u00e9llo w\u00f6rld", BookReaderStore.decodeTextFile(it))
        }
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        withTempFile(utf8Bom + "BOM test \u00e9".toByteArray(Charsets.UTF_8)) {
            assertEquals("BOM test \u00e9", BookReaderStore.decodeTextFile(it))
        }
        // Kotlin's UTF_16LE/BE byte arrays contain NO BOM - prepend manually.
        withTempFile(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hi \u00e9".toByteArray(Charsets.UTF_16LE)) {
            assertEquals("Hi \u00e9", BookReaderStore.decodeTextFile(it))
        }
        withTempFile(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hi \u00e9".toByteArray(Charsets.UTF_16BE)) {
            assertEquals("Hi \u00e9", BookReaderStore.decodeTextFile(it))
        }
    }

    // ---------- 8. windows-1252 fallback ----------

    @Test
    fun decodeTextFileFallsBackToWindows1252() {
        // 0x92 is a cp1252 right single quote, 0xE9 is e-acute; invalid as UTF-8.
        withTempFile(byteArrayOf(0x43, 0x92.toByte(), 0xE9.toByte(), 0x21)) {
            assertEquals("C\u2019\u00e9!", BookReaderStore.decodeTextFile(it))
        }
    }

    // ---------- 9. looksBinary ----------

    @Test
    fun looksBinaryDetectsControlCharHeavyText() {
        assertTrue(BookReaderStore.looksBinary("a".repeat(900) + "\u0001".repeat(100)))
        assertFalse(BookReaderStore.looksBinary("Normal prose text, nothing binary here at all."))
        assertFalse(BookReaderStore.looksBinary(""))
    }

    // ---------- 10. parseDocx ----------

    @Test
    fun parseDocxExtractsParagraphs() {
        val docx = makeZip(mapOf(
            "word/document.xml" to
                ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                    "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                    "<w:body>" +
                    "<w:p><w:r><w:t>Hello from DOCX</w:t></w:r></w:p>" +
                    "<w:p><w:r><w:t></w:t></w:r></w:p>" +
                    "<w:p><w:r><w:t>Second paragraph</w:t></w:r></w:p>" +
                    "</w:body></w:document>"),
        ))
        try {
            assertEquals(
                listOf("Hello from DOCX", "Second paragraph"),
                BookReaderStore.parseDocx(docx),
            )
        } finally {
            docx.delete()
        }

        val notDocx = makeZip(mapOf("word/readme.txt" to "not a docx"))
        try {
            val ex = assertFailsWith<IllegalStateException> { BookReaderStore.parseDocx(notDocx) }
            assertEquals("Not a valid DOCX file", ex.message)
        } finally {
            notDocx.delete()
        }
    }

    // ---------- 11. parseEpub happy path ----------

    @Test
    fun parseEpubReadsTitleAuthorAndChapters() {
        val container = "<?xml version=\"1.0\"?>\n" +
            "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:container\">" +
            "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"
        val opf = "<?xml version=\"1.0\"?>\n" +
            "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
            "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">" +
            "<dc:title>My Test Book</dc:title><dc:creator>Jane Author</dc:creator></metadata>" +
            "<manifest>" +
            "<item id=\"c1\" href=\"chapter%20one.xhtml\" media-type=\"application/xhtml+xml\"/>" +
            "<item id=\"c2\" href=\"chapter-two.xhtml\" media-type=\"application/xhtml+xml\"/>" +
            "</manifest>" +
            "<spine><itemref idref=\"c1\"/><itemref idref=\"c2\"/></spine></package>"
        val ch1 = "<?xml version=\"1.0\"?>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Ignored Title</title></head>" +
            "<body><h1>Chapter One</h1><p>First chapter text.</p><p>More text.</p></body></html>"
        val ch2 = "<?xml version=\"1.0\"?>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>Chapter Two Title</title></head>" +
            "<body><p>Second chapter text.</p></body></html>"

        val epub = makeZip(mapOf(
            "META-INF/container.xml" to container,
            "OEBPS/content.opf" to opf,
            "OEBPS/chapter one.xhtml" to ch1,
            "OEBPS/chapter-two.xhtml" to ch2,
        ))
        try {
            val (title, author, chapters) = BookReaderStore.parseEpub(epub, "Fallback Title")
            assertEquals("My Test Book", title)
            assertEquals("Jane Author", author)
            assertEquals(2, chapters.size)
            assertEquals("Chapter One", chapters[0].title)
            // h1 is extracted as a paragraph too, then the body paragraphs.
            assertEquals(listOf("Chapter One", "First chapter text.", "More text."), chapters[0].paragraphs)
            // No h1/h2/h3: head is stripped before title() is consulted, so the
            // document title is empty and the numbered fallback applies.
            assertEquals("Chapter 2", chapters[1].title)
            assertEquals(listOf("Second chapter text."), chapters[1].paragraphs)
        } finally {
            epub.delete()
        }
    }

    // ---------- 12. parseEpub fallbacks & errors ----------

    @Test
    fun parseEpubHandlesMissingContainerSpineAndJunk() {
        // No container.xml: first .opf entry is used as a last resort.
        val opfOnly = "<?xml version=\"1.0\"?>\n" +
            "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
            "<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Fallback Book</dc:title></metadata>" +
            "<manifest/><spine/></package>"
        val noContainer = makeZip(mapOf("content.opf" to opfOnly))
        try {
            val (title, author, chapters) = BookReaderStore.parseEpub(noContainer, "Ignored")
            assertEquals("Fallback Book", title)
            assertEquals("", author)
            assertEquals(emptyList<ReaderChapter>(), chapters)
        } finally {
            noContainer.delete()
        }

        // Container points at an OPF that is not in the zip.
        val missingSpine = makeZip(mapOf(
            "META-INF/container.xml" to
                ("<container><rootfiles><rootfile full-path=\"OEBPS/missing.opf\"/></rootfiles></container>"),
            "dummy.txt" to "hello",
        ))
        try {
            val ex = assertFailsWith<IllegalStateException> { BookReaderStore.parseEpub(missingSpine, "X") }
            assertEquals("Missing EPUB spine", ex.message)
        } finally {
            missingSpine.delete()
        }

        // Neither container.xml nor any .opf entry.
        val junk = makeZip(mapOf("readme.txt" to "just a text file"))
        try {
            val ex = assertFailsWith<IllegalStateException> { BookReaderStore.parseEpub(junk, "X") }
            assertEquals("Not a valid EPUB book", ex.message)
        } finally {
            junk.delete()
        }
    }

    // ---------- 13. htmlToParagraphs ----------

    @Test
    fun htmlToParagraphsStripsBoilerplate() {
        val html = "<html><head><title>Page Title</title><style>p{color:red}</style></head><body>" +
            "<script>var x = 1;</script><nav>Home About</nav>" +
            "<p>Real paragraph one.</p><noscript>Enable JS</noscript><svg><text>svg label</text></svg>" +
            "<h2>Section Heading</h2><ul><li>List item</li></ul></body></html>"
        assertEquals(
            listOf("Real paragraph one.", "Section Heading", "List item"),
            BookReaderStore.htmlToParagraphs(html),
        )
    }

    @Test
    fun htmlToParagraphsHandlesBlockquotesAndPlainTextFallback() {
        // A blockquote wrapping multiple blocks is skipped, its children are kept.
        val nested = "<html><body><blockquote><p>Inside one</p><p>Inside two</p></blockquote>" +
            "<p>Outside quote</p></body></html>"
        assertEquals(
            listOf("Inside one", "Inside two", "Outside quote"),
            BookReaderStore.htmlToParagraphs(nested),
        )
        // A single-child blockquote is skipped as a container; only its child <p> is kept.
        val single = "<html><body><blockquote><p>Quoted line</p></blockquote></body></html>"
        assertEquals(
            listOf("Quoted line"),
            BookReaderStore.htmlToParagraphs(single),
        )
        // No block elements at all: whole-text fallback through textToParagraphs.
        val plain = "<html><body>Just some plain text here.</body></html>"
        assertEquals(
            listOf("Just some plain text here."),
            BookReaderStore.htmlToParagraphs(plain),
        )
    }

    // ---------- 14. addBook / loadChapters round-trip ----------

    @Test
    fun addBookFiltersBlanksAndRoundTripsChapters() {
        val book = BookReaderStore.addBook(ctx, "My Book", "Jane Doe", listOf(
            ReaderChapter("Chapter One", listOf("one two three", "   ", "four")),
            ReaderChapter("Empty Chapter", listOf("", "\t")),
        ))
        assertEquals("My Book", book.title)
        assertEquals("Jane Doe", book.author)
        assertEquals(1, book.chapterCount) // the fully-blank chapter is dropped
        assertEquals(2, book.totalParagraphs)
        assertEquals(4, book.totalWords)

        val chapters = BookReaderStore.loadChapters(ctx, book.id)
        assertEquals(1, chapters.size)
        assertEquals("Chapter One", chapters[0].title)
        assertEquals(listOf("one two three", "four"), chapters[0].paragraphs)

        // Blank title becomes "Untitled".
        val untitled = BookReaderStore.addBook(ctx, "   ", "", listOf(ReaderChapter("C", listOf("x y"))))
        assertEquals("Untitled", untitled.title)

        // Nothing readable at all throws the OCR hint error.
        val ex = assertFailsWith<IllegalStateException> {
            BookReaderStore.addBook(ctx, "T", "", listOf(ReaderChapter("X", listOf("", "   "))))
        }
        assertTrue(ex.message!!.contains("OCR"), ex.message!!)
    }

    // ---------- 15. fromPastedText auto-title ----------

    @Test
    fun fromPastedTextGeneratesAutoTitle() {
        val auto = BookReaderStore.fromPastedText(ctx, "", "x".repeat(100))
        assertEquals(49, auto.title.length)
        assertTrue(auto.title.endsWith("\u2026"))
        assertEquals("x".repeat(48) + "\u2026", auto.title)

        val named = BookReaderStore.fromPastedText(ctx, "My Note", "hello world")
        assertEquals("My Note", named.title)

        val ex = assertFailsWith<IllegalStateException> {
            BookReaderStore.fromPastedText(ctx, "", "   ")
        }
        assertTrue(ex.message!!.contains("OCR"), ex.message!!)
    }

    // ---------- 16. library operations ----------

    @Test
    fun libraryListRenameUpdateProgressAndDelete() {
        val a = BookReaderStore.addBook(ctx, "Book A", "", listOf(ReaderChapter("C", listOf("alpha beta gamma"))))
        Thread.sleep(15)
        val b = BookReaderStore.addBook(ctx, "Book B", "", listOf(ReaderChapter("C", listOf("delta"))))
        // Most recently updated book is listed first.
        assertEquals(b.id, BookReaderStore.list(ctx).first().id)

        BookReaderStore.updateProgress(ctx, a.id, 1, 2)
        val after = BookReaderStore.list(ctx)
        assertEquals(a.id, after.first().id)
        val aUpdated = after.first { it.id == a.id }
        assertEquals(1, aUpdated.chapterIndex)
        assertEquals(2, aUpdated.paragraphIndex)

        BookReaderStore.rename(ctx, a.id, "Renamed A")
        assertEquals("Renamed A", BookReaderStore.list(ctx).first { it.id == a.id }.title)
        // Blank rename is ignored.
        BookReaderStore.rename(ctx, a.id, "   ")
        assertEquals("Renamed A", BookReaderStore.list(ctx).first { it.id == a.id }.title)

        BookReaderStore.toggleBookmark(ctx, a.id, 0, 0, "alpha beta gamma")
        assertTrue(File(ctx.filesDir, "reader").listFiles()!!.any { it.name == "bm_${a.id}.json" })

        BookReaderStore.delete(ctx, a.id)
        assertTrue(BookReaderStore.list(ctx).none { it.id == a.id })
        assertFalse(File(ctx.filesDir, "reader/book_${a.id}.json").exists())
        assertFalse(File(ctx.filesDir, "reader/bm_${a.id}.json").exists())
        assertEquals(1, BookReaderStore.list(ctx).size)
    }

    // ---------- 17. bookmarks ----------

    @Test
    fun bookmarkToggleSortAndDelete() {
        val book = BookReaderStore.addBook(ctx, "T", "", listOf(ReaderChapter("C", listOf("para one", "para two"))))

        assertTrue(BookReaderStore.toggleBookmark(ctx, book.id, 0, 0, "para one"))
        assertFalse(BookReaderStore.toggleBookmark(ctx, book.id, 0, 0, "para one")) // toggles off
        assertEquals(emptyList<ReaderBookmark>(), BookReaderStore.bookmarks(ctx, book.id))

        // Snippet truncates at 80 chars and appends an ellipsis (U+2026).
        assertTrue(BookReaderStore.toggleBookmark(ctx, book.id, 0, 1, "y".repeat(120)))
        assertTrue(BookReaderStore.toggleBookmark(ctx, book.id, 1, 0, "short note"))

        val bms = BookReaderStore.bookmarks(ctx, book.id)
        assertEquals(2, bms.size)
        // Sorted by (chapterIndex, paragraphIndex).
        assertEquals(0, bms[0].chapterIndex)
        assertEquals(1, bms[0].paragraphIndex)
        assertEquals(1, bms[1].chapterIndex)
        assertEquals(0, bms[1].paragraphIndex)
        assertEquals(81, bms[0].snippet.length)
        assertTrue(bms[0].snippet.endsWith("\u2026"))
        assertEquals("short note", bms[1].snippet)

        BookReaderStore.deleteBookmark(ctx, book.id, bms[1].id)
        val remaining = BookReaderStore.bookmarks(ctx, book.id)
        assertEquals(1, remaining.size)
        assertEquals(1, remaining[0].paragraphIndex)
    }

    // ---------- 18. ReaderBook progress math ----------

    @Test
    fun readerBookMinutesLeftAndSizeLabel() {
        assertEquals(0, ReaderBook(id = "x", title = "t", totalWords = 0, totalParagraphs = 0).minutesLeft())

        val untouched = ReaderBook(id = "x", title = "t", totalWords = 310, totalParagraphs = 155)
        assertEquals(2, untouched.minutesLeft()) // 310 / 155 = 2

        val done = ReaderBook(id = "x", title = "t", totalWords = 310, totalParagraphs = 155, paragraphIndex = 155)
        assertEquals(1, done.minutesLeft()) // fully done still reports at least 1 minute

        val multiChapter = ReaderBook(
            id = "x", title = "t", totalWords = 3100, totalParagraphs = 100,
            chapterCount = 10, chapterIndex = 5,
        )
        assertEquals(10, multiChapter.minutesLeft()) // half done: 1550 / 155 = 10

        assertEquals("500 B", ReaderBook(id = "x", title = "t", sizeBytes = 500).sizeLabel())
        assertEquals("2 KB", ReaderBook(id = "x", title = "t", sizeBytes = 2048).sizeLabel())
        assertEquals("5 MB", ReaderBook(id = "x", title = "t", sizeBytes = 5 * 1048576L).sizeLabel())
        assertEquals("2 KB", ReaderBook(id = "x", title = "t", sizeBytes = 0, totalWords = 300).sizeLabel())
        assertEquals("1 KB", ReaderBook(id = "x", title = "t", sizeBytes = 0, totalWords = 0).sizeLabel())
    }

    // ---------- 19. withEllipsis helper (Part 2 refactor) ----------

    @Test
    fun withEllipsisAppendsEllipsisOnlyAtExactMaxLen() {
        assertEquals("abc", BookReaderStore.withEllipsis("abc", 80))      // shorter than max: unchanged
        assertEquals("abc\u2026", BookReaderStore.withEllipsis("abc", 3)) // exactly max: ellipsis appended
        assertEquals("", BookReaderStore.withEllipsis("", 80))            // empty below max: unchanged
        assertEquals("\u2026", BookReaderStore.withEllipsis("", 0))       // empty at max 0: ellipsis only
        assertEquals("abcd", BookReaderStore.withEllipsis("abcd", 3))     // longer than max: unchanged (callers take() first)
    }
}