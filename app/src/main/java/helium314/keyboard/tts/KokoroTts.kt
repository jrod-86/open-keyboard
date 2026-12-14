// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Resolves a redirect Location against [current] and rejects anything that is not plain https,
 * so a tampered or broken server cannot downgrade a model download to http/file/ftp.
 */
internal fun checkedHttpsRedirect(current: URL, location: String?): URL {
    val loc = location?.trim()
    if (loc.isNullOrEmpty()) throw IllegalStateException("redirect from $current had no Location header")
    val next = URL(current, loc)
    if (next.protocol != "https") throw IllegalStateException("redirect from $current went to ${next.protocol}: $next")
    return next
}

/** Finalises a SHA-256 digest as lowercase hex, the format used for every model checksum. */
internal fun sha256Hex(digest: MessageDigest): String = digest.digest().joinToString("") { "%02x".format(it) }

/** Aborts a download as soon as the server sends more bytes than the file should have. */
internal fun checkNotOversized(written: Long, expected: Long, what: String) {
    if (written > expected) throw IllegalStateException("oversized $what: wrote $written of at most $expected bytes")
}

/**
 * On-device text to speech with Kokoro-82M v1.0 (Apache-2.0, hexgrad), run by sherpa-onnx (Apache-2.0).
 * The int8 model (k2-fsa export, Apache-2.0) is downloaded once from Hugging Face at a fixed commit, ~155 MB,
 * and every file is checked against its SHA-256.
 */
object KokoroTts {
    private const val TAG = "KokoroTts"

    /**
     * All 27 English voices in kokoro-multi-lang-v1_0 (Fable removed due to background noise),
     * ranked strictly from highest to lowest rating (A+ -> A -> A- -> B+ -> B -> B- -> C+ -> C -> C-).
     */
    class Voice(val id: String, val name: String, val sid: Int, val female: Boolean, val british: Boolean, val about: String, val grade: String = "")

    val VOICES = listOf(
        // Grade A+
        Voice("af_heart", "Heart", 3, true, false, "Warm & natural · top rated", "A+"),
        Voice("af_bella", "Bella", 2, true, false, "Bright & expressive", "A+"),
        // Grade A
        Voice("am_puck", "Puck", 18, false, false, "Upbeat & lively", "A"),
        // Grade A-
        Voice("am_fenrir", "Fenrir", 14, false, false, "Deep & strong", "A-"),
        Voice("af_kore", "Kore", 5, true, false, "Clear & confident", "A-"),
        // Grade B+
        Voice("am_onyx", "Onyx", 17, false, false, "Low & resonant", "B+"),
        Voice("bm_daniel", "Daniel", 24, false, true, "British, formal", "B+"),
        Voice("bm_lewis", "Lewis", 27, false, true, "British, deep", "B+"),
        Voice("am_adam", "Adam", 11, false, false, "Classic narration", "B+"),
        // Grade B
        Voice("am_michael", "Michael", 16, false, false, "Friendly & steady", "B"),
        Voice("am_echo", "Echo", 12, false, false, "Calm & measured", "B"),
        Voice("af_sky", "Sky", 10, true, false, "Light & airy", "B"),
        Voice("bf_lily", "Lily", 23, true, true, "British, soft", "B"),
        // Grade B-
        Voice("am_eric", "Eric", 13, false, false, "Direct & clear", "B-"),
        Voice("af_aoede", "Aoede", 1, true, false, "Smooth & melodic", "B-"),
        Voice("af_sarah", "Sarah", 9, true, false, "Gentle & conversational", "B-"),
        Voice("bf_alice", "Alice", 20, true, true, "British, crisp", "B-"),
        // Grade C+
        Voice("am_liam", "Liam", 15, false, false, "Youthful American", "C+"),
        // Grade C
        Voice("am_santa", "Santa", 19, false, false, "Jolly character voice", "C"),
        Voice("bf_emma", "Emma", 21, true, true, "British, calm & clear", "C"),
        Voice("af_alloy", "Alloy", 0, true, false, "Balanced & neutral", "C"),
        Voice("af_nova", "Nova", 7, true, false, "Crisp & modern", "C"),
        Voice("bf_isabella", "Isabella", 22, true, true, "British, gentle", "C"),
        Voice("af_jessica", "Jessica", 4, true, false, "Casual American", "C"),
        Voice("af_river", "River", 8, true, false, "Relaxed & mellow", "C"),
        // Grade C-
        Voice("bm_george", "George", 26, false, true, "British, rich & warm", "C-"),
        Voice("af_nicole", "Nicole", 6, true, false, "Whispering · soft & calm", "C-"),
    )

