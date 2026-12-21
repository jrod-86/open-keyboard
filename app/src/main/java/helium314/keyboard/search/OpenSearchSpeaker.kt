// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color as AColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import helium314.keyboard.media.UiKit
import helium314.keyboard.tts.ChatSpeaker
import helium314.keyboard.tts.KokoroTts
import helium314.keyboard.tts.Pronounce
import helium314.keyboard.tts.SupertonicTts
import helium314.keyboard.tts.TextToSpeechActivity
import helium314.keyboard.tts.TtsVoice
import helium314.keyboard.tts.VoicePickerDialog
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How loudly the Open Search reader highlights text while it reads aloud. */
enum class HighlightMode(val id: String, val label: String) {
    PARA_AND_WORDS("para_words", "Para + Words"),
    PARAGRAPH("paragraph", "Paragraph"),
    SENTENCE("sentence", "Sentence"),
    NONE("none", "None"),
}

/**
 * Frame range + word timeline of one synthesized chunk, mapped against the single
 * shared [AudioTrack] so the sync thread can turn a hardware playback frame into an
 * exact (paragraph, word) position. [endFrame] includes the trailing silence gap so
 * spans are always contiguous.
 */
internal data class ChunkFrameSpan(
    val paraIndex: Int,
    val wordOffset: Int,
    val startFrame: Long,
    val endFrame: Long,
    val speechStart: Int,
    val speechEnd: Int,
    val wordEnds: FloatArray,
)

/**
 * Saved Read Aloud settings for the Open Search article reader. Shares the
 * `open_search_prefs` file with [OpenSearchAi] but uses its own `reader_*` keys.
 *
 * The object also owns the ONE process-wide shared playback engine (R17-2):
 * [generation] is the master session counter guarded by [engineLock]. Every
 * [SearchReadAloudPlayer] session captures a generation number; workers and the
 * 25 ms sync thread watch it and exit the moment `generation.get() != myGen`.
 * This is what fixes the native SIGSEGV: [SearchReadAloudPlayer.release] only ever
 * calls `stop()` and NEVER [SupertonicTts.release]/[KokoroTts.release], so the
 * native ONNX engine can never be freed underneath a live synthesis thread.
 */
object OpenSearchSpeaker {
    private const val PREF_FILE = "open_search_prefs"
    private const val KEY_VOICE_ID = "reader_voice_id"
    private const val KEY_SPEED = "reader_speed"
    private const val KEY_HIGHLIGHT_MODE = "reader_highlight_mode"
    private const val KEY_KEEP_CENTERED = "reader_keep_centered"

    /** Single blue accent for the whole Read Aloud settings sheet — the same
     *  UiKit.ACCENT used by VoicePickerDialog and the speed slider, so every
     *  control in the sheet shares one consistent accent. */
    internal val SETTINGS_ACCENT_COLOR: Int get() = UiKit.ACCENT

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    fun getVoiceId(ctx: Context): String? = prefs(ctx).getString(KEY_VOICE_ID, null)

