// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock

/**
 * Supertonic 3 (MIT license, Supertone Inc.) running natively on-device via sherpa-onnx.
 * Ultra-fast (~6x faster than real time on CPU), studio 44.1 kHz audio, ~145 MB total download,
 * 10 fixed rock-solid speaker voices (5 Female + 5 Male) with native speed control and zero
 * voice drift (test 454, Jarrod).
 */
object SupertonicTts {
    private const val TAG = "SupertonicTts"
    const val RATE = 44100

    /** Max characters per TTS chunk; sentences longer than this are split at clause punctuation. */
    const val CHUNK_CEILING = 340

    class Voice(
        val id: String,
        val sid: Int,
        val name: String,
        val female: Boolean,
        val flag: String,
        val about: String,
        val grade: String = "",
    )

    private const val REPO =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/resolve/cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4/"

    private class ModelFile(val localName: String, val size: Long, val sha: String)

    // 10 curated studio speakers in Supertonic 3 voice.bin (sid 0..4 Female F1..F5, sid 5..9 Male M1..M5)
    // Jarrod's ratings; listed highest-rated first (see VoiceCatalog).
    val VOICES = listOf(
        Voice("f1", 0, "Aria", true, "🇺🇸", "Warm & natural · studio default", "A+"),
        Voice("m1", 5, "Liam", false, "🇺🇸", "Rich & steady narrator", "A+"),
        Voice("f2", 1, "Maya", true, "🇺🇸", "Calm & smooth", "A"),
        Voice("f3", 2, "Chloe", true, "🇺🇸", "Bright & clear", "A-"),
        Voice("m4", 8, "Lucas", false, "🇺🇸", "Smooth & relaxed", "A-"),
        Voice("m5", 9, "Arthur", false, "🇬🇧", "Refined British narrator", "A-"),
        Voice("f5", 4, "Clara", true, "🇬🇧", "Warm British narrator", "B+"),
        Voice("m3", 7, "Ethan", false, "🇺🇸", "Lively & conversational", "B+"),
        Voice("m2", 6, "Noah", false, "🇺🇸", "Deep & resonant", "B"),
        Voice("f4", 3, "Zoe", true, "🇺🇸", "Crisp & energetic", "C"),
    )

