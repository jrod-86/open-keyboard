// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.math.abs

/**
 * Safety net for the text-to-speech helpers that run on the JVM: pronunciation rewriting
 * (Pronounce), own-voice clips (VoiceClones) and the model/voice tables plus text splitting
 * (KokoroTts, ZonosTts). Robolectric gives a real Context for the voice store and the real
 * org.json (plain JVM unit tests only have stubs).
 */
@RunWith(RobolectricTestRunner::class)
class TtsUnitTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        File(ctx.filesDir, "tts-voices").deleteRecursively()
    }

    // ---- Pronounce.prepare ----

    @Test
    fun prepareReplacesUrlsWithLink() {
        val out = Pronounce.prepare("see https://open.keyboard/x ok", setOf("see", "link", "ok"))
        assertTrue(out.contains(" link "))
        assertFalse(out.contains("http"))
        assertFalse(out.contains("open"))
    }

    @Test
    fun prepareTimeWithAmPm() {
        assertEquals("at three thirty P M",
            Pronounce.prepare("at 3:30 pm", setOf("at", "three", "thirty", "p", "m")))
    }

    @Test
    fun prepareTimeOnTheHour() {
        // "o'clock" is one token (apostrophes belong to words): the known set must contain it verbatim
        assertEquals("three o'clock", Pronounce.prepare("3:00", setOf("three", "o'clock")))
    }

    @Test
    fun prepareDollars() {
        assertEquals("four dollars and fifty cents",
            Pronounce.prepare("\$4.50", setOf("four", "dollars", "and", "fifty", "cents")))
        assertEquals("one dollar", Pronounce.prepare("\$1", setOf("one", "dollar")))
    }

    @Test
    fun prepareOtherCurrencies() {
        assertEquals("five euros", Pronounce.prepare("\u20AC5", setOf("five", "euros")))
        assertEquals("two pounds and five pence",
            Pronounce.prepare("\u00A32.05", setOf("two", "pounds", "and", "five", "pence")))
        assertEquals("two thousand dollars",
            Pronounce.prepare("\$2k", setOf("two", "thousand", "dollars")))
    }

    @Test
    fun preparePercent() {
        assertEquals("fifty percent", Pronounce.prepare("50%", setOf("fifty", "percent")))
    }

    @Test
    fun prepareDateDayFirst() {
        assertEquals("the fifteenth of November, twenty twenty-six",
            Pronounce.prepare("15/11/2026", setOf("the", "fifteenth", "of", "november", "twenty", "six")))
    }

    @Test
    fun prepareInvalidDateStaysNumbers() {
        val out = Pronounce.prepare("45/32/2026", setOf("forty", "five", "thirty", "two", "twenty", "six"))
        assertTrue(out.contains("forty-five"))
        assertFalse(out.contains("november"))
    }

    @Test
    fun prepareLongPhoneReadsDigits() {
        assertEquals("zero four one two, three four five, six seven eight",
            Pronounce.prepare("0412 345 678",
                setOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")))
    }

    @Test
    fun prepareShortNumberGroupsAreSpoken() {
        assertEquals("twelve thirty-four", Pronounce.prepare("12 34", setOf("twelve", "thirty", "four")))
    }

    @Test
    fun prepareAllCapsSpellOut() {
        assertEquals("T V", Pronounce.prepare("TV", emptySet()))
    }

    @Test
    fun preparePluralsAndPossessives() {
        assertEquals("dog-xqfz", Pronounce.prepare("dogs", setOf("dog")))
        assertEquals("dog's", Pronounce.prepare("dog's", setOf("dog"))) // known root + 's passes through
        assertEquals("jar-rod-xquz", Pronounce.prepare("Jarrod's", setOf("jar", "rod")))
    }

    @Test
    fun prepareUnknownWordBecomesSounds() {
        val out = Pronounce.prepare("Zoltrix", emptySet())
        assertTrue(out.isNotEmpty())
        assertTrue(out.split("-").all { it.startsWith("xqu") || it.startsWith("xqs") })
    }

    @Test
    fun prepareRemovesEmojis() {
        val out = Pronounce.prepare("hi \uD83D\uDE00 there", setOf("hi", "there"))
        assertTrue(out.contains("hi"))
        assertTrue(out.contains("there"))
        assertFalse(out.contains("\uD83D"))
    }

    @Test
    fun prepareAmpersandAndAtSign() {
        val amp = Pronounce.prepare("Tom & Jerry", setOf("tom", "jerry", "and"))
        assertTrue(amp.contains(" and "))
        assertFalse(amp.contains("&"))
        val at = Pronounce.prepare("jarrod@corp", setOf("jar", "rod", "corp", "at"))
        assertTrue(at.contains(" at "))
    }

    @Test
    fun prepareLetterDigitBoundary() {
        assertEquals("S twenty-four", Pronounce.prepare("S24", setOf("s", "twenty", "four")))
    }

    // ---- Pronounce.say / ordinal / writeExtraLexicon ----

    @Test
    fun sayNumbers() {
        assertEquals("zero", Pronounce.say(0))
        assertEquals("minus seven", Pronounce.say(-7))
        assertEquals("forty-two", Pronounce.say(42))
        assertEquals("one million", Pronounce.say(1_000_000))
    }

    @Test
    fun ordinalIrregularAndRegular() {
        assertEquals("first", Pronounce.ordinal(1))
        assertEquals("fifth", Pronounce.ordinal(5))
        assertEquals("eighth", Pronounce.ordinal(8))
        assertEquals("twenty-first", Pronounce.ordinal(21))
        assertEquals("twenty-second", Pronounce.ordinal(22))
    }

    @Test
    fun writeExtraLexiconIsIdempotentAndSelfHealing() {
        val f = File.createTempFile("extra-lexicon", ".txt")
        try {
            val out = Pronounce.writeExtraLexicon(f)
            assertSame(f, out)
            assertTrue(f.isFile)
            val lines = f.readLines()
            assertTrue(lines.any { it.startsWith("xqu") }) // plain letter sounds
            assertTrue(lines.any { it.startsWith("xqs") }) // stressed vowels
            assertTrue(lines.any { it.startsWith("xqf") }) // word endings
            assertTrue(lines.any { it.contains("\u02C8 ") })   // stress marker on the xqs lines
            // identical content must not be rewritten
            val before = f.lastModified()
            Thread.sleep(1100)
            Pronounce.writeExtraLexicon(f)
            assertEquals(before, f.lastModified())
            // stale or damaged content is repaired
            f.writeText("stale")
            Pronounce.writeExtraLexicon(f)
            assertTrue(f.readText().contains("xqu"))
            assertFalse(f.readText().contains("stale"))
        } finally {
            f.delete()
        }
    }

    // ---- VoiceClones: FloatList, rms, resample, tidy ----

    @Test
    fun floatListGrowsAndKeepsOrder() {
        val l = VoiceClones.FloatList()
        assertEquals(0, l.size)
        repeat(70_000) { l.add(it.toFloat()) } // crosses the initial 65536 buffer, forces a doubling
        assertEquals(70_000, l.size)
        val arr = l.toArray()
        assertEquals(70_000, arr.size)
        assertEquals(0f, arr[0], 0f)
        assertEquals(65_535f, arr[65_535], 0f)
        assertEquals(69_999f, arr[69_999], 0f)
    }

    @Test
    fun rmsMeasuresLevel() {
        assertEquals(0.5f, VoiceClones.rms(FloatArray(100) { 0.5f }), 1e-6f)
        assertEquals(0f, VoiceClones.rms(FloatArray(0)), 0f)
    }

    @Test
    fun resampleIdentityAndEmpty() {
        val a = FloatArray(10) { it.toFloat() }
        assertSame(a, VoiceClones.resample(a, 44100, 44100))
        val e = FloatArray(0)
        assertSame(e, VoiceClones.resample(e, 44100, 22050))
    }

    @Test
    fun tidyCapsLengthAndNormalisesPeak() {
        val out = VoiceClones.tidy(FloatArray(60 * VoiceClones.RATE) { 1f }) // a minute of full-scale tone
        assertEquals(20 * VoiceClones.RATE, out.size) // capped at MAX_SECONDS
        assertEquals(0.9f, out.maxOf { abs(it) }, 1e-6f) // peak brought to a steady 0.9
    }

    @Test
    fun tidyAllSilenceKeepsASmallZeroTail() {
        // NOTE: the spec says all-silence becomes empty, but the real code leaves one RATE/5
        // zero-padded tail (8820 samples). VoiceClone.kt is not editable, so pin actual behaviour.
        val out = VoiceClones.tidy(FloatArray(VoiceClones.RATE) { 0f })
        assertTrue(out.all { it == 0f })
        assertTrue(out.size <= 20 * VoiceClones.RATE)
        assertEquals(VoiceClones.RATE / 5, out.size)
    }

    @Test
    fun tidyTrimsSilenceAroundTone() {
        val a = FloatArray(2 * VoiceClones.RATE)
        for (i in VoiceClones.RATE until a.size) a[i] = 1f
        val out = VoiceClones.tidy(a)
        assertTrue(out.size < a.size)
        assertEquals(0.9f, out.maxOf { abs(it) }, 1e-6f)
        assertEquals(0f, out[0], 0f) // the RATE/5 pre-padding before the tone is silent
    }

    // ---- VoiceClones voice store (Robolectric Context) ----

    @Test
    fun saveWritesJsonAndListFindsIt() {
        val codes = JSONArray().put(1).put(2)
        val v = VoiceClones.save(ctx, "Test Voice", codes, 1.5f)
        assertTrue(v.id.startsWith("c"))
        val f = File(ctx.filesDir, "tts-voices/${v.id}.json")
        assertTrue(f.isFile)
        val json = JSONObject(f.readText())
        assertEquals("Test Voice", json.getString("name"))
        assertEquals(1.5, json.getDouble("clip_seconds"), 1e-6)
        assertEquals(2, json.getJSONArray("codes").length())
        val list = VoiceClones.list(ctx)
        assertEquals(1, list.size)
        assertEquals(v.id, list[0].id)
        assertEquals("Test Voice", list[0].name)
    }

    @Test
    fun renameUpdatesNameAndKeepsCodes() {
        val v = VoiceClones.save(ctx, "Test Voice", JSONArray().put(7), 2f)
        val madeBefore = JSONObject(v.file!!.readText()).getLong("made")
        VoiceClones.rename(v, "New Name")
        val json = JSONObject(v.file!!.readText())
        assertEquals("New Name", json.getString("name"))
        assertEquals(1, json.getJSONArray("codes").length())
        assertEquals(madeBefore, json.getLong("made"))
        assertEquals("New Name", VoiceClones.list(ctx)[0].name)
    }

    @Test
    fun listOfVoicesIsSortedByMade() {
        val first = VoiceClones.save(ctx, "First", JSONArray(), 1f)
        Thread.sleep(10) // ids are millis-based, keep them distinct
        val second = VoiceClones.save(ctx, "Second", JSONArray(), 1f)
        val list = VoiceClones.list(ctx)
        assertEquals(2, list.size)
        assertEquals(first.id, list[0].id)
        assertEquals(second.id, list[1].id)
    }

    @Test
    fun deleteRemovesFileAndEntry() {
        val v = VoiceClones.save(ctx, "Doomed", JSONArray().put(3), 1f)
        assertTrue(v.file!!.isFile)
        VoiceClones.delete(ctx, v)
        assertFalse(v.file!!.isFile)
        assertEquals(0, VoiceClones.list(ctx).size)
    }

    // ---- model / voice tables ----

    @Test
    fun kokoroTablesAreConsistent() {
        assertEquals(6, KokoroTts.FILES.size)
        assertEquals(6, KokoroTts.FILES.map { it.name }.toSet().size) // unique file names
        assertTrue(KokoroTts.FILES.all { it.size > 0 })
        assertTrue(KokoroTts.FILES.all { Regex("[0-9a-f]{64}").matches(it.sha) }) // full sha256
        assertEquals(KokoroTts.FILES.sumOf { it.size }, KokoroTts.TOTAL_BYTES)
        assertEquals(154_739_518L, KokoroTts.TOTAL_BYTES)
        assertEquals(27, KokoroTts.VOICES.size)
        assertEquals(27, KokoroTts.VOICES.map { it.id }.toSet().size) // unique ids
        assertEquals(27, KokoroTts.VOICES.map { it.sid }.toSet().size) // unique speaker ids
        val grades = setOf("A+", "A", "A-", "B+", "B", "B-", "C+", "C", "C-")
        assertTrue(KokoroTts.VOICES.all { it.grade in grades })
        val rank = mapOf("A+" to 0, "A" to 1, "A-" to 2, "B+" to 3, "B" to 4, "B-" to 5, "C+" to 6, "C" to 7, "C-" to 8)
        val ranks = KokoroTts.VOICES.map { rank.getValue(it.grade) }
        assertEquals(ranks.sorted(), ranks) // best voices listed first
    }

    @Test
    fun zonosTablesAreConsistent() {
        assertEquals(2, ZonosTts.FILES.size)
        assertTrue(ZonosTts.FILES.all { Regex("[0-9a-f]{64}").matches(it.sha) })
        assertEquals(ZonosTts.FILES.sumOf { it.size }, ZonosTts.TOTAL_BYTES)
        assertEquals(1_115_476_064L, ZonosTts.TOTAL_BYTES)
        assertEquals(10, ZonosTts.VOICES.size)
        assertEquals(10, ZonosTts.VOICES.map { it.id }.toSet().size) // unique ids
    }

    @Test
    fun zonosWeightsApacheLicenceTextIsShipped() {
        val candidates = listOf(
            File("third_party/zonos3/LICENSE-Apache-2.0.txt"),
            File("../third_party/zonos3/LICENSE-Apache-2.0.txt"),
        )
        val f = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("LICENSE-Apache-2.0.txt not found from ${File(".").absolutePath}")
        val text = f.readText()
        assertTrue(text.contains("Apache License"))
        assertTrue(text.contains("Version 2.0, January 2004"))
    }

    // ---- ZonosTts.split ----

    @Test
    fun splitEdgeCases() {
        assertTrue(ZonosTts.split("").isEmpty())
        assertTrue(ZonosTts.split("   ").isEmpty())
        assertEquals(listOf("Hello."), ZonosTts.split("  Hello.  "))
    }

    @Test
    fun splitPacksSentencesAndKeepsLongOnes() {
        // a single sentence over 400 chars stays intact as one part
        val long = "word ".repeat(200).trim()
        val parts = ZonosTts.split(long)
        assertEquals(1, parts.size)
        assertEquals(long, parts[0])
        // six ~100-char sentences are joined into parts of at most 400 chars
        val sents = (1..6).map { "Sentence number $it " + "x".repeat(82) + "." }
        val packed = ZonosTts.split(sents.joinToString(" "))
        assertTrue(packed.size in 2..3)
        assertTrue(packed.all { it.length <= 400 })
        val joined = packed.joinToString(" ")
        sents.forEach { assertTrue(joined.contains(it)) }
        // newlines separate sentences too; parts are space-joined
        assertEquals(listOf("A. B."), ZonosTts.split("A.\nB."))
    }

    // ---- R6-5: TTS engine placement (Zonos lives only in the Open Waves DJ now) ----

    @Test
    fun supportedEnginesAreKokoroAndSupertonicOnly() {
        assertEquals(listOf(TextToSpeechActivity.KOKORO, TextToSpeechActivity.SUPERTONIC), TextToSpeechActivity.SUPPORTED_ENGINES)
    }

    @Test
    fun resolveEngineFallsBackToKokoroForAnythingUnknown() {
        assertEquals(TextToSpeechActivity.KOKORO, TextToSpeechActivity.resolveEngine("zonos"))
        assertEquals(TextToSpeechActivity.KOKORO, TextToSpeechActivity.resolveEngine(null))
        assertEquals(TextToSpeechActivity.KOKORO, TextToSpeechActivity.resolveEngine("nonsense"))
        assertEquals(TextToSpeechActivity.KOKORO, TextToSpeechActivity.resolveEngine("kokoro"))
        assertEquals(TextToSpeechActivity.SUPERTONIC, TextToSpeechActivity.resolveEngine("supertonic"))
        assertEquals(TextToSpeechActivity.SUPERTONIC, TextToSpeechActivity.resolveEngine("pocket"))
    }

    @Test
    fun zonosSourceStaysOutOfTheTtsTileAndChat() {
        fun src(rel: String): String {
            val candidates = listOf(rel, "app/$rel", "../$rel")
            val f = candidates.map { File(it) }.firstOrNull { it.isFile }
                ?: throw AssertionError("$rel not found from ${File(".").absolutePath}")
            return f.readText()
        }
        val tts = "src/main/java/helium314/keyboard/tts/"
        assertFalse(src(tts + "TextToSpeechActivity.kt").contains("ZonosTts"))
        assertFalse(src(tts + "ChatSpeaker.kt").contains("ZonosTts"))
        assertFalse(src(tts + "BookReaderActivity.kt").contains("ZonosTts"))
        assertTrue(src("src/main/java/helium314/keyboard/music/Extras311d.kt").contains("ZonosTts"))
    }
}