    fun setVoiceId(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_VOICE_ID, id).apply()
    }

    fun getSpeed(ctx: Context): Float =
        VoicePickerDialog.clampSpeed(prefs(ctx).getFloat(KEY_SPEED, VoicePickerDialog.DEFAULT_SPEED))

    fun setSpeed(ctx: Context, speed: Float) {
        prefs(ctx).edit().putFloat(KEY_SPEED, VoicePickerDialog.clampSpeed(speed)).apply()
    }

    fun getHighlightMode(ctx: Context): HighlightMode {
        val id = prefs(ctx).getString(KEY_HIGHLIGHT_MODE, null) ?: return HighlightMode.PARA_AND_WORDS
        return HighlightMode.entries.firstOrNull { it.id == id } ?: HighlightMode.PARA_AND_WORDS
    }

    fun setHighlightMode(ctx: Context, mode: HighlightMode) {
        prefs(ctx).edit().putString(KEY_HIGHLIGHT_MODE, mode.id).apply()
    }

    fun isKeepCentered(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_KEEP_CENTERED, true)

    fun setKeepCentered(ctx: Context, keep: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_KEEP_CENTERED, keep).apply()
    }

    /**
     * The saved voice if it is still installed, otherwise the first installed
     * Supertonic 3 / Kokoro voice, otherwise null when no voice pack is downloaded yet.
     */
    fun resolveVoice(ctx: Context): TtsVoice? {
        val voices = ChatSpeaker.voices(ctx)
        if (voices.isEmpty()) return null
        val savedId = getVoiceId(ctx)
        return voices.firstOrNull { it.id == savedId } ?: voices.first()
    }

    /**
     * Split a paragraph into short speech chunks for the look-ahead TTS pipeline.
     * Pure function: splits the text on whitespace, then cuts the word list into
     * chunks of at most [maxWords] words. Once a chunk holds at least 8 words it
     * prefers to end at a sentence boundary (. ! ? or ellipsis); if none is
     * available it falls back to a clause boundary (; or ,); otherwise the chunk
     * ends at the hard cap. Returns (startWordOffsetInParagraph, chunkWords) pairs
     * so synthesized audio maps back to exact word positions.
     */
    internal fun splitIntoSpeechChunks(text: String, maxWords: Int = 18): List<Pair<Int, List<String>>> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val cap = maxWords.coerceAtLeast(1)
        val chunks = ArrayList<Pair<Int, List<String>>>()
        var start = 0
        while (start < words.size) {
            val hardLimit = minOf(start + cap, words.size)
            var sentenceEnd = -1
            var clauseEnd = -1
            for (i in start until hardLimit) {
                if (i - start + 1 < 8) continue
                val lastChar = words[i].last()
                if (lastChar == '.' || lastChar == '!' || lastChar == '?' || lastChar == '\u2026') {
                    sentenceEnd = i
                } else if (lastChar == ';' || lastChar == ',') {
                    clauseEnd = i
                }
            }
            val end = when {
                sentenceEnd >= 0 -> sentenceEnd
                clauseEnd >= 0 -> clauseEnd
                else -> hardLimit - 1
            }
            chunks.add(start to words.subList(start, end + 1))
            start = end + 1
        }
        return chunks
    }

    /** R20-2: clamp a requested read-aloud start paragraph index into [0, totalParagraphs - 1]. */
    internal fun clampStartParagraphIndex(requested: Int, totalParagraphs: Int): Int =
        if (totalParagraphs <= 0) 0 else requested.coerceIn(0, totalParagraphs - 1)

    // ---- Process-wide shared playback engine state (R17-2) ----

    /** Monotonic session counter. A session owns the engine only while it equals its captured generation. */
    internal val generation = AtomicLong(0L)
    private val engineLock = Any()
    private val livePlayers = CopyOnWriteArrayList<SearchReadAloudPlayer>()

    internal fun nextGeneration(): Long = generation.incrementAndGet()

    internal fun registerPlayer(player: SearchReadAloudPlayer) {
        synchronized(engineLock) { livePlayers.add(player) }
    }

    internal fun unregisterPlayer(player: SearchReadAloudPlayer) {
        synchronized(engineLock) { livePlayers.remove(player) }
    }

    /**
     * R19-2: Kokoro gets a 2-thread fixed pool so slot 0 and slot 1 synthesize in
     * parallel (slot = seqNum % 2) at ~2x speed and stays ahead of playback;
     * Supertonic 3 keeps a single worker (steps = 8, maxThreads = 4).
     */
    internal fun synthesisWorkerCount(isSupertonic: Boolean): Int = if (isSupertonic) 1 else 2

    /**
     * R20-1: pure pre-buffer start rule for read-aloud playback - start only when two
     * chunks are buffered, or one chunk when END_CHUNK has arrived (short article).
     * Kept as a pure function so it is unit-testable without an AudioTrack.
     */
    internal fun shouldStartPlayback(bufferedCount: Int, sawEnd: Boolean): Boolean =
        bufferedCount >= 2 || (sawEnd && bufferedCount >= 1)

    /**
     * R22-1: pure pause-toggle rule for the floating Read Aloud pill. Returns the next
     * paused state when the pill is clicked: an idle player can never pause (stays false),
     * a speaking player flips (pause when unpaused, resume when paused). Kept as a pure
     * function so it is unit-testable without an AudioTrack.
     */
    internal fun nextPauseStateOnToggle(isSpeaking: Boolean, isPaused: Boolean): Boolean =
        if (!isSpeaking) false else !isPaused

    /**
     * R19-2 line-center glide helper: positive `scrollOffset` scrolls the item UP in
     * `LazyListState.animateScrollToItem`, so offsetting by (lineCenterY - viewportCenterY)
     * lands the spoken line's center exactly at the viewport's vertical center.
     */
    internal fun computeReaderLineCenterOffset(viewportHeightPx: Int, lineTopPx: Float, lineBottomPx: Float): Int =
        ((lineTopPx + lineBottomPx) / 2f - viewportHeightPx / 2f).toInt()

    /**
     * Stop every live player, wait (bounded ~4 s total) for any active synthesis
     * thread to exit, then free the native engines once. Only for
     * `Activity.onDestroy(isFinishing)` — never from a Composable `onDispose`.
     */
    fun shutdownAll() {
        val snapshot = synchronized(engineLock) { livePlayers.toList() }
        nextGeneration() // cancel every session so workers/syncers exit via the generation check
        for (p in snapshot) p.stop()
        val deadline = System.currentTimeMillis() + 4_000
        for (p in snapshot) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) break
            for (t in p.workerThreads()) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0) break
                runCatching { t.join(rem) }
            }
        }
        runCatching { SupertonicTts.release() }
        runCatching { KokoroTts.release() }
    }

    /**
     * BookReaderActivity `wordTimeline` weighting: longer words weigh more, and a
     * word ending in sentence punctuation gets a 3.5-frame pause, comma-family a
     * 1.8-frame pause. Returns cumulative fractions in 0f..1f, one per word.
     */
    internal fun computeWordWeights(words: List<String>): FloatArray {
        if (words.isEmpty()) return FloatArray(0)
        val weights = FloatArray(words.size)
        var total = 0f
        for (i in words.indices) {
            val w = words[i]
            val letters = w.count { it.isLetterOrDigit() }.coerceAtLeast(1)
            val pause = when {
                w.endsWith(".") || w.endsWith("!") || w.endsWith("?") || w.endsWith('\u2026') -> 3.5f
                w.endsWith(",") || w.endsWith(";") || w.endsWith(":") || w.endsWith('\u201d') -> 1.8f
                else -> 0f
            }
            val wt = letters.toFloat().coerceAtLeast(2.0f) + pause
            weights[i] = wt
            total += wt
        }
        var acc = 0f
        for (i in words.indices) {
            acc += weights[i]
            weights[i] = acc / total.coerceAtLeast(1f)
        }
        return weights
    }

    /**
     * Map a hardware playback frame to an exact (paragraph, word) position.
     * Returns (-1, -1) at frame 0 / before playback starts, otherwise finds the
     * chunk whose [startFrame, endFrame) contains the frame and walks its word
     * timeline. A frame past every span resolves to the last span's paragraph.
     */
    internal fun resolveFrameToPosition(frame: Long, spans: List<ChunkFrameSpan>): Pair<Int, Int> {
        if (frame <= 0 || spans.isEmpty()) return -1 to -1
        var chosen: ChunkFrameSpan? = null
        for (s in spans) {
            if (s.startFrame <= frame) chosen = s else break
        }
        val span = chosen ?: return -1 to -1
        if (frame >= span.endFrame) {
            // Past this chunk (or all chunks): stay on its paragraph at the last word.
            return span.paraIndex to (span.wordOffset + span.wordEnds.size - 1).coerceAtLeast(span.wordOffset)
        }
        if (span.wordEnds.isEmpty()) return span.paraIndex to span.wordOffset
        val inChunk = frame - span.startFrame
        val speechLen = (span.speechEnd - span.speechStart).coerceAtLeast(1).toFloat()
        val frac = ((inChunk - span.speechStart).toFloat() / speechLen).coerceIn(0f, 1f)
        var wi = 0
        while (wi < span.wordEnds.lastIndex && frac > span.wordEnds[wi]) wi++
        return span.paraIndex to (span.wordOffset + wi)
    }

    /**
     * Bottom sheet with the voice picker button, reading speed slider, highlight
     * mode selector and the keep-centered switch for the Open Search reader.
     */
    fun showSettingsSheet(activity: Activity, onChanged: () -> Unit = {}) {
        val night = UiKit.night(activity)
        val textColor = if (night) AColor.WHITE else AColor.BLACK
        val dimColor = if (night) 0xFF9EA3AA.toInt() else 0xFF6B7078.toInt()
        val selectedBg = SETTINGS_ACCENT_COLOR
        val selectedText = AColor.WHITE

        val dialog = Dialog(activity)
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            val r = dp(activity, 20f).toFloat()
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r)
            setColor(UiKit.cardColor(activity))
        })

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20f), dp(activity, 18f), dp(activity, 20f), dp(activity, 24f))
        }

        val title = TextView(activity).apply {
            text = "Read Aloud Settings"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            column.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        // Voice picker row: current voice label + "Change voice" button.
        val voiceRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(activity, 14f)
            layoutParams = lp
        }
        val voiceLabel = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(dimColor)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        fun relabelVoice() {
            val v = resolveVoice(activity)
            voiceLabel.text = if (v == null) "Voice: none downloaded yet" else "Voice: ${v.name}"
        }
        relabelVoice()
        voiceRow.addView(voiceLabel)
        val voiceButton = Button(activity).apply {
            text = "Change voice"
            isAllCaps = false
            setTextColor(AColor.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 12f).toFloat()
                setColor(UiKit.ACCENT)
            }
            stateListAnimator = null
            setPadding(dp(activity, 12f), 0, dp(activity, 12f), 0)
            setOnClickListener {
                VoicePickerDialog.show(activity, "Open Search Voice", getVoiceId(activity)) { v ->
                    setVoiceId(activity, v.id)
                    relabelVoice()
                    onChanged()
                }
            }
        }
        voiceRow.addView(voiceButton)
        column.addView(voiceRow)

        // Reading speed slider (reuses Open Read's 50%..200% slider).
        val speedSpacer = android.view.View(activity)
        speedSpacer.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(activity, 16f))
        column.addView(speedSpacer)
        column.addView(VoicePickerDialog.buildSpeedSliderView(activity, getSpeed(activity)) { spd ->
            setSpeed(activity, spd)
            onChanged()
        })

        // Highlight mode selector.
        val highlightLabel = TextView(activity).apply {
            text = "Highlight while reading"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(activity, 18f)
            lp.bottomMargin = dp(activity, 6f)
            layoutParams = lp
        }
        column.addView(highlightLabel)

        val unselectedBg = UiKit.cardColor(activity)
        val borderColor = UiKit.lineColor(activity)
        fun styleRadioButton(radio: RadioButton, selected: Boolean) {
            if (selected) {
                radio.setTextColor(selectedText)
                radio.setTypeface(Typeface.DEFAULT_BOLD)
                radio.background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 10f).toFloat()
                    setColor(selectedBg)
                }
            } else {
                radio.setTextColor(textColor)
                radio.setTypeface(Typeface.DEFAULT)
                radio.background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 10f).toFloat()
                    setColor(unselectedBg)
                    setStroke(dp(activity, 1f), borderColor)
                }
            }
        }
        val radioGroup = RadioGroup(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        HighlightMode.entries.forEach { mode ->
            radioGroup.addView(RadioButton(activity).apply {
                text = mode.label
                id = mode.id.hashCode()
                isChecked = mode == getHighlightMode(activity)
                layoutParams = RadioGroup.LayoutParams(
                    RadioGroup.LayoutParams.MATCH_PARENT, RadioGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(activity, 6f)
                }
                setPadding(dp(activity, 14f), dp(activity, 10f), dp(activity, 14f), dp(activity, 10f))
                styleRadioButton(this, isChecked)
            })
        }
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = HighlightMode.entries.firstOrNull { it.id.hashCode() == checkedId }
                ?: return@setOnCheckedChangeListener
            setHighlightMode(activity, mode)
            for (i in 0 until radioGroup.childCount) {
                styleRadioButton(radioGroup.getChildAt(i) as RadioButton, radioGroup.getChildAt(i).id == checkedId)
            }
            onChanged()
        }
        column.addView(radioGroup)

        // Keep spoken text centered switch — explicit tint lists so ON/OFF is unmistakable.
        val keepRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(activity, 14f)
            layoutParams = lp
        }
        val keepLabel = TextView(activity).apply {
            text = "Keep spoken text centered"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(textColor)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val keepSwitch = Switch(activity).apply {
            isChecked = isKeepCentered(activity)
            thumbTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(selectedBg, 0xFF6B7078.toInt()))
            trackTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf((SETTINGS_ACCENT_COLOR and 0x00FFFFFF) or 0x66000000, 0xFF3A3F4B.toInt()))
            setOnCheckedChangeListener { _, on ->
                setKeepCentered(activity, on)
                onChanged()
            }
        }
        keepRow.addView(keepLabel)
        keepRow.addView(keepSwitch)
        column.addView(keepRow)

        val scroll = ScrollView(activity).apply { addView(column) }
        dialog.setContentView(scroll)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.window?.setGravity(Gravity.BOTTOM)
        dialog.show()
    }

    private fun dp(activity: Activity, value: Float): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value, activity.resources.displayMetrics).toInt()
}

