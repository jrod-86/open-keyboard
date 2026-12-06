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
 * Uses full-precision FP32 ONNX weights (fixes INT8 speaker drift/morphing reported in sherpa-onnx#3172),
 * Kyutai's official single-speaker reference voices pre-resampled to 24 kHz for 100% embedding cache hits,
 * deterministic low-temperature conditioning, and sentence normalization (PR #4292) (tests 452–453, Jarrod).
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
        "https://huggingface.co/csukuangfj2/sherpa-onnx-pocket-tts-2026-01-26/resolve/5a22659f9d846e970383c8efdb80d9b705a191ee/"
    private const val VOICES_REPO =
        "https://huggingface.co/kyutai/tts-voices/resolve/323332d33f997de8394f24a193e1a76df720e01a/"

    private class ModelFile(val url: String, val localName: String, val size: Long, val sha: String)

    // Kyutai's official curated single-speaker English studio voices
    val VOICES = listOf(
        // Female
        Voice("alba", "Alba", true, "🇬🇧", "Warm & natural · Velvet default", "voices/alba.wav"),
        Voice("bria", "Bria", true, "🇺🇸", "Bright & expressive", "voices/bria.wav"),
        Voice("fantine", "Fantine", true, "🇬🇧", "Soft & clear", "voices/fantine.wav"),
        Voice("eponine", "Eponine", true, "🇬🇧", "Warm & expressive", "voices/eponine.wav"),
        // Male
        Voice("marius", "Marius", false, "🇺🇸", "Warm & conversational", "voices/marius.wav"),
        Voice("javert", "Javert", false, "🇺🇸", "Deep & authoritative", "voices/javert.wav"),
        Voice("jean", "Jean", false, "🇺🇸", "Gentle & clear", "voices/jean.wav"),
        Voice("oliver", "Oliver", false, "🇬🇧", "Calm & steady", "voices/oliver.wav"),
    )

    private val FILES = listOf(
        // Full-precision FP32 models (fixes INT8 vocal identity drift in sherpa-onnx#3172)
        ModelFile(POCKET_REPO + "lm_flow.onnx", "lm_flow.onnx", 39097094L, "79c013a554a54e63319c33c0cc8830cbbedc9b7e448ae7e26f7923ae11f9873e"),
        ModelFile(POCKET_REPO + "lm_main.onnx", "lm_main.onnx", 302742148L, "255d1a9263c5abdf36034abfc19c11d21cc5f40f0f87d8361288e972cbd5c578"),
        ModelFile(POCKET_REPO + "encoder.onnx", "encoder.onnx", 72713165L, "e8f2f6d301ffb96e398b138a7dc6d3038622d236044636b73d920bab85890260"),
        ModelFile(POCKET_REPO + "decoder.onnx", "decoder.onnx", 41478706L, "f267880fde6c58b17b0a8f3647eaf8dcfad321f833f32d583ebc2fb2d1a15f10"),
        ModelFile(POCKET_REPO + "text_conditioner.onnx", "text_conditioner.onnx", 16388343L, "0b84e837d7bfaf2c896627b03e3f080320309f37f4fc7df7698c644f7ba5e6b1"),
        ModelFile(POCKET_REPO + "vocab.json", "vocab.json", 69478L, "6fb646346cf931016f70c4921aab0900ce7a304b893cb02135c74e294abfea01"),
        ModelFile(POCKET_REPO + "token_scores.json", "token_scores.json", 123616L, "5be2f278caf9b9800741f0fd82bff677f4943ec764c356f907213434b622d958"),
        ModelFile(POCKET_REPO + "LICENSE", "LICENSE", 18655L, "fe7b4ce83b8381cc5b216bbb4af73c570688d1b819c73bbaed8ca401f4677cd6"),
        // 8 official curated single-speaker English voice clips (all SHA-256 verified)
        ModelFile(VOICES_REPO + "alba-mackenna/casual.wav", "voices/alba.wav", 958542L, "46264e83cb99115c3d210260e029117566d9c64f20266d10daa78107759ede3e"),
        ModelFile(POCKET_REPO + "test_wavs/bria.wav", "voices/bria.wav", 2152986L, "4ff24b228cd0e44e9174689ce5c4aa8c00a570554aed39044cb76d9640e6896d"),
        ModelFile(VOICES_REPO + "vctk/p244_023_enhanced.wav", "voices/fantine.wav", 674852L, "5f07d4e2a3f20a15572aae885156b43ef3fc12ef3812996fd135680d9956448b"),
        ModelFile(VOICES_REPO + "vctk/p262_023_enhanced.wav", "voices/eponine.wav", 716330L, "a13c27fb47627b05223691a0ef2974358a18c886e6c2f9d2762ff1d02c20926b"),
        ModelFile(VOICES_REPO + "voice-donations/Selfie.wav", "voices/marius.wav", 480044L, "076968c3122520f3412eb7090e8c1c3f75fe57be1e24a2f96465583d84c71e16"),
        ModelFile(VOICES_REPO + "voice-donations/Butter.wav", "voices/javert.wav", 480044L, "b889e080eec3efa824bddaf875b4f531d75464f88128d08941ae648d9d3ade70"),
        ModelFile(VOICES_REPO + "ears/p010/freeform_speech_01_enhanced.wav", "voices/jean.wav", 640044L, "a5a00cb7dd838006bb43f6a9d0c505e79be7ddca9ef1e472d80191d22cb8a784"),
        ModelFile(VOICES_REPO + "vctk/p227_023_enhanced.wav", "voices/oliver.wav", 811484L, "d1731d079f91210b30600554b38b2a8d122ab3692362ea750d71a6333157c500"),
    )

    // Clean up obsolete test-452 INT8/conversational files when upgrading to FP32
    private val LEGACY_FILES = listOf(
        "lm_flow.int8.onnx", "lm_main.int8.onnx", "decoder.int8.onnx",
        "voices/clara.wav", "voices/elena.wav", "voices/marcus.wav", "voices/arthur.wav", "voices/nolan.wav",
    )

    val TOTAL_BYTES = FILES.sumOf { it.size }

    fun dir(ctx: Context) = File(ctx.filesDir, "tts-models/pocket-v1")
    fun installed(ctx: Context) = FILES.all { File(dir(ctx), it.localName).length() == it.size }
    fun missingBytes(ctx: Context) = FILES.filter { File(dir(ctx), it.localName).length() != it.size }.sumOf { it.size }

    fun download(ctx: Context, cancel: () -> Boolean, onProgress: (Float) -> Unit) {
        val d = dir(ctx).apply { mkdirs() }
        // Free obsolete INT8/legacy files before downloading FP32 upgrade
        for (old in LEGACY_FILES) runCatching { File(d, old).delete() }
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
    private val refCache = ConcurrentHashMap<String, FloatArray>()

    private fun engineLocked(ctx: Context, maxThreads: Int): OfflineTts {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, maxThreads.coerceAtLeast(1))
        tts?.let { if (loadedThreads == threads) return it }
        tts?.release(); tts = null
        val d = dir(ctx)
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                pocket = OfflineTtsPocketModelConfig(
                    lmFlow = File(d, "lm_flow.onnx").path,
                    lmMain = File(d, "lm_main.onnx").path,
                    encoder = File(d, "encoder.onnx").path,
                    decoder = File(d, "decoder.onnx").path,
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
        Log.w(TAG, "PocketTTS (FP32) ready in ${System.currentTimeMillis() - t0} ms (threads=$threads)")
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

    /** Returns reference audio pre-resampled to 24 kHz mono float so sherpa-onnx hits its voice embedding cache 100%. */
    private fun refFor(ctx: Context, voice: Voice): FloatArray {
        val file = voice.customWav ?: File(dir(ctx), voice.wavFileName)
        return refCache.getOrPut(file.absolutePath) { readWavMono24k(file) }
    }

    /**
     * Prepares each text chunk per Kyutai / sherpa-onnx PR #4292:
     * trims whitespace, strips trailing comma/colon/semicolon, capitalizes the first letter,
     * and ensures terminal punctuation so Pocket-TTS never drops first words or loses EOS.
     */
    private fun prepareText(raw: String): String {
        var s = raw.trim().replace(Regex("\\s+"), " ")
        if (s.isEmpty()) return ""
        while (s.isNotEmpty() && s.last() in charArrayOf(',', ';', ':', '-', '—', '–')) {
            s = s.dropLast(1).trimEnd()
        }
        if (s.isEmpty()) return ""
        val first = s[0]
        if (first.isLowerCase()) {
            s = first.titlecaseChar() + s.substring(1)
        }
        val last = s.last()
        if (last.isLetterOrDigit() || last == '"' || last == '\'' || last == ')') {
            s += "."
        }
        return s
    }

    private fun buildGenConfig(refAudio24k: FloatArray, speed: Float): GenerationConfig = GenerationConfig(
        speed = speed.coerceIn(0.6f, 1.8f),
        referenceAudio = refAudio24k,
        referenceSampleRate = RATE,
        numSteps = 5,
        extra = mapOf(
            // Lower temperature + fixed seed locks speaker timbre & accent consistently across sentences
            "temperature" to "0.45",
            "seed" to "42",
            // Larger Mimi decode chunk (50 frames = 4 s) removes mid-sentence timbre seams (sherpa-onnx#3172)
            "chunk_size" to "50",
            // Hard ceiling (~20 s) so a short/unusual chunk can never hang waiting for EOS
            "max_frames" to "260",
        ),
    )

    /** Synthesizes the full text in one call, thread-safe with soft peak limiting. */
    fun generate(
        ctx: Context,
        voice: Voice,
        text: String,
        speed: Float = 1.0f,
        maxThreads: Int = 2,
        isCancelled: () -> Boolean = { false },
    ): FloatArray {
        val clean = prepareText(text)
        if (clean.isEmpty() || isCancelled()) return FloatArray(0)
        val refAudio = refFor(ctx, voice)
        lock.lock()
        try {
            if (isCancelled()) return FloatArray(0)
            val eng = engineLocked(ctx, maxThreads)
            if (isCancelled()) return FloatArray(0)
            val raw = eng.generateWithConfig(clean, buildGenConfig(refAudio, speed)).samples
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
        val clean = prepareText(text)
        if (clean.isEmpty() || isCancelled()) return
        val refAudio = refFor(ctx, voice)
        lock.lock()
        try {
            if (isCancelled()) return
            val eng = engineLocked(ctx, maxThreads)
            if (isCancelled()) return
            eng.generateWithConfigAndCallback(clean, buildGenConfig(refAudio, speed), SpeechChunks { samples ->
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

    /**
     * Parses RIFF/WAVE (PCM 16/24/32-bit or IEEE float, mono or stereo) into mono float[-1..1]
     * and cleanly resamples to 24,000 Hz once (capped to 10 s) so sherpa-onnx never resamples per chunk.
     */
    private fun readWavMono24k(file: File): FloatArray {
        val bytes = file.readBytes()
        require(bytes.size > 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE") {
            "Not a valid WAV file: ${file.name}"
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = 1
        var channels = 1
        var sampleRate = RATE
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
        val maxFrames = minOf(dataSize / frameSize, sampleRate * 10)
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
                        val b2 = bytes[offset + 2].toInt()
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
        if (sampleRate == RATE || mono.size < 4) return mono
        // Gentle anti-alias 2-pass box/LPF when downsampling (48 kHz / 32 kHz -> 24 kHz)
        val src = if (sampleRate > RATE) {
            val lp = FloatArray(mono.size)
            val alpha = (RATE.toFloat() / sampleRate).coerceIn(0.15f, 0.9f)
            var y = mono[0]
            for (i in mono.indices) {
                y += alpha * (mono[i] - y)
                lp[i] = y
            }
            lp
        } else mono
        val outLen = ((src.size.toLong() * RATE) / sampleRate).toInt().coerceIn(1, RATE * 10)
        val out = FloatArray(outLen)
        val ratio = sampleRate.toDouble() / RATE.toDouble()
        for (i in 0 until outLen) {
            val posF = i * ratio
            val idx = posF.toInt()
            val frac = (posF - idx).toFloat()
            val s0 = src[idx.coerceIn(0, src.lastIndex)]
            val s1 = src[(idx + 1).coerceIn(0, src.lastIndex)]
            out[i] = s0 + (s1 - s0) * frac
        }
        return out
    }
}
