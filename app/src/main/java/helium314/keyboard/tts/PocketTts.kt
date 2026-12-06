// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsPocketModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

/**
 * VelvetVoice / Kyutai Pocket-TTS (CC-BY-4.0 / Apache-2.0) running natively on-device via sherpa-onnx.
 * Lightweight ~100M flow-matching + Mimi 24 kHz neural codec: fast real-time CPU streaming & zero-shot
 * voice conditioning with zero extra native libraries (test 452, Jarrod).
 */
object PocketTts {
    private const val TAG = "PocketTts"
    const val RATE = 24000

    class Voice(
        val id: String,
        val name: String,
        val female: Boolean,
        val flag: String,
        val about: String,
        val wavFileName: String,
        val customWav: File? = null,
    )

    private const val POCKET_REPO =
        "https://huggingface.co/csukuangfj2/sherpa-onnx-pocket-tts-int8-2026-01-26/resolve/4145e1e8ec6c81dc73a28641c6ab031ab57ea5b3/"
    private const val VOICES_REPO =
        "https://huggingface.co/kyutai/tts-voices/resolve/323332d33f997de8394f24a193e1a76df720e01a/"

    private class ModelFile(val url: String, val localName: String, val size: Long, val sha: String)

    val VOICES = listOf(
        // Female
        Voice("alba", "Alba", true, "🇬🇧", "Warm & natural · Velvet default", "voices/alba.wav"),
        Voice("bria", "Bria", true, "🇺🇸", "Bright & expressive", "voices/bria.wav"),
        Voice("clara", "Clara", true, "🇬🇧", "Crisp & clear", "voices/clara.wav"),
        Voice("elena", "Elena", true, "🇺🇸", "Friendly & lively", "voices/elena.wav"),
        // Male
        Voice("marcus", "Marcus", false, "🇺🇸", "Warm & conversational", "voices/marcus.wav"),
        Voice("arthur", "Arthur", false, "🇬🇧", "Deep & steady", "voices/arthur.wav"),
        Voice("oliver", "Oliver", false, "🇬🇧", "Calm & clear", "voices/oliver.wav"),
        Voice("nolan", "Nolan", false, "🇺🇸", "Relaxed & natural", "voices/nolan.wav"),
    )

    private val FILES = listOf(
        ModelFile(POCKET_REPO + "lm_flow.int8.onnx", "lm_flow.int8.onnx", 9962530L, "8d627d235c44a597da908e1085ebe241cbbe358964c502c5a5063d18851a5529"),
        ModelFile(POCKET_REPO + "lm_main.int8.onnx", "lm_main.int8.onnx", 76341079L, "bfc0c7e7e3d72864fa3bb2ee499f62f21ddc1474b885f5f3ca570f8be73e787e"),
        ModelFile(POCKET_REPO + "encoder.onnx", "encoder.onnx", 72713165L, "e8f2f6d301ffb96e398b138a7dc6d3038622d236044636b73d920bab85890260"),
        ModelFile(POCKET_REPO + "decoder.int8.onnx", "decoder.int8.onnx", 22693618L, "12b0857402d31aead94df19d6783b4350d1f740e811f3a3202c70ad89ae11eea"),
        ModelFile(POCKET_REPO + "text_conditioner.onnx", "text_conditioner.onnx", 16388343L, "0b84e837d7bfaf2c896627b03e3f080320309f37f4fc7df7698c644f7ba5e6b1"),
        ModelFile(POCKET_REPO + "vocab.json", "vocab.json", 69478L, "6fb646346cf931016f70c4921aab0900ce7a304b893cb02135c74e294abfea01"),
        ModelFile(POCKET_REPO + "token_scores.json", "token_scores.json", 123616L, "5be2f278caf9b9800741f0fd82bff677f4943ec764c356f907213434b622d958"),
        ModelFile(POCKET_REPO + "LICENSE", "LICENSE", 18655L, "fe7b4ce83b8381cc5b216bbb4af73c570688d1b819c73bbaed8ca401f4677cd6"),
        // 8 preset English voice reference clips (~8 MB total, all SHA-256 verified)
        ModelFile(VOICES_REPO + "alba-mackenna/casual.wav", "voices/alba.wav", 958542L, "46264e83cb99115c3d210260e029117566d9c64f20266d10daa78107759ede3e"),
        ModelFile(POCKET_REPO + "test_wavs/bria.wav", "voices/bria.wav", 2152986L, "4ff24b228cd0e44e9174689ce5c4aa8c00a570554aed39044cb76d9640e6896d"),
        ModelFile(VOICES_REPO + "vctk/p225_023_enhanced.wav", "voices/clara.wav", 777934L, "10d947a5f12cc0f3b009a91d8b22c2f9e4ecd3c42d9f63ecfbe5b8facb74004c"),
        ModelFile(VOICES_REPO + "expresso/ex04-ex03_default_001_channel1_3s.wav", "voices/elena.wav", 960044L, "d67c9de6fa8da53de8e96c0e93df5b49994993cb0b6fdf5817db630ff6592f46"),
        ModelFile(VOICES_REPO + "expresso/ex01-ex02_default_001_channel1_168s.wav", "voices/marcus.wav", 960044L, "7e196b0f345e11f4d54fbcf4376b3f1f845837f5122f7dd2e1c040410ec3c3c8"),
        ModelFile(VOICES_REPO + "vctk/p226_023_enhanced.wav", "voices/arthur.wav", 777836L, "24d12e5ffae86407fd8190448bb630c2ce60dc955ad6254dd7262d4aaf1b1f72"),
        ModelFile(VOICES_REPO + "vctk/p227_023_enhanced.wav", "voices/oliver.wav", 811484L, "d1731d079f91210b30600554b38b2a8d122ab3692362ea750d71a6333157c500"),
        ModelFile(VOICES_REPO + "expresso/ex04-ex03_default_002_channel2_239s.wav", "voices/nolan.wav", 960044L, "d718759a66c29fe840b11293bf4c7adfe2f3a76b89b1697de1c1eb5438e8bc58"),
    )

