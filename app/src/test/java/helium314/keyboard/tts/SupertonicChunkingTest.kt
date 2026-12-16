// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R7-4 (Supertonic 3 chunking): chunking must split strictly at sentence boundaries, never
 * mid-word, group short sentences up to the ceiling, and trim per-chunk edge silence without
 * clicks. Plain JUnit — all functions under test are pure.
 */
class SupertonicChunkingTest {

    // ---- splitSentences: strict sentence boundaries ----

    @Test
    fun `semicolons and colons do not split normal sentences`() {
        val text = "one; two: three"
        assertEquals(listOf(text), SupertonicTts.splitSentences(text))
    }

    @Test
    fun `splits cleanly at dot exclamation question and newline`() {
        val endings = listOf(".", "!", "?")
        val sentences = (1..8).map {
            "Sentence number $it with enough words to force the chunk buffer to flush" + endings[it % 3]
        }
        val text = sentences.take(4).joinToString(" ") + "\n" + sentences.drop(4).joinToString(" ")
        val parts = SupertonicTts.splitSentences(text)
        assertTrue("chunking must flush at boundaries, got: $parts", parts.size > 1)
        for (p in parts) {
            assertTrue("chunk must end at a sentence boundary: $p", endsAtSentenceBoundary(p))
            assertFalse("chunk must not contain a newline: $p", p.contains('\n'))
        }
        assertEquals(text.replace("\n", " "), parts.joinToString(" "))
    }

    @Test
    fun `short sentences are grouped but never exceed the ceiling`() {
        val text = (1..40).joinToString(" ") { "Sentence number $it is short." }
        val parts = SupertonicTts.splitSentences(text)
        assertTrue("expected multiple chunks", parts.size > 1)
        for (p in parts) {
            assertTrue("chunk too long (${p.length}): $p", p.length <= SupertonicTts.CHUNK_CEILING)
            assertTrue("chunk must end at a sentence boundary: $p", endsAtSentenceBoundary(p))
        }
        assertEquals(text, parts.joinToString(" "))
    }

    @Test
    fun `overlong sentence is split at clause punctuation and reconstructs exactly`() {
        val clause = "and then it kept going on for a very long while"
        val sentence = (1..12).joinToString(", ") { "$clause $it" }
        assertTrue(sentence.length > SupertonicTts.CHUNK_CEILING)
        val parts = SupertonicTts.splitSentences(sentence)
        assertTrue("expected clause splits", parts.size > 1)
        assertEquals(sentence, parts.joinToString(" "))
        for (p in parts) assertTrue("chunk too long (${p.length})", p.length <= SupertonicTts.CHUNK_CEILING)
    }

    @Test
    fun `punctuation free long text splits at whitespace only and never mid-word`() {
        val words = (1..200).joinToString(" ") { "word$it" }
        assertTrue(words.length > SupertonicTts.CHUNK_CEILING)
        val parts = SupertonicTts.splitSentences(words)
        assertTrue("expected whitespace splits", parts.size > 1)
        assertEquals(words, parts.joinToString(" "))
        for (p in parts) {
            assertTrue("chunk too long (${p.length})", p.length <= SupertonicTts.CHUNK_CEILING)
            // every token is a whole word — a mid-word cut would leave a fragment like "rd123"
            assertTrue("mid-word fragment in: $p", p.split(" ").all { it.startsWith("word") })
        }
    }

    // ---- trimEdgeSilence ----

    private fun tone(samples: Int, sr: Int): FloatArray =
        FloatArray(samples) { (kotlin.math.sin(2.0 * Math.PI * 220.0 * it / sr)).toFloat() * 0.5f }

    @Test
    fun `trimEdgeSilence trims 500ms zeros around a 200ms tone within limits`() {
        val sr = 1000
        val input = FloatArray(500 + 200 + 500)
        val t = tone(200, sr)
        t.forEachIndexed { i, v -> input[500 + i] = v }
        val out = SupertonicTts.trimEdgeSilence(input, sr)
        assertTrue("too long after trim: ${out.size}", out.size <= 25 + 200 + 60)
        assertTrue("all speech must be kept: ${out.size}", out.size >= 200)
        var peak = 0f
        for (v in out) peak = maxOf(peak, kotlin.math.abs(v))
        assertTrue("speech lost during trim", peak >= 0.4f)
        assertEquals("fade-in must start at zero", 0.0f, out[0], 1e-6f)
        assertEquals("fade-out must end at zero", 0.0f, out[out.lastIndex], 1e-6f)
    }

    @Test
    fun `trimEdgeSilence applies click-free fade to tone-only input`() {
        val sr = 1000
        val out = SupertonicTts.trimEdgeSilence(tone(200, sr), sr)
        assertEquals(200, out.size)
        assertEquals(0.0f, out[0], 1e-6f)
        assertEquals(0.0f, out[out.lastIndex], 1e-6f)
    }

