// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import helium314.keyboard.convert.ConvertProblem
import helium314.keyboard.convert.a
import helium314.keyboard.convert.kid
import helium314.keyboard.convert.ln
import helium314.keyboard.convert.resolvePath
import helium314.keyboard.convert.unzip
import helium314.keyboard.convert.xml
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.fail
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Visibility-only tests for the chat/Writing helpers: pure logic that used to be
 * private and is now internal so it can be exercised here. No device or network needed
 * (Robolectric only because several objects build a main-Looper Handler at init).
 */
@RunWith(RobolectricTestRunner::class)
class ChatAiUnitTest {

    // ---------- helpers ----------

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                if (data.isNotEmpty()) z.write(data)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun model(sha: String) =
        WritingTools.Model("t", "T", "https://example.invalid/t.gguf", sha, 5L, "t.gguf", "5 B")

    // ---------- Readers.kt: unzip ----------

    @Test
    fun unzipReturnsFilesWithTrimmedNamesAndSkipsDirs() {
        val doc = "<w:document/>".toByteArray()
        val root = byteArrayOf(9, 8, 7)
        val map = unzip(buildZip(
            "word/document.xml" to doc,
            "/root.txt" to root,          // leading slash must be trimmed
            "media/" to ByteArray(0),     // directory entry must be skipped
        ))
        assertEquals(2, map.size)
        assertContentEquals(doc, map["word/document.xml"])
        assertContentEquals(root, map["root.txt"])
        assertNull(map["media/"])
    }

    @Test
    fun unzipOfTruncatedZipThrowsConvertProblem() {
        // Cut inside the only entry's data so unpacking dies before anything is stored.
        val data = ByteArray(1000)
        java.util.Random(7).nextBytes(data) // incompressible, so half the file is still mid-entry
        val good = buildZip("a.txt" to data)
        val truncated = good.copyOf(good.size / 2)
        try {
            unzip(truncated)
            fail("expected ConvertProblem for truncated zip")
        } catch (e: ConvertProblem) {
            assertTrue(e.message!!.contains("damaged", ignoreCase = true))
        }
    }

    @Test
    fun unzipOfPlainTextYieldsEmptyMapWithoutThrowing() {
        val map = unzip("This is not a zip file at all, just plain text.".toByteArray())
        assertTrue(map.isEmpty())
    }

    // ---------- Readers.kt: resolvePath ----------

    @Test
    fun resolvePathGoesUpOneLevel() {
        assertEquals("media/a.png", resolvePath("word/document.xml", "../media/a.png"))
    }

    @Test
    fun resolvePathAbsoluteTargetLosesLeadingSlashes() {
        assertEquals("x/y", resolvePath("word/document.xml", "/x/y"))
    }

    @Test
    fun resolvePathFromEmptyBaseDropsDots() {
        assertEquals("a", resolvePath("", "../a"))
        assertEquals("media/a.png", resolvePath("", "./media/./a.png"))
    }

    @Test
    fun resolvePathDecodesPercentEscapesAndKeepsPlus() {
        assertEquals("word/media/my image.png", resolvePath("word/document.xml", "media/my%20image.png"))
        assertEquals("word/my+file", resolvePath("word/document.xml", "my+file"))
    }

    // ---------- Readers.kt: xml / ln / a ----------

    @Test
    fun xmlParsesDocumentAndLnStripsPrefix() {
        val doc = xml(("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
                "<w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:document>").toByteArray())
        assertNotNull(doc)
        // xml() returns the Jsoup Document wrapper ("#root"); the real <w:document> is its child.
        val root = assertNotNull(doc!!.kid("document"))
        assertEquals("document", root.ln)
        val p = assertNotNull(root.kid("p"))
        val r = assertNotNull(p.kid("r"))
        val t = assertNotNull(r.kid("t"))
        assertEquals("t", t.ln)
        assertEquals("Hello", t.text())
    }