/**
 * Live read-aloud playback for Open Search articles (R17-2).
 *
 * Instead of a wall-clock ~2.6 words/sec timer, each session synthesizes every
 * chunk with the exact native engines used by Open Read (SupertonicTts.generate /
 * KokoroTts.generateAt), streams the float PCM into ONE shared AudioTrack, and a
 * lightweight 25 ms sync thread polls `AudioTrack.playbackHeadPosition` to map the
 * hardware frame onto the exact (paragraph, word) being spoken.
 *
 * The native engines are process-wide shared: this player NEVER frees them.
 * [release] only stops playback; [OpenSearchSpeaker.shutdownAll] is the single
 * place that joins synthesis threads and releases the native engines once.
 */
class SearchReadAloudPlayer(ctx: Context) {
    private val appCtx = ctx.applicationContext

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()
    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()
    private val pauseLock = Object()
    @Volatile private var paused = false
    private val _activeParagraphIndex = MutableStateFlow(-1)
    val activeParagraphIndex: StateFlow<Int> = _activeParagraphIndex.asStateFlow()
    private val _activeWordIndex = MutableStateFlow(-1)
    val activeWordIndex: StateFlow<Int> = _activeWordIndex.asStateFlow()
    private val _activeSentenceIndex = MutableStateFlow(-1)
    val activeSentenceIndex: StateFlow<Int> = _activeSentenceIndex.asStateFlow()