    val TOTAL_BYTES = FILES.sumOf { it.size }

    fun dir(ctx: Context) = File(ctx.filesDir, "tts-models/pocket-v1")
    fun installed(ctx: Context) = FILES.all { File(dir(ctx), it.localName).length() == it.size }
    fun missingBytes(ctx: Context) = FILES.filter { File(dir(ctx), it.localName).length() != it.size }.sumOf { it.size }

    fun download(ctx: Context, cancel: () -> Boolean, onProgress: (Float) -> Unit) {
        val d = dir(ctx).apply { mkdirs() }
        var done = FILES.filter { File(d, it.localName).length() == it.size }.sumOf { it.size }
        for (f in FILES) {
            val target = File(d, f.localName)
            target.parentFile?.mkdirs()
            if (target.length() == f.size) continue
            val part = File(d, f.localName + ".part")
            val digest = MessageDigest.getInstance("SHA-256")
            var url = URL(f.url)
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

    // ---- native sherpa-onnx Pocket-TTS engine ----

    private val lock = ReentrantLock()
    private var tts: OfflineTts? = null
    private var loadedThreads: Int? = null
    private val refCache = ConcurrentHashMap<String, Pair<FloatArray, Int>>()

    private fun engineLocked(ctx: Context, maxThreads: Int): OfflineTts {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, maxThreads.coerceAtLeast(1))
        tts?.let { if (loadedThreads == threads) return it }
        tts?.release(); tts = null
        val d = dir(ctx)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                pocket = OfflineTtsPocketModelConfig(
                    lmFlow = File(d, "lm_flow.int8.onnx").path,
                    lmMain = File(d, "lm_main.int8.onnx").path,
                    encoder = File(d, "encoder.onnx").path,
                    decoder = File(d, "decoder.int8.onnx").path,
                    textConditioner = File(d, "text_conditioner.onnx").path,
                    vocabJson = File(d, "vocab.json").path,
                    tokenScoresJson = File(d, "token_scores.json").path,
                    voiceEmbeddingCacheCapacity = 50,
                ),
                numThreads = threads,
            ),
            maxNumSentences = 1,
        )
        val t0 = System.currentTimeMillis()
        val e = OfflineTts(config = config)
        Log.w(TAG, "PocketTTS ready in ${System.currentTimeMillis() - t0} ms (threads=$threads)")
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

    private fun refFor(ctx: Context, voice: Voice): Pair<FloatArray, Int> {
        val file = voice.customWav ?: File(dir(ctx), voice.wavFileName)
        return refCache.getOrPut(file.absolutePath) { readWavMonoFloat(file) }
    }