    @Test
    fun aFindsPlainAndPrefixedAttributes() {
        val doc = xml("<r name=\"x\" w:val=\"42\"/>".toByteArray())
        assertNotNull(doc)
        val e = assertNotNull(doc!!.kid("r")) // attributes live on the <r> element, not the Document
        assertEquals("x", e.a("name"))
        assertEquals("42", e.a("val")) // found via prefix-stripped match
        assertNull(e.a("missing"))
    }

    @Test
    fun xmlOfNullBytesIsNull() {
        assertNull(xml(null))
    }

    // ---------- ChatStore.titleFor ----------

    @Test
    fun titleForEmptyOrNoUserMessagesIsNewChat() {
        assertEquals("New chat", ChatStore.titleFor(emptyList()))
        assertEquals("New chat", ChatStore.titleFor(listOf(false to "them", false to "also them")))
    }

    @Test
    fun titleForFlattensNewlinesAndTrims() {
        assertEquals("hello world", ChatStore.titleFor(listOf(true to "  hello\nworld  ")))
    }

    @Test
    fun titleForTruncatesLongFirstMessageWithEllipsis() {
        val t = ChatStore.titleFor(listOf(true to "A".repeat(50)))
        assertEquals(39, t.length) // 38 chars + ellipsis
        assertTrue(t.startsWith("A".repeat(38)))
        assertTrue(t.endsWith("\u2026"))
    }

    @Test
    fun titleForUsesFirstUserMessageNotAssistant() {
        assertEquals("me hello", ChatStore.titleFor(listOf(false to "them", true to "me hello")))
    }

    // ---------- WritingTools catalog ----------

