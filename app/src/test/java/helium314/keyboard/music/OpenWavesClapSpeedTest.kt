// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.music

import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R11-1: the Open Waves AI listener got faster without changing what it hears. These tests pin the
 * speed-ups (a dedicated mel lock, one decoder per song, and batched ONNX with a clean fallback)
 * plus the embedding-combination math the old inline code used to do. Pure JVM: the [Clap] object's
 * initialisers only touch Compose snapshot state and nulls, so no Robolectric is needed here.
 */
class OpenWavesClapSpeedTest {

    // ---- locating Clap.kt so the source-inspection tests work from the repo root or the app module ----
    private fun clapSource(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val fromRoot = File(dir, "app/src/main/java/helium314/keyboard/music/Clap.kt")
            if (fromRoot.exists()) return fromRoot.readText()
            val fromModule = File(dir, "src/main/java/helium314/keyboard/music/Clap.kt")
            if (fromModule.exists()) return fromModule.readText()
            dir = dir.parentFile
        }
        error("Clap.kt not found from ${System.getProperty("user.dir")}")
    }

    /** Full text of the first function whose signature contains [sig], recovered by brace matching. */
    private fun functionSource(src: String, sig: String): String {
        val start = src.indexOf(sig)
        assertTrue("function not found: $sig", start >= 0)
        val open = src.indexOf('{', start)
        assertTrue("no '{' after $sig", open >= 0)
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return src.substring(start, i + 1) }
            }
            i++
        }
        error("unbalanced braces after $sig")
    }

    private fun countOf(src: String, needle: String) = src.split(needle).size - 1

    // ---- 1. melOf takes a dedicated lock and never waits behind sessionLock ----
    @Test
    fun melOfUsesDedicatedLockNotSessionLock() {
        val src = clapSource()
        assertTrue("the mel singleton must be @Volatile", src.contains("@Volatile private var mel"))
        assertTrue("a dedicated melLock must exist", src.contains("private val melLock = Any()"))
        val melOf = functionSource(src, "private fun melOf")
        assertTrue("melOf must lock on melLock", melOf.contains("synchronized(melLock)"))
        assertFalse("melOf must never touch sessionLock", melOf.contains("sessionLock"))
    }

    // ---- 2. every clip of a song is decoded with ONE extractor + codec, flushed between parts ----
    @Test
    fun listenUsesSingleDecoderExtractClipsWithFlush() {
        val src = clapSource()
        assertEquals("exactly one MediaExtractor per song", 1, countOf(src, "MediaExtractor()"))
        assertEquals("exactly one MediaCodec decoder per song", 1, countOf(src, "MediaCodec.createDecoderByType"))
        assertEquals("one seekTo call site", 1, countOf(src, "seekTo("))
        assertEquals("clips are flushed between parts", 1, countOf(src, ".flush()"))
        val extractClips = functionSource(src, "private fun extractClips")
        assertTrue("extractClips must flush between clips", extractClips.contains(".flush()"))
        assertTrue("extractClips must seek to each clip", extractClips.contains("seekTo("))
        assertTrue("listen must decode via extractClips", src.contains("extractClips(ctx, song, starts"))
    }

    // ---- 3. the embedding-combination math is unchanged ----
    private fun l2norm(v: FloatArray): Float {
        var s = 0.0
        for (x in v) s += (x * x).toDouble()
        return sqrt(s).toFloat()
    }

    private fun normalized(v: FloatArray): FloatArray {
        val n = l2norm(v).coerceAtLeast(1e-6f)
        return FloatArray(v.size) { v[it] / n }
    }

    private fun expectedCombined(clips: List<FloatArray>): FloatArray {
        val sum = FloatArray(clips[0].size)
        for (e in clips) { val n = normalized(e); for (i in sum.indices) sum[i] += n[i] }
        return normalized(sum)
    }

    @Test
    fun combineClipEmbeddingsNormalizesAndAveragesIdentically() {
        assertNull("empty input must give null", Clap.combineClipEmbeddings(emptyList()))

        // one clip: the result is that clip on the unit sphere
        val one = floatArrayOf(3f, 4f) // norm 5
        val r1 = Clap.combineClipEmbeddings(listOf(one))
        assertNotNull(r1)
        assertEquals(1.0f, l2norm(r1!!), 1e-5f)
        assertEquals(0.6f, r1[0], 1e-5f)
        assertEquals(0.8f, r1[1], 1e-5f)

        // three clips: the L2-normalised average of the three normalised vectors
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(0f, 2f)
        val c = floatArrayOf(3f, 4f)
        val r3 = Clap.combineClipEmbeddings(listOf(a, b, c))
        assertNotNull(r3)
        assertEquals(1.0f, l2norm(r3!!), 1e-5f)
        val want = expectedCombined(listOf(a, b, c))
        assertEquals(want.size, r3.size)
        for (i in want.indices) assertEquals(want[i], r3[i], 1e-5f)
    }

    // ---- 4. batched inference is used when supported and falls back cleanly otherwise ----
    @Test
    fun runWithBatchFallbackUsesBatchWhenSupportedAndFallsBackCleanly() {
        val feats = listOf(floatArrayOf(1f), floatArrayOf(2f), floatArrayOf(3f))
        val batchOut = listOf(floatArrayOf(10f), floatArrayOf(20f), floatArrayOf(30f))

        // happy path: one batched run, no single runs, no fallback flag
        var batchCalls = 0; var singleCalls = 0; var unsupported = 0
        var r = Clap.runWithBatchFallback(
            feats, batchEnabled = true,
            onBatchUnsupported = { unsupported++ },
            runBatch = { batchCalls++; batchOut },
            runSingle = { singleCalls++; it },
        )
        assertEquals(1, batchCalls); assertEquals(0, singleCalls); assertEquals(0, unsupported)
        assertEquals(batchOut.map { it.toList() }, r.map { it.toList() })

        // the build rejects batching: flag it once, then run every clip singly
        batchCalls = 0; singleCalls = 0; unsupported = 0
        r = Clap.runWithBatchFallback(
            feats, batchEnabled = true,
            onBatchUnsupported = { unsupported++ },
            runBatch = { batchCalls++; throw RuntimeException("batch rejected") },
            runSingle = { singleCalls++; floatArrayOf(it[0] * 2f) },
        )
        assertEquals(1, batchCalls); assertEquals(1, unsupported); assertEquals(3, singleCalls)
        assertEquals(listOf(listOf(2f), listOf(4f), listOf(6f)), r.map { it.toList() })

        // cancellation is not "batch unsupported": it must propagate, not trigger a fallback
        var cancelled = false
        try {
            Clap.runWithBatchFallback(
                feats, batchEnabled = true,
                onBatchUnsupported = { },
                runBatch = { throw CancellationException("cancelled") },
                runSingle = { it },
            )
        } catch (e: CancellationException) {
            cancelled = true
        }
        assertTrue("CancellationException must be rethrown, not swallowed", cancelled)

        // batching disabled: never even attempt the batched call
        batchCalls = 0; singleCalls = 0
        r = Clap.runWithBatchFallback(
            feats, batchEnabled = false,
            onBatchUnsupported = { },
            runBatch = { batchCalls++; batchOut },
            runSingle = { singleCalls++; it },
        )
        assertEquals(0, batchCalls); assertEquals(3, singleCalls)
        assertEquals(feats.map { it.toList() }, r.map { it.toList() })
    }
}