    private val spans = CopyOnWriteArrayList<ChunkFrameSpan>()
    @Volatile private var sessionGen: Long? = null
    @Volatile private var producer: Thread? = null
    @Volatile private var consumer: Thread? = null
    @Volatile private var syncThread: Thread? = null
    @Volatile private var syncTrack: AudioTrack? = null
    @Volatile private var synthPool: ExecutorService? = null

    init {
        OpenSearchSpeaker.registerPlayer(this)
    }

    internal fun workerThreads(): List<Thread> = listOfNotNull(producer, consumer, syncThread)

    /** R22-1: freeze playback. No-op when idle or already paused. */
    fun pause() {
        if (!_isSpeaking.value || paused) return
        paused = true
        _isPaused.value = true
        runCatching { syncTrack?.pause() }
    }

    /** R22-1: resume a paused session. No-op when idle or not paused. */
    fun resume() {
        if (!_isSpeaking.value || !paused) return
        paused = false
        _isPaused.value = false
        runCatching { syncTrack?.play() }
        synchronized(pauseLock) { pauseLock.notifyAll() }
    }

    /** R22-1: toggle pause/resume via the pure [OpenSearchSpeaker.nextPauseStateOnToggle] rule. */
    fun togglePause() {
        if (OpenSearchSpeaker.nextPauseStateOnToggle(_isSpeaking.value, _isPaused.value)) pause() else resume()
    }