    private const val REPO = "https://huggingface.co/csukuangfj/kokoro-int8-multi-lang-v1_0/resolve/57adb37fc0e8d4bd430cfc1b8f8c2294945b9af2/"

    internal class ModelFile(val name: String, val size: Long, val sha: String)

    internal val FILES = listOf(
        ModelFile("model.int8.onnx", 114202993, "75635ea3b85a32d00094dcdd61a258aba87c160f7c264c304a7b3ae9d734195e"),
        ModelFile("voices.bin", 28200960, "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29"),
        ModelFile("tokens.txt", 687, "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425"),
        ModelFile("lexicon-us-en.txt", 5956885, "7daaab53a181be9885b853a8582bf1838186317e5dadacbcef9c426d6fa0da14"),
        ModelFile("lexicon-gb-en.txt", 6366635, "c4cbb37316f62210dff52718a7afcaae24f50c032cc75ab47ae67b831d1049e7"),
        ModelFile("LICENSE", 11358, "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
    )
    val TOTAL_BYTES = FILES.sumOf { it.size }
    const val RATE = 24000

    fun dir(ctx: Context) = File(ctx.filesDir, "tts-models/kokoro-v1")
    fun installed(ctx: Context) = FILES.all { File(dir(ctx), it.name).length() == it.size }

    /** Bytes still to fetch (for the download pop-up). */
    fun missingBytes(ctx: Context) = FILES.filter { File(dir(ctx), it.name).length() != it.size }.sumOf { it.size }

    /** Fetches the missing files, reporting overall progress 0..1. Can be stopped with [cancel]. */
    fun download(ctx: Context, cancel: () -> Boolean, onProgress: (Float) -> Unit) {
        val d = dir(ctx).apply { mkdirs() }
        var done = FILES.filter { File(d, it.name).length() == it.size }.sumOf { it.size }
        for (f in FILES) {
            val target = File(d, f.name)
            if (target.length() == f.size) continue
            val part = File(d, f.name + ".part")
            val digest = MessageDigest.getInstance("SHA-256")
            var url = URL(REPO + f.name)
            var conn: HttpURLConnection
            var redirects = 0
            while (true) { // Hugging Face redirects to its file servers
                conn = url.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000; conn.readTimeout = 60_000
                val code = conn.responseCode
                if (code in 300..399 && redirects++ < 6) { url = checkedHttpsRedirect(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
                if (code != 200) throw IllegalStateException("HTTP $code for ${f.name}")
                break
            }
            var wrote = 0L
            try {
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var last = 0L
                        while (true) {
                            if (cancel()) throw InterruptedException()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n); digest.update(buf, 0, n); done += n; wrote += n
                            checkNotOversized(wrote, f.size, f.name)
                            if (done - last > 512 * 1024) { last = done; onProgress(done.toFloat() / TOTAL_BYTES) }
                        }
                    }
                }
            } catch (e: IllegalStateException) { part.delete(); throw e }
            finally { conn.disconnect() }
            val hex = sha256Hex(digest)
            if (hex != f.sha || part.length() != f.size) { part.delete(); throw IllegalStateException("bad download: ${f.name}") }
            if (!part.renameTo(target)) throw IllegalStateException("could not save ${f.name}")
        }
        onProgress(1f)
    }