    /** Synthesizes the full text in one call, thread-safe with soft peak limiting. */
    fun generate(
        ctx: Context,
        voice: Voice,
        text: String,
        speed: Float = 1.0f,
        maxThreads: Int = 2,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        val clean = text.trim()
        if (clean.isEmpty() || isCancelled()) return FloatArray(0)
        val (refAudio, refRate) = refFor(ctx, voice)
        lock.lock()
        try {
            if (isCancelled()) return FloatArray(0)
            val eng = engineLocked(ctx, maxThreads)
            if (isCancelled()) return FloatArray(0)
            val cfg = GenerationConfig(
                speed = speed.coerceIn(0.6f, 1.8f),
                referenceAudio = refAudio,
                referenceSampleRate = refRate,
                numSteps = 5,
            )
            val raw = eng.generateWithConfig(clean, cfg).samples
            return polish(raw)
        } finally {
            lock.unlock()
        }
    }

    /** Streaming synthesis: invokes [onChunk] as soon as each audio piece is ready; return false to stop early. */
    fun generateStream(
        ctx: Context,
        voice: Voice,
        text: String,
        speed: Float = 1.0f,
        maxThreads: Int = 2,
        isCancelled: () -> Boolean = { false },
        onChunk: (FloatArray) -> Boolean,
    ) {
        val clean = text.trim()
        if (clean.isEmpty() || isCancelled()) return
        val (refAudio, refRate) = refFor(ctx, voice)
        lock.lock()
        try {
            if (isCancelled()) return
            val eng = engineLocked(ctx, maxThreads)
            if (isCancelled()) return
            val cfg = GenerationConfig(
                speed = speed.coerceIn(0.6f, 1.8f),
                referenceAudio = refAudio,
                referenceSampleRate = refRate,
                numSteps = 5,
            )
            eng.generateWithConfigAndCallback(clean, cfg, SpeechChunks { samples ->
                if (isCancelled()) return@SpeechChunks 0
                if (samples.isEmpty()) return@SpeechChunks 1
                if (onChunk(polish(samples))) 1 else 0
            })
        } finally {
            lock.unlock()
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

    /** Gentle peak limiter + click-free edge fade (keeps Mimi 24 kHz audio crisp and clipping-free). */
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

    /** Parses RIFF/WAVE (PCM 16/24/32-bit or IEEE float, mono or stereo) into mono float[-1..1] capped to 10 s. */
    private fun readWavMonoFloat(file: File): Pair<FloatArray, Int> {
        val bytes = file.readBytes()
        require(bytes.size > 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") {
            "Not a valid WAV file: ${file.name}"
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = 1
        var channels = 1
        var sampleRate = 24000
        var bitsPerSample = 16
        var dataStart = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4)
            val chunkSize = bb.getInt(pos + 4).coerceAtLeast(0)
            pos += 8
            when (chunkId) {
                "fmt " -> if (pos + 16 <= bytes.size) {
                    audioFormat = bb.getShort(pos).toInt() and 0xFFFF
                    channels = (bb.getShort(pos + 2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = bb.getInt(pos + 4).coerceAtLeast(8000)
                    bitsPerSample = (bb.getShort(pos + 14).toInt() and 0xFFFF).coerceAtLeast(8)
                }
                "data" -> {
                    dataStart = pos
                    dataSize = minOf(chunkSize, bytes.size - pos)
                    break
                }
            }
            pos += chunkSize + (chunkSize and 1)
        }
        require(dataStart >= 0 && dataSize > 0) { "Missing data chunk in ${file.name}" }
        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val frameSize = bytesPerSample * channels
        val maxFrames = minOf(dataSize / frameSize, sampleRate * 10) // cap to 10 s for instant conditioning
        val mono = FloatArray(maxFrames)
        var offset = dataStart
        for (f in 0 until maxFrames) {
            var sum = 0f
            for (ch in 0 until channels) {
                val sample = when {
                    audioFormat == 3 && bitsPerSample == 32 -> bb.getFloat(offset)
                    bitsPerSample == 16 -> bb.getShort(offset) / 32768f
                    bitsPerSample == 24 -> {
                        val b0 = bytes[offset].toInt() and 0xFF
                        val b1 = bytes[offset + 1].toInt() and 0xFF
                        val b2 = bytes[offset + 2].toInt() // signed high byte
                        ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                    }
                    bitsPerSample == 32 -> bb.getInt(offset) / 2147483648f
                    else -> ((bytes[offset].toInt() and 0xFF) - 128) / 128f
                }
                sum += sample
                offset += bytesPerSample
            }
            mono[f] = (sum / channels).coerceIn(-1f, 1f)
        }
        return mono to sampleRate
    }
}