    @Test
    fun quickModelCatalogEntryLooksRight() {
        val q = WritingTools.QUICK
        assertEquals("quick", q.id)
        assertEquals("Quick", q.label)
        assertEquals(64, q.sha256.length)
        assertTrue(q.sha256.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(q.fileName.endsWith(".gguf"))
        assertTrue(q.size > 0)
        assertTrue(q.url.startsWith("https://"))
    }

    @Test
    fun betterModelCatalogEntryLooksRight() {
        val b = WritingTools.BETTER
        assertEquals("better", b.id)
        assertEquals("Better writer", b.label)
        assertEquals(64, b.sha256.length)
        assertTrue(b.fileName.endsWith(".gguf"))
        assertTrue(b.size > WritingTools.QUICK.size)
    }

    // ---------- WritingTools.verified ----------

    @Test
    fun verifiedAcceptsMatchingShaAndWritesOkMarker() {
        val f = File.createTempFile("chatai-quick", ".gguf")
        f.writeText("hello")
        try {
            assertTrue(WritingTools.verified(f, model(sha256("hello"))))
            assertTrue(File(f.path + ".ok").exists())
        } finally {
            f.delete(); File(f.path + ".ok").delete()
        }
    }

    @Test
    fun verifiedRejectsMismatchedShaAndDeletesFile() {
        val f = File.createTempFile("chatai-bad", ".gguf")
        f.writeText("hello")
        try {
            assertFalse(WritingTools.verified(f, model("0".repeat(64))))
            assertFalse(f.exists()) // bad download is removed
            assertFalse(File(f.path + ".ok").exists())
        } finally {
            f.delete(); File(f.path + ".ok").delete()
        }
    }

    @Test
    fun verifiedShortCircuitsOnFreshOkMarker() {
        val f = File.createTempFile("chatai-marker", ".gguf")
        f.writeText("hello")
        val marker = File(f.path + ".ok")
        try {
            marker.writeText("ok")
            f.setLastModified(System.currentTimeMillis() - 60_000) // file older than marker
            // sha deliberately wrong: only the fresh marker can make this true
            assertTrue(WritingTools.verified(f, model("0".repeat(64))))
        } finally {
            f.delete(); marker.delete()
        }
    }

    // ---------- SmartCompose.tidy ----------

    @Test
    fun tidyRemovesEchoOfTypedPrefix() {
        assertEquals("the sunny weather", SmartCompose.tidy("I love", " the sunny weather"))
        assertEquals("about rain", SmartCompose.tidy("write a poem", "write a poem about rain"))
    }

    @Test
    fun tidyRemovesRepeatedTailWords() {
        assertEquals("again and again", SmartCompose.tidy("hello world", "world again and again"))
    }

    @Test
    fun tidyDropsCommentaryAnswers() {
        assertNull(SmartCompose.tidy("hello", "It's likely that this is a greeting"))
        assertNull(SmartCompose.tidy("hello", "   "))
    }

    @Test
    fun tidyCutsToFirstSentenceAndCapsAtSixWords() {
        assertEquals("happy today.", SmartCompose.tidy("I am", "happy today. And also fine"))
        assertEquals("one two three four five six",
            SmartCompose.tidy("say", "one two three four five six seven eight"))
        assertNull(SmartCompose.tidy("say", "0123456789 ".repeat(6).trim())) // over 60 chars
    }

    @Test
    fun tidyStripsLeadingEllipsisAndLowercasesMidSentence() {
        assertEquals("and then rain", SmartCompose.tidy("write", "...and then rain"))
        assertEquals("world is nice", SmartCompose.tidy("I said hello", "World is nice"))
    }

    // ---------- AiWriter.voiceAsk ----------

    @Test
    fun voiceAskMatchesPoliteWritingRequests() {
        assertTrue(AiWriter.voiceAsk.matches("write a birthday message"))
        assertTrue(AiWriter.voiceAsk.matches("hey keyboard, can you write an email to mom"))
        assertTrue(AiWriter.voiceAsk.matches("please draft a poem about rain"))
        assertTrue(AiWriter.voiceAsk.matches("Could you write us a thank you note"))
        assertTrue(AiWriter.voiceAsk.matches("WRITE A JOKE"))
    }

    @Test
    fun voiceAskIgnoresUnrelatedSpeech() {
        assertFalse(AiWriter.voiceAsk.matches("what's the weather today"))
        assertFalse(AiWriter.voiceAsk.matches("write a car")) // no known "thing" noun
        assertFalse(AiWriter.voiceAsk.matches("tell me a story about cats"))
        assertFalse(AiWriter.voiceAsk.matches("read me the note"))
    }

    // ---------- ChatActivity.REFUSAL & HEADING ----------

    @Test
    fun refusalRegexCatchesCommonRefusals() {
        assertTrue(ChatActivity.REFUSAL.containsMatchIn("I can't help you with that"))
        assertTrue(ChatActivity.REFUSAL.containsMatchIn("I'm unable to assist you with this request"))
        assertTrue(ChatActivity.REFUSAL.containsMatchIn("As an AI, I don't have feelings"))
        assertTrue(ChatActivity.REFUSAL.containsMatchIn("not able to help with that"))
    }

    @Test
    fun refusalRegexSparesNormalReplies() {
        assertFalse(ChatActivity.REFUSAL.containsMatchIn("Sure, here you go!"))
        assertFalse(ChatActivity.REFUSAL.containsMatchIn("I can help you with that"))
    }

    @Test
    fun headingRegexStripsMarkdownHashes() {
        // HEADING only strips the leading hashes + spacing; the heading text itself remains.
        assertEquals("Heading\nSome text", ChatActivity.HEADING.replace("# Heading\nSome text", ""))
        assertEquals("Deep\nDeeper", ChatActivity.HEADING.replace("### Deep\n### Deeper", ""))
        assertEquals("plain text", ChatActivity.HEADING.replace("plain text", ""))
    }

    // ---------- TranslatePanel.name ----------

    @Test
    fun translatePanelNamesLanguagesInPlainEnglish() {
        assertEquals("English", TranslatePanel.name("en"))
        assertEquals("French", TranslatePanel.name("fr"))
        assertEquals("Khmer", TranslatePanel.name("km"))
        assertEquals("Norwegian", TranslatePanel.name("nb")) // "Norwegian Bokm\u00e5l" shortening
    }
}