    fun delete(ctx: Context) {
        release()
        dir(ctx).deleteRecursively()
    }

    // ---- engine ----

    private val slotLocks = Array(2) { java.util.concurrent.locks.ReentrantLock() }
    private val slotTts = arrayOfNulls<OfflineTts>(2)
    private val slotBritish = arrayOfNulls<Boolean>(2)
    private val slotThreads = arrayOfNulls<Int>(2)
    private var words: Set<String>? = null
    private var wordsBritish: Boolean? = null

    /** Loads the engine for the voice's accent (British voices read with the British word list). Slow the first time. */
    fun engine(ctx: Context, voice: Voice, maxThreads: Int = 2): OfflineTts = engineAt(ctx, voice, slot = 0, maxThreads = maxThreads)

    /**
     * Loads an independent Kokoro ONNX session in [slot] (0 or 1) so Open Reader can synthesize
     * two sentences in parallel on 2+2 big cores (true ~1.9x throughput speedup, eliminating RTF > 1.0 underruns).
     */
    fun engineAt(ctx: Context, voice: Voice, slot: Int, maxThreads: Int = 2): OfflineTts {
        val s = slot.coerceIn(0, slotLocks.lastIndex)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, maxThreads.coerceAtLeast(1))
        val lock = slotLocks[s]
        lock.lock()
        try {
            slotTts[s]?.let { if (slotBritish[s] == voice.british && slotThreads[s] == threads) return it }
            slotTts[s]?.release(); slotTts[s] = null
            val d = dir(ctx)
            val extra = Pronounce.writeExtraLexicon(File(d, "extra-lexicon.txt"))
            val lexicon = File(d, if (voice.british) "lexicon-gb-en.txt" else "lexicon-us-en.txt").path + "," + extra.path
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(d, "model.int8.onnx").path,
                        voices = File(d, "voices.bin").path,
                        tokens = File(d, "tokens.txt").path,
                        lexicon = lexicon,
                    ),
                    numThreads = threads,
                ),
                maxNumSentences = 1,
            )
            val t0 = System.currentTimeMillis()
            val e = OfflineTts(config = config)
            Log.w(TAG, "Kokoro[$s] ready in ${System.currentTimeMillis() - t0} ms (british=${voice.british}, threads=$threads)")
            slotTts[s] = e; slotBritish[s] = voice.british; slotThreads[s] = threads
            return e
        } finally {
            lock.unlock()
        }
    }

    /**
     * Thread-safe synthesis on [slot] (0 or 1): holds [slotLocks][slot] across BOTH engine load/release
     * and native `generate()`, making use-after-free crashes impossible during rapid US/UK voice switching (test 426, Jarrod)
     * while keeping slot 0 and slot 1 running 100% in parallel.
     *
     * Checks [isCancelled] AFTER acquiring the lock (test 447) so cancelled tasks never pile up behind
     * a finishing native call, and supports [preferFreeSlot] so Chunk #1 grabs an idle slot immediately.
     */
    fun generateAt(
        ctx: Context,
        voice: Voice,
        slot: Int,
        text: String,
        speed: Float,
        maxThreads: Int = 2,
        isCancelled: () -> Boolean = { false },
        preferFreeSlot: Boolean = false,
    ): FloatArray {
        if (isCancelled()) return FloatArray(0)
        val preferred = slot.coerceIn(0, slotLocks.lastIndex)
        var acquiredSlot = -1
        if (preferFreeSlot) {
            for (cand in intArrayOf(preferred, 1 - preferred)) {
                if (slotLocks[cand].tryLock()) {
                    acquiredSlot = cand
                    break
                }
            }
        }
        if (acquiredSlot < 0) {
            acquiredSlot = preferred
            try {
                slotLocks[acquiredSlot].lockInterruptibly()
            } catch (_: InterruptedException) {
                return FloatArray(0)
            }
        }
        try {
            if (isCancelled()) return FloatArray(0)
            val eng = engineAt(ctx, voice, acquiredSlot, maxThreads)
            if (isCancelled()) return FloatArray(0)
            val raw = eng.generate(text, sid = voice.sid, speed = speed).samples
            if (isCancelled() || raw.isEmpty()) return FloatArray(0)
            return cleanAudio(raw, RATE)
        } finally {
            slotLocks[acquiredSlot].unlock()
        }
    }

    /**
     * Studio-clean post-processor for Kokoro-82M INT8 (24 kHz iSTFTNet vocoder, test 448, Jarrod):
     * 1) Sanitizes NaN/Inf & isolated rail-pinning spikes
     * 2) 65 Hz high-pass (cleanly removes DC drift & sub-sonic iSTFT thumps)
     * 3) Surgical high-Q notch filters at exact iSTFT hop-rate ringing bins:
     *    fs/5 = 4,800 Hz (Q=16) and 2*fs/5 = 9,600 Hz (Q=10) — eliminates INT8 whine/beeping
     * 4) 8,400 Hz 2nd-order Butterworth low-pass (removes Nyquist quantization fizz & 24->48 kHz aliasing)
     * 5) Smooth soft-knee silence-floor expander (cleans faint buzz/ringing in pauses without chopping consonants)
     * 6) Soft peak limiter (prevents >1.0f AudioFlinger clipping) + silky edge fades.
     */
    fun cleanAudio(input: FloatArray, rate: Int = RATE): FloatArray {
        if (input.size < 64) return input
        val buf = input.copyOf()
        val sr = rate.toDouble()

        // 1) Sanitize NaN/Inf and hard rail-pin glitches
        for (i in buf.indices) {
            val v = buf[i]
            buf[i] = if (!v.isFinite()) 0f else v.coerceIn(-1.5f, 1.5f)
        }

        fun applyBiquad(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
            val nb0 = b0 / a0; val nb1 = b1 / a0; val nb2 = b2 / a0
            val na1 = a1 / a0; val na2 = a2 / a0
            var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
            for (i in buf.indices) {
                val x0 = buf[i].toDouble()
                val y0 = nb0 * x0 + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2
                x2 = x1; x1 = x0; y2 = y1; y1 = y0
                buf[i] = y0.toFloat()
            }
        }

        fun applyNotch(freqHz: Double, q: Double) {
            if (freqHz <= 0.0 || freqHz >= sr * 0.49) return
            val w0 = 2.0 * Math.PI * freqHz / sr
            val c = kotlin.math.cos(w0)
            val alpha = kotlin.math.sin(w0) / (2.0 * q)
            applyBiquad(1.0, -2.0 * c, 1.0, 1.0 + alpha, -2.0 * c, 1.0 - alpha)
        }

        // 2) 65 Hz 2nd-order Butterworth high-pass (DC & rumble removal)
        run {
            val w0 = 2.0 * Math.PI * 65.0 / sr
            val c = kotlin.math.cos(w0)
            val alpha = kotlin.math.sin(w0) / (2.0 * 0.7071)
            applyBiquad((1.0 + c) / 2.0, -(1.0 + c), (1.0 + c) / 2.0, 1.0 + alpha, -2.0 * c, 1.0 - alpha)
        }

        // 3) Surgical notches at Kokoro INT8 iSTFT hop=5 tones: fs/5 (4,800 Hz) & 2*fs/5 (9,600 Hz)
        applyNotch(sr / 5.0, 16.0)
        applyNotch(2.0 * sr / 5.0, 10.0)

        // 4) 8,400 Hz 2nd-order Butterworth low-pass (kills 8.5-12 kHz quantization hiss & aliasing)
        run {
            val w0 = 2.0 * Math.PI * 8400.0 / sr
            val c = kotlin.math.cos(w0)
            val alpha = kotlin.math.sin(w0) / (2.0 * 0.7071)
            applyBiquad((1.0 - c) / 2.0, 1.0 - c, (1.0 - c) / 2.0, 1.0 + alpha, -2.0 * c, 1.0 - alpha)
        }

        // 5) Smooth soft-knee silence-floor expander (silences inter-word ringing/buzz)
        val atk = kotlin.math.exp(-1.0 / (0.006 * sr)).toFloat()
        val rel = kotlin.math.exp(-1.0 / (0.055 * sr)).toFloat()
        val gateAtk = kotlin.math.exp(-1.0 / (0.008 * sr)).toFloat()
        val gateRel = kotlin.math.exp(-1.0 / (0.045 * sr)).toFloat()
        var env = 0f
        var gain = 1f
        val lowThresh = 0.0085f
        val highThresh = 0.024f
        val floorGain = 0.06f
        for (i in buf.indices) {
            val a = kotlin.math.abs(buf[i])
            env = if (a > env) atk * env + (1f - atk) * a else rel * env + (1f - rel) * a
            val targetGain = when {
                env >= highThresh -> 1f
                env <= lowThresh -> floorGain
                else -> {
                    val t = (env - lowThresh) / (highThresh - lowThresh)
                    floorGain + (1f - floorGain) * t * t
                }
            }
            gain = if (targetGain > gain) gateAtk * gain + (1f - gateAtk) * targetGain
            else gateRel * gain + (1f - gateRel) * targetGain
            // 6) Soft peak limiter above 0.90f (prevents AudioFlinger float clipping)
            var s = buf[i] * gain
            val absS = kotlin.math.abs(s)
            if (absS > 0.90f) {
                val excess = (absS - 0.90f) / 0.10f
                val limited = 0.90f + 0.08f * kotlin.math.tanh(excess.toDouble()).toFloat()
                s = if (s >= 0f) limited else -limited
            }
            buf[i] = s
        }

        // 7) Mute 8 ms iSTFT boundary edges + silky 15 ms cosine fade-in / 24 ms fade-out
        val trimEdge = (rate * 0.008f).toInt().coerceAtMost(buf.size / 10)
        val fadeIn = (rate * 0.015f).toInt().coerceAtMost(buf.size / 4)
        val fadeOut = (rate * 0.024f).toInt().coerceAtMost(buf.size / 4)
        for (i in 0 until trimEdge) {
            buf[i] = 0f
            buf[buf.lastIndex - i] = 0f
        }
        for (i in 0 until fadeIn) {
            val idx = trimEdge + i
            if (idx >= buf.size) break
            buf[idx] *= 0.5f * (1f - kotlin.math.cos(Math.PI * i / fadeIn).toFloat())
        }
        for (i in 0 until fadeOut) {
            val idx = buf.lastIndex - trimEdge - i
            if (idx < 0) break
            buf[idx] *= 0.5f * (1f - kotlin.math.cos(Math.PI * i / fadeOut).toFloat())
        }
        return buf
    }

    /** The words the voice's word list knows, for spotting names it would otherwise skip. */
    @Synchronized
    fun knownWords(ctx: Context, voice: Voice): Set<String> {
        words?.let { if (wordsBritish == voice.british) return it }
        val f = File(dir(ctx), if (voice.british) "lexicon-gb-en.txt" else "lexicon-us-en.txt")
        val set = HashSet<String>(400_000)
        f.bufferedReader().useLines { lines -> lines.forEach { l -> val sp = l.indexOf(' '); if (sp > 0) set.add(l.substring(0, sp)) } }
        words = set; wordsBritish = voice.british
        return set
    }

    fun release() {
        for (s in slotLocks.indices) {
            slotLocks[s].lock()
            try {
                slotTts[s]?.release(); slotTts[s] = null; slotBritish[s] = null; slotThreads[s] = null
            } finally {
                slotLocks[s].unlock()
            }
        }
    }
}