    private val FILES = listOf(
        ModelFile("duration_predictor.int8.onnx", 3700147L, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db"),
        ModelFile("text_encoder.int8.onnx", 36416150L, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff"),
        ModelFile("vector_estimator.int8.onnx", 78400833L, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd"),
        ModelFile("vocoder.int8.onnx", 25991073L, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152"),
        ModelFile("tts.json", 8253L, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09"),
        ModelFile("unicode_indexer.bin", 262144L, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30"),
        ModelFile("voice.bin", 517168L, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8"),
        ModelFile("LICENSE", 1070L, "0dfe0d0ba84416fe3879d9a34f4909d8d0137c78d1e95834177b0414ac096fa2"),
    )

    val TOTAL_BYTES = FILES.sumOf { it.size }

    fun dir(ctx: Context) = File(ctx.filesDir, "tts-models/supertonic3-v1")

    /** Auto-cleans the superseded Pocket-TTS directory (~480 MB) from tests 452-453 once. */
    fun cleanLegacyPocket(ctx: Context) {
        val old = File(ctx.filesDir, "tts-models/pocket-v1")
        if (old.exists()) {
            runCatching { old.deleteRecursively() }
            Log.i(TAG, "Cleaned up legacy pocket-v1 model directory")
        }
    }

    fun installed(ctx: Context): Boolean {
        cleanLegacyPocket(ctx)
        return FILES.all { File(dir(ctx), it.localName).length() == it.size }
    }

    fun missingBytes(ctx: Context): Long =
        FILES.filter { File(dir(ctx), it.localName).length() != it.size }.sumOf { it.size }

    fun download(ctx: Context, cancel: () -> Boolean, onProgress: (Float) -> Unit) {
        cleanLegacyPocket(ctx)
        val d = dir(ctx).apply { mkdirs() }
        var done = FILES.filter { File(d, it.localName).length() == it.size }.sumOf { it.size }
        for (f in FILES) {
            val target = File(d, f.localName)
            if (target.length() == f.size) continue
            val part = File(d, f.localName + ".part")
            val digest = MessageDigest.getInstance("SHA-256")
            var url = URL(REPO + f.localName)
            var conn: HttpURLConnection
            var redirects = 0
            while (true) {
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                val code = conn.responseCode
                if (code in 300..399 && redirects++ < 6) {
                    url = URL(url, conn.getHeaderField("Location"))
                    conn.disconnect()
                    continue
                }
                if (code != 200) throw IllegalStateException("HTTP $code for ${f.localName}")
                break
            }
            try {
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var last = 0L
                        while (true) {
                            if (cancel()) throw InterruptedException()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            if (done - last > 512 * 1024) {
                                last = done
                                onProgress((done.toFloat() / TOTAL_BYTES).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            if (hex != f.sha || part.length() != f.size) {
                part.delete()
                throw IllegalStateException("bad download: ${f.localName}")
            }
            if (!part.renameTo(target)) throw IllegalStateException("could not save ${f.localName}")
        }
        onProgress(1f)
    }

    fun delete(ctx: Context) {
        release()
        dir(ctx).deleteRecursively()
    }

    // ---- native sherpa-onnx Supertonic 3 engine ----

    private val lock = ReentrantLock()
    private var tts: OfflineTts? = null
    private var loadedThreads: Int? = null

    private fun engineLocked(ctx: Context, maxThreads: Int): OfflineTts {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, maxThreads.coerceAtLeast(1))
        tts?.let { if (loadedThreads == threads) return it }
        tts?.release(); tts = null
        val d = dir(ctx)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                supertonic = OfflineTtsSupertonicModelConfig(
                    durationPredictor = File(d, "duration_predictor.int8.onnx").path,
                    textEncoder = File(d, "text_encoder.int8.onnx").path,
                    vectorEstimator = File(d, "vector_estimator.int8.onnx").path,
                    vocoder = File(d, "vocoder.int8.onnx").path,
                    ttsJson = File(d, "tts.json").path,
                    unicodeIndexer = File(d, "unicode_indexer.bin").path,
                    voiceStyle = File(d, "voice.bin").path,
                ),
                numThreads = threads,
            ),
            maxNumSentences = 4,
        )
        val t0 = System.currentTimeMillis()
        val e = OfflineTts(config = config)
        Log.w(TAG, "Supertonic 3 ready in ${System.currentTimeMillis() - t0} ms (threads=$threads)")
        tts = e; loadedThreads = threads
        return e
    }

    fun warm(ctx: Context, maxThreads: Int = 2) {
        if (!installed(ctx)) return
        lock.lock()
        try {
            engineLocked(ctx, maxThreads)
        } finally {
            lock.unlock()
        }
    }

    internal fun buildGenConfig(voice: Voice, speed: Float, steps: Int): GenerationConfig = GenerationConfig(
        sid = voice.sid,
        speed = speed.coerceIn(0.6f, 1.8f),
        numSteps = steps.coerceIn(3, 12),
        extra = mapOf(
            "lang" to "en",
            "silence_duration" to "0.0",
            "max_len" to "300",
        ),
    )

    /** Synthesizes the full text in one call, thread-safe with soft peak limiting & click-free fades. */
    fun generate(
        ctx: Context,
        voice: Voice,
        text: String,
        speed: Float = 1.0f,
        steps: Int = 8,
        maxThreads: Int = 4,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        val clean = text.trim()
        if (clean.isEmpty() || isCancelled()) return FloatArray(0)
        lock.lock()
        try {
            if (isCancelled()) return FloatArray(0)
            val eng = engineLocked(ctx, maxThreads)
            if (isCancelled()) return FloatArray(0)
            val raw = eng.generateWithConfig(clean, buildGenConfig(voice, speed, steps)).samples
            return trimEdgeSilence(polish(raw), RATE)
        } finally {
            lock.unlock()
        }
    }

    /**
     * Streaming synthesis: splits long passages into natural sentence pieces so the very first
     * sentence plays in <0.5 s and cancellation stops cleanly between sentences.
     */
    fun generateStream(
        ctx: Context,
        voice: Voice,
        text: String,
        speed: Float = 1.0f,
        steps: Int = 8,
        maxThreads: Int = 4,
        isCancelled: () -> Boolean = { false },
        onChunk: (FloatArray) -> Boolean,
    ) {
        val clean = text.trim()
        if (clean.isEmpty() || isCancelled()) return
        val pieces = splitSentences(clean)
        for (piece in pieces) {
            if (isCancelled()) return
            val samples = generate(ctx, voice, piece, speed = speed, steps = steps, maxThreads = maxThreads, isCancelled = isCancelled)
            if (isCancelled()) return
            if (samples.isNotEmpty() && !onChunk(samples)) return
        }
    }

    fun release() {
        lock.lock()
        try {
            tts?.release(); tts = null; loadedThreads = null
        } finally {
            lock.unlock()
        }
    }

    /**
     * Splits text into TTS chunks strictly at sentence boundaries: `[.!?]+` followed by whitespace
     * or a newline. Short sentences are grouped up to [CHUNK_CEILING] characters; a single sentence
     * longer than that is split at clause punctuation (`,` `;` `:` em/en dash) with a whitespace
     * fallback, never mid-word.
     */
    internal fun splitSentences(text: String): List<String> {
        val sentences = text.split(Regex("\\n+|(?<=[.!?]+)\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        val buf = StringBuilder()
        for (s in sentences) {
            if (s.length > CHUNK_CEILING) {
                if (buf.isNotEmpty()) {
                    out += buf.toString().trim()
                    buf.setLength(0)
                }
                out += splitLongSentence(s)
                continue
            }
            if (buf.isNotEmpty() && buf.length + 1 + s.length > CHUNK_CEILING) {
                out += buf.toString().trim()
                buf.setLength(0)
            }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(s)
        }
        if (buf.isNotEmpty()) out += buf.toString().trim()
        return out.filter { it.isNotEmpty() }
    }

    /** Splits one overlong sentence at clause punctuation near the ceiling, else at whitespace; never mid-word. */
    private fun splitLongSentence(sentence: String): List<String> {
        val out = ArrayList<String>()
        var rest = sentence
        while (rest.length > CHUNK_CEILING) {
            var cut = -1
            for (i in CHUNK_CEILING downTo 1) {
                val c = rest[i - 1]
                if (c == ',' || c == ';' || c == ':' || c == '\u2014' || c == '\u2013') {
                    cut = i
                    break
                }
            }
            if (cut < 0) {
                for (i in CHUNK_CEILING downTo 1) {
                    if (rest[i - 1].isWhitespace()) {
                        cut = i
                        break
                    }
                }
            }
            if (cut < 0) cut = rest.length
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /**
     * Trims leading/trailing silence from synthesized audio so chunks neither start nor end with
     * dead air, then applies a ~5 ms cosine fade at both edges to avoid clicks.
     */
    internal fun trimEdgeSilence(
        samples: FloatArray,
        sampleRate: Int,
        maxLeadMs: Int = 25,
        maxTrailMs: Int = 60,
        threshold: Float = 0.008f,
    ): FloatArray {
        if (samples.isEmpty()) return samples
        var first = -1
        var last = -1
        for (i in samples.indices) {
            if (kotlin.math.abs(samples[i]) >= threshold) {
                if (first < 0) first = i
                last = i
            }
        }
        if (first < 0) return FloatArray(0)
        val leadKeep = (sampleRate * maxLeadMs / 1000).coerceAtMost(first)
        val trailKeep = (sampleRate * maxTrailMs / 1000).coerceAtMost(samples.lastIndex - last)
        val start = (first - leadKeep).coerceAtLeast(0)
        val end = (last + trailKeep).coerceAtMost(samples.lastIndex)
        val out = samples.copyOfRange(start, end + 1)
        if (out.size >= 2) {
            val fade = ((sampleRate * 0.005f).toInt()).coerceIn(1, out.size / 2)
            for (i in 0 until fade) {
                val g = 0.5f * (1f - kotlin.math.cos(Math.PI * i / fade).toFloat())
                out[i] *= g
                out[out.lastIndex - i] *= g
            }
        }
        return out
    }

    /** Gentle peak limiter + click-free 6 ms cosine edge fades (44.1 kHz studio output). */
    private fun polish(input: FloatArray): FloatArray {
        if (input.isEmpty()) return input
        val out = input.copyOf()
        for (i in out.indices) {
            var s = out[i]
            if (!s.isFinite()) s = 0f
            val absS = kotlin.math.abs(s)
            if (absS > 0.92f) {
                val excess = (absS - 0.92f) / 0.08f
                val lim = 0.92f + 0.06f * kotlin.math.tanh(excess.toDouble()).toFloat()
                s = if (s >= 0f) lim else -lim
            }
            out[i] = s
        }
        val fade = (RATE * 0.006f).toInt().coerceAtMost(out.size / 6)
        for (i in 0 until fade) {
            val g = 0.5f * (1f - kotlin.math.cos(Math.PI * i / fade).toFloat())
            out[i] *= g
            out[out.lastIndex - i] *= g
        }
        return out
    }
}