    @Test
    fun `trimEdgeSilence handles all-silence and empty input safely`() {
        val sr = 1000
        assertEquals(0, SupertonicTts.trimEdgeSilence(FloatArray(500) { 0.001f }, sr).size)
        assertEquals(0, SupertonicTts.trimEdgeSilence(FloatArray(0), sr).size)
    }

    // ---- generation config: no per-chunk double silence ----

    @Test
    fun `gen config has no per-chunk double silence padding`() {
        val cfg = SupertonicTts.buildGenConfig(SupertonicTts.VOICES[0], 1.0f, 8)
        val sd = cfg.extra?.get("silence_duration")
        assertNotEquals("0.22", sd)
        assertEquals("0.0", sd)
    }

    // ---- BookReader silence gating helper ----

    @Test
    fun `endsAtSentenceBoundary pins`() {
        assertTrue(endsAtSentenceBoundary("Hello world."))
        assertTrue(endsAtSentenceBoundary("He said, \"Hi!\""))
        assertFalse(endsAtSentenceBoundary("walking down the road,"))
        assertFalse(endsAtSentenceBoundary("walking down the road"))
    }

    // ---- R8-2: splitReaderSentenceChunks smooth ramp + clause-boundary backtracking ----

    @Test
    fun `jarrod sentence chunk 0 cuts at clause and chunk 1 stays at most 15 words`() {
        val words = "When the floodwaters rise, Manu ties his vessel to a horn on the giant fish's head using a cosmic serpent as a rope to save humanity from the deluge.".split(" ")
        val chunks = splitReaderSentenceChunks(words, fastFirstChunk = true)
        assertTrue("expected multiple chunks, got ${chunks.size}", chunks.size >= 2)
        val first = chunks[0].second.joinToString(" ")
        assertEquals("chunk #0 must cut cleanly at the clause, got: $first", "When the floodwaters rise,", first)
        assertFalse("chunk #0 must not slice mid-phrase at 'horn on'", first.contains("horn"))
        assertTrue("chunk #1 must be <= 15 words, got ${chunks[1].second.size}", chunks[1].second.size <= 15)
        // Exact reconstruction: contiguous offsets, zero dropped/duplicated words.
        var off = 0
        for ((start, cw) in chunks) {
            assertEquals("offset drift at $start", off, start)
            assertEquals(words.subList(start, start + cw.size), cw)
            off += cw.size
        }
        assertEquals(words, chunks.flatMap { it.second })
        assertEquals(words.size, off)
    }

    @Test
    fun `multi-sentence paragraph ramps smoothly and prefers clause boundaries`() {
        val sentences = (1..6).map { "alpha bravo charlie delta echo foxtrot golf hotel india julia kilo mike$it." }
        val para = (sentences + listOf(
            "one, two, three, four, five, six, seven, eight, nine, ten, eleven, twelve, thirteen, fourteen, fifteen, sixteen",
        )).joinToString(" ")
        val words = para.split(" ")
        val chunks = splitReaderSentenceChunks(words, fastFirstChunk = true)
        assertTrue("expected several chunks, got ${chunks.size}", chunks.size >= 3)
        assertTrue("chunk #0 must respect the 16-word hard max, got ${chunks[0].second.size}", chunks[0].second.size <= 16)
        assertTrue("chunk #1 must never jump to 28 words (<= 15), got ${chunks[1].second.size}", chunks[1].second.size <= 15)
        assertTrue("chunk #2 must stay <= 21 words, got ${chunks[2].second.size}", chunks[2].second.size <= 21)
        for (ci in 3 until chunks.size) {
            assertTrue("steady-state chunk #$ci must stay <= 28, got ${chunks[ci].second.size}", chunks[ci].second.size <= 28)
        }
        var off = 0
        for ((start, cw) in chunks) {
            assertEquals("offset drift", off, start)
            off += cw.size
        }
        assertEquals(words, chunks.flatMap { it.second })
        // Boundary preference: every non-final chunk cut lands on a sentence end or clause
        // punctuation, never a bare mid-phrase word.
        for (ci in 0 until chunks.lastIndex) {
            val last = chunks[ci].second.last()
            assertTrue("chunk #$ci must end on a sentence/clause boundary, got: $last",
                endsAtSentenceBoundary(last) || isClauseEnd(last))
        }
    }

    @Test
    fun `backtracking at exact hardMax on final word never drops tail words`() {
        // Exactly 16 words (= chunk #0 hardMax) with a comma at word 4 and no later punctuation.
        val words = "When the floodwaters rise, Manu ties his vessel to a horn on the giant fish head".split(" ")
        assertEquals(16, words.size)
        val chunks = splitReaderSentenceChunks(words, fastFirstChunk = true)
        assertEquals(2, chunks.size)
        assertEquals("When the floodwaters rise,", chunks[0].second.joinToString(" "))
        assertEquals(words, chunks.flatMap { it.second })
        assertEquals(0, chunks[0].first)
        assertEquals(4, chunks[1].first)
    }
}