    /** R22-1: block the calling worker while this generation is paused; never hangs past stop(). */
    private fun waitWhilePaused(gen: AtomicLong, myGen: Long) {
        synchronized(pauseLock) {
            while (paused && gen.get() == myGen) {
                try {
                    pauseLock.wait(100)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    fun start(paragraphs: List<String>, startIndex: Int = 0, onMissingVoice: () -> Unit) {
        val voice = OpenSearchSpeaker.resolveVoice(appCtx)
        if (voice == null) {
            onMissingVoice()
            return
        }
        stop()
        val clean = paragraphs.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        val safeStart = OpenSearchSpeaker.clampStartParagraphIndex(startIndex, clean.size)
        val speed = OpenSearchSpeaker.getSpeed(appCtx)
        val myGen = OpenSearchSpeaker.nextGeneration()
        sessionGen = myGen
        _isSpeaking.value = true
        spans.clear()
        // R22-1: a fresh session always starts unpaused.
        paused = false
        _isPaused.value = false
        val isSupertonic = voice.engine == TextToSpeechActivity.SUPERTONIC && voice.supertonic != null
        val rate = if (isSupertonic) SupertonicTts.RATE else KokoroTts.RATE
        val pending = LinkedBlockingQueue<Future<ReadyChunk?>>(QUEUE_CAPACITY)
        // R19-2: Kokoro gets a 2-thread fixed pool (slot = seqNum % 2) so chunks k and
        // k+1 synthesize simultaneously on the two slot locks (~2x throughput);
        // Supertonic 3 keeps a single worker (steps = 8, maxThreads = 4).
        val workerCount = OpenSearchSpeaker.synthesisWorkerCount(isSupertonic)
        val pool = Executors.newFixedThreadPool(workerCount) { r ->
            Thread({
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                r.run()
            }, if (isSupertonic) "open-search-tts-supertonic" else "open-search-tts-kokoro-pool").apply { isDaemon = true }
        }
        synthPool = pool
        val t = Thread({ runProducer(voice, speed, clean, myGen, pending, pool, startIndex = safeStart) }, "open-search-tts-synth")
        t.isDaemon = true
        producer = t
        val u = Thread({ runConsumer(rate, myGen, pending) }, "open-search-tts-play")
        u.isDaemon = true
        consumer = u
        u.start()
        t.start()
    }

    fun stop() {
        val mySession = sessionGen
        // Ownership-bump rule: only bump when this player still owns the current
        // session, so a preempted stale player can never kill a newer session.
        if (mySession != null && OpenSearchSpeaker.generation.get() == mySession) {
            OpenSearchSpeaker.generation.incrementAndGet()
        }
        sessionGen = null
        // R22-1: clear pause state BEFORE waking workers so no thread waits on a dead session.
        paused = false
        _isPaused.value = false
        synchronized(pauseLock) { pauseLock.notifyAll() }
        runCatching { producer?.interrupt() }
        runCatching { consumer?.interrupt() }
        runCatching { syncThread?.interrupt() }
        runCatching { synthPool?.shutdownNow() } // R19-2: kill queued/running synth tasks; engines freed only in shutdownAll()
        val t = syncTrack
        syncTrack = null
        runCatching { t?.stop(); t?.release() }
        _isSpeaking.value = false
        _activeParagraphIndex.value = -1
        _activeWordIndex.value = -1
        _activeSentenceIndex.value = -1
    }

    /** Stop playback and forget this player. NEVER frees the native engines. */
    fun release() {
        stop()
        OpenSearchSpeaker.unregisterPlayer(this)
    }

    private fun runProducer(
        voice: TtsVoice, speed: Float, clean: List<String>, myGen: Long,
        pending: LinkedBlockingQueue<Future<ReadyChunk?>>, pool: ExecutorService,
        startIndex: Int = 0,
    ) {
        val gen = OpenSearchSpeaker.generation
        val isSupertonic = voice.engine == TextToSpeechActivity.SUPERTONIC && voice.supertonic != null
        val knownWords = if (!isSupertonic && voice.kokoro != null) {
            runCatching { KokoroTts.knownWords(appCtx, voice.kokoro) }.getOrDefault(emptySet())
        } else {
            emptySet()
        }
        // R19-2: seqNum alternates the Kokoro slot lock (slot = seqNum % 2) so the 2-thread
        // pool synthesizes chunks in parallel; chunk 0 uses preferFreeSlot to grab an idle slot.
        val seqNum = AtomicInteger(0)
        try {
            for (pIdx in startIndex until clean.size) {
                if (gen.get() != myGen) break
                val chunks = OpenSearchSpeaker.splitIntoSpeechChunks(clean[pIdx], MAX_CHUNK_WORDS)
                for (chunk in chunks) {
                    if (gen.get() != myGen) break
                    val cWords = chunk.second
                    val wordOffset = chunk.first
                    val speakText = sanitizeForTts(cWords.joinToString(" "))
                    if (speakText.isEmpty()) continue
                    val wordEnds = OpenSearchSpeaker.computeWordWeights(cWords)
                    val future = pool.submit(Callable<ReadyChunk?> {
                        try {
                            if (gen.get() != myGen) {
                                null
                            } else {
                                val samples = if (isSupertonic) {
                                    SupertonicTts.generate(
                                        ctx = appCtx, voice = voice.supertonic!!, text = speakText,
                                        speed = speed, steps = 8, maxThreads = 4,
                                        isCancelled = { gen.get() != myGen },
                                    )
                                } else {
                                    val seq = seqNum.getAndIncrement()
                                    val prepared = Pronounce.prepare(speakText, knownWords)
                                    KokoroTts.generateAt(
                                        ctx = appCtx, voice = voice.kokoro!!, slot = seq % 2, text = prepared,
                                        speed = speed, maxThreads = 2,
                                        isCancelled = { gen.get() != myGen },
                                        preferFreeSlot = seq == 0,
                                    )
                                }
                                if (samples.isEmpty()) null else ReadyChunk(pIdx, wordOffset, samples, wordEnds)
                            }
                        } catch (_: Throwable) {
                            null // engine errors never crash the app; the consumer skips null chunks
                        }
                    })
                    pending.put(future)
                }
            }
        } catch (_: Throwable) {
            // Engine errors must never crash the app; the sentinel below still closes the pipe.
        } finally {
            runCatching {
                val endFuture = CompletableFuture.completedFuture(END_CHUNK)
                if (sessionGen == myGen) pending.put(endFuture) else pending.offer(endFuture)
            }
        }
    }

    private fun runConsumer(rate: Int, myGen: Long, pending: LinkedBlockingQueue<Future<ReadyChunk?>>) {
        val gen = OpenSearchSpeaker.generation
        var track: AudioTrack? = null
        var totalFrames = 0L
        // R20-1: pre-buffer chunks in RAM, NOT in the AudioTrack. On Android, writing to a
        // MODE_STREAM track in PLAYSTATE_STOPPED fills the 1.5 s ring buffer and then
        // returns 0, so the old code (writeAll before play()) silently dropped the second
        // half of chunk 1 and all of chunk 2 - skipping halfway through paragraph 1. Now
        // collect up to 2 chunks (or 1 when END_CHUNK arrives), create the track, call
        // play() FIRST, then writeAll-drain the pre-buffer in order.
        val preBuffer = ArrayList<ReadyChunk>(2)
        var played = false
        var sawEnd = false
        fun startPlayback() {
            val at = buildTrack(rate)
            track = at
            syncTrack = at
            at.play()
            played = true
            startSyncThread(rate, myGen)
        }
        fun drainPreBuffer() {
            val at = track ?: return
            for (chunk in preBuffer) {
                if (gen.get() != myGen) break
                waitWhilePaused(gen, myGen)
                if (gen.get() != myGen) break
                val (speechStart, speechEnd) = speechBounds(chunk.samples)
                val startFrame = totalFrames
                spans.add(ChunkFrameSpan(
                    paraIndex = chunk.paraIndex,
                    wordOffset = chunk.wordOffset,
                    startFrame = startFrame,
                    endFrame = startFrame + chunk.samples.size,
                    speechStart = speechStart,
                    speechEnd = speechEnd,
                    wordEnds = chunk.wordEnds,
                ))
                totalFrames += writeAll(at, chunk.samples, gen, myGen, { waitWhilePaused(gen, myGen) }, { paused })
            }
            preBuffer.clear()
        }
        try {
            while (gen.get() == myGen) {
                val future = pending.poll(50, TimeUnit.MILLISECONDS) ?: continue
                val item = future.get()
                if (item === END_CHUNK) {
                    sawEnd = true
                    break
                }
                if (item == null) continue // failed or empty chunk - skip without buffering
                if (!played) {
                    preBuffer.add(item)
                    if (OpenSearchSpeaker.shouldStartPlayback(preBuffer.size, sawEnd)) {
                        waitWhilePaused(gen, myGen)
                        startPlayback()
                        drainPreBuffer()
                    }
                    continue
                }
                // Playback already started: stream every later chunk directly.
                waitWhilePaused(gen, myGen)
                val (speechStart, speechEnd) = speechBounds(item.samples)
                val startFrame = totalFrames
                spans.add(ChunkFrameSpan(
                    paraIndex = item.paraIndex,
                    wordOffset = item.wordOffset,
                    startFrame = startFrame,
                    endFrame = startFrame + item.samples.size,
                    speechStart = speechStart,
                    speechEnd = speechEnd,
                    wordEnds = item.wordEnds,
                ))
                totalFrames += writeAll(track!!, item.samples, gen, myGen, { waitWhilePaused(gen, myGen) }, { paused })
            }
            if (sawEnd && !played && preBuffer.isNotEmpty()) {
                startPlayback()
                drainPreBuffer()
            }
        } catch (_: Throwable) {
            // Engine errors must never crash the app; the finally below resets UI state.
        } finally {
            val cur = track
            runCatching { cur?.stop(); cur?.release() }
            if (sessionGen == myGen) {
                // Only reset flows when this session still owns them (not preempted).
                syncTrack = null
                sessionGen = null
                _isSpeaking.value = false
                paused = false
                _isPaused.value = false
                synchronized(pauseLock) { pauseLock.notifyAll() }
                _activeParagraphIndex.value = -1
                _activeWordIndex.value = -1
                _activeSentenceIndex.value = -1
            }
        }
    }

    private fun startSyncThread(rate: Int, myGen: Long) {
        val gen = OpenSearchSpeaker.generation
        val dacLag = (rate * 0.065f).toLong()
        val t = Thread({
            try {
                while (gen.get() == myGen) {
                    val at = syncTrack
                    if (at == null) break
                    if (paused) {
                        // R22-1: freeze the highlight - do NOT touch active indices while paused.
                        Thread.sleep(25)
                        continue
                    }
                    val heard = (at.playbackHeadPosition.toLong() and 0xFFFFFFFFL) - dacLag
                    if (heard > 0) {
                        val snapshot = spans.toList()
                        val (p, w) = OpenSearchSpeaker.resolveFrameToPosition(heard, snapshot)
                        _activeParagraphIndex.value = p
                        _activeWordIndex.value = w
                        _activeSentenceIndex.value = sentenceIndexOf(snapshot, p, w)
                    }
                    Thread.sleep(25)
                }
            } catch (_: Throwable) {
            }
        }, "open-search-reader-sync")
        t.isDaemon = true
        syncThread = t
        t.start()
    }

    private fun buildTrack(rate: Int): AudioTrack {
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(audioAttrs)
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            // 1.5 s of float PCM (4 bytes/sample): pre-buffer cushion against underruns (R19-2)
            .setBufferSizeInBytes(maxOf(minBuf, rate * 6))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private companion object {
        private class ReadyChunk(val paraIndex: Int, val wordOffset: Int, val samples: FloatArray, val wordEnds: FloatArray)

        private val END_CHUNK = ReadyChunk(-1, 0, FloatArray(0), FloatArray(0))

        const val QUEUE_CAPACITY = 8 // R19-2: ordered Future queue feeding the synth pool
        const val MAX_CHUNK_WORDS = 18

        fun sentenceIndexOf(spans: List<ChunkFrameSpan>, para: Int, word: Int): Int {
            // Sentence index = number of chunks on this paragraph before the active one.
            var idx = -1
            for (s in spans) {
                if (s.paraIndex != para) continue
                if (s.wordOffset <= word) idx++ else break
            }
            return idx.coerceAtLeast(0)
        }

        /** BookReaderActivity `sanitizeForTts` (private there, copied verbatim). */
        fun sanitizeForTts(raw: String): String = raw
            .replace('\u2019', '\'')
            .replace('\u2018', '\'')
            .replace(Regex("([A-Za-z0-9])/([A-Za-z0-9])"), "$1 $2")
            .replace(Regex("[\"\u201c\u201d\u00ab\u00bb()\\[\\]{}*_`]"), "")
            .replace("\u2014", ", ")
            .replace("\u2013", ", ")
            .replace(Regex("\\s+-\\s+"), ", ")
            .replace(Regex("\\s+"), " ")
            .trim()

        /** BookReaderActivity `speechBounds` (private there, copied verbatim). */
        fun speechBounds(samples: FloatArray): Pair<Int, Int> {
            if (samples.isEmpty()) return 0 to 0
            val threshold = 0.012f
            var start = 0
            while (start < samples.size && abs(samples[start]) < threshold) start += 8
            var end = samples.lastIndex
            while (end > start && abs(samples[end]) < threshold) end -= 8
            return if (end > start + 64) start to end else 0 to samples.size
        }

        /** BookReaderActivity `writeAll` (private there, copied verbatim; Long generation). */
        fun writeAll(
            at: AudioTrack, samples: FloatArray, gen: AtomicLong, myGen: Long,
            waitIfPaused: () -> Unit = {}, isPausedNow: () -> Boolean = { false },
        ): Long {
            val block = 4096
            var pos = 0
            while (pos < samples.size && gen.get() == myGen) {
                waitIfPaused()
                val n = minOf(block, samples.size - pos)
                val w = at.write(samples, pos, n, AudioTrack.WRITE_BLOCKING)
                if (w == 0 && isPausedNow()) {
                    waitIfPaused()
                    continue
                }
                if (w <= 0) break
                pos += w
            }
            return pos.toLong()
        }

        /** BookReaderActivity `writeSilence` (private there, copied verbatim; Long generation). */
        fun writeSilence(at: AudioTrack, count: Int, gen: AtomicLong, myGen: Long): Long {
            if (count <= 0) return 0
            val zeros = FloatArray(minOf(count, 4096))
            var rem = count
            var done = 0
            while (rem > 0 && gen.get() == myGen) {
                val n = minOf(zeros.size, rem)
                val w = at.write(zeros, 0, n, AudioTrack.WRITE_BLOCKING)
                if (w <= 0) break
                done += w
                rem -= w
            }
            return done.toLong()
        }
    }
}

/**
 * Builds a paragraph's Compose text with live read-aloud highlighting applied per [mode]:
 * a subtle [highlightBg] across the whole paragraph (PARAGRAPH), the sentence containing
 * the active word (SENTENCE), or paragraph background plus a stronger [wordBg] and
 * SemiBold on the currently spoken word (PARA_AND_WORDS).
 */
internal fun buildHighlightedParagraph(
    text: String,
    isActiveParagraph: Boolean,
    activeWordIndex: Int,
    mode: HighlightMode,
    highlightBg: Color,
    wordBg: Color,
): AnnotatedString {
    if (!isActiveParagraph || mode == HighlightMode.NONE || text.isEmpty()) return AnnotatedString(text)
    val words = Regex("\\S+").findAll(text).toList()
    val activeIndex = if (words.isEmpty()) -1 else activeWordIndex.coerceIn(0, words.size - 1)
    return when (mode) {
        HighlightMode.PARAGRAPH -> buildAnnotatedString {
            pushStyle(SpanStyle(background = highlightBg))
            append(text)
            pop()
        }

        HighlightMode.SENTENCE -> {
            if (activeIndex < 0) return AnnotatedString(text)
            var wordCursor = 0
            var sentenceRange: IntRange? = null
            for (m in SENTENCE_LOOKUP_REGEX.findAll(text)) {
                val count = Regex("\\S+").findAll(m.value).toList().size
                if (count == 0) continue
                if (activeIndex in wordCursor until wordCursor + count) {
                    sentenceRange = m.range
                    break
                }
                wordCursor += count
            }
            val range = sentenceRange ?: return AnnotatedString(text)
            buildAnnotatedString {
                append(text.substring(0, range.first))
                pushStyle(SpanStyle(background = highlightBg))
                append(text.substring(range.first, range.last + 1))
                pop()
                append(text.substring(range.last + 1))
            }
        }

        HighlightMode.PARA_AND_WORDS -> {
            if (activeIndex < 0) {
                return buildAnnotatedString {
                    pushStyle(SpanStyle(background = highlightBg))
                    append(text)
                    pop()
                }
            }
            val word = words[activeIndex]
            val start = word.range.first
            val end = word.range.last + 1
            buildAnnotatedString {
                pushStyle(SpanStyle(background = highlightBg))
                append(text.substring(0, start))
                pushStyle(SpanStyle(background = wordBg, fontWeight = FontWeight.SemiBold))
                append(text.substring(start, end))
                pop()
                append(text.substring(end))
                pop()
            }
        }
    }
}

private val SENTENCE_LOOKUP_REGEX = Regex("[^.!?\\n]+[.!?]*")
