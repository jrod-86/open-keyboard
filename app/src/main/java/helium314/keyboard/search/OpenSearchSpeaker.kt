// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.search

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color as AColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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
import helium314.keyboard.tts.TtsVoice
import helium314.keyboard.tts.VoicePickerDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** How loudly the Open Search reader highlights text while it reads aloud. */
enum class HighlightMode(val id: String, val label: String) {
    PARA_AND_WORDS("para_words", "Para + Words"),
    PARAGRAPH("paragraph", "Paragraph"),
    SENTENCE("sentence", "Sentence"),
    NONE("none", "None"),
}

/**
 * Saved Read Aloud settings for the Open Search article reader. Shares the
 * `open_search_prefs` file with [OpenSearchAi] but uses its own `reader_*` keys.
 */
object OpenSearchSpeaker {
    private const val PREF_FILE = "open_search_prefs"
    private const val KEY_VOICE_ID = "reader_voice_id"
    private const val KEY_SPEED = "reader_speed"
    private const val KEY_HIGHLIGHT_MODE = "reader_highlight_mode"
    private const val KEY_KEEP_CENTERED = "reader_keep_centered"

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
     * Bottom sheet with the voice picker button, reading speed slider, highlight
     * mode selector and the keep-centered switch for the Open Search reader.
     */
    fun showSettingsSheet(activity: Activity, onChanged: () -> Unit = {}) {
        val night = UiKit.night(activity)
        val textColor = if (night) AColor.WHITE else AColor.BLACK
        val dimColor = if (night) 0xFF9EA3AA.toInt() else 0xFF6B7078.toInt()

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
        val radioGroup = RadioGroup(activity)
        HighlightMode.entries.forEach { mode ->
            radioGroup.addView(RadioButton(activity).apply {
                text = mode.label
                id = mode.id.hashCode()
                setTextColor(textColor)
                isChecked = mode == getHighlightMode(activity)
            })
        }
        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = HighlightMode.entries.firstOrNull { it.id.hashCode() == checkedId }
                ?: return@setOnCheckedChangeListener
            setHighlightMode(activity, mode)
            onChanged()
        }
        column.addView(radioGroup)

        // Keep spoken text centered switch.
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
 * Live read-aloud playback for Open Search articles. Holds a [ChatSpeaker] session plus
 * a lightweight coroutine progress ticker that estimates the active paragraph, sentence
 * and word (~2.6 words/sec, scaled by the reading speed) while the speaker is talking,
 * so the reader UI can highlight and keep the active paragraph centered.
 */
class SearchReadAloudPlayer(ctx: Context) {
    private val appCtx = ctx.applicationContext
    private val speaker = ChatSpeaker(appCtx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()
    private val _activeParagraphIndex = MutableStateFlow(-1)
    val activeParagraphIndex: StateFlow<Int> = _activeParagraphIndex.asStateFlow()
    private val _activeWordIndex = MutableStateFlow(-1)
    val activeWordIndex: StateFlow<Int> = _activeWordIndex.asStateFlow()
    private val _activeSentenceIndex = MutableStateFlow(-1)
    val activeSentenceIndex: StateFlow<Int> = _activeSentenceIndex.asStateFlow()

    private var tickerJob: Job? = null

    private class ParagraphPlan(val wordCount: Int, val sentenceWordRanges: List<IntRange>)

    fun start(paragraphs: List<String>, onMissingVoice: () -> Unit) {
        val voice = OpenSearchSpeaker.resolveVoice(appCtx)
        if (voice == null) {
            onMissingVoice()
            return
        }
        stop()
        val speed = OpenSearchSpeaker.getSpeed(appCtx)
        val clean = paragraphs.map { it.trim() }.filter { it.isNotEmpty() }
        if (clean.isEmpty()) return
        val plans = clean.map { ParagraphPlan(countWords(it), sentenceWordRanges(it)) }

        speaker.begin(voice, speed)
        for (p in clean) speaker.add(p)
        speaker.finish {}

        _isSpeaking.value = true
        val wordsPerSecond = 2.6f * speed
        tickerJob = scope.launch {
            val startNanos = System.nanoTime()
            while (true) {
                delay(120)
                if (!speaker.speaking) break
                val elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0
                var remaining = elapsedSec * wordsPerSecond
                var paraIndex = 0
                var plan = plans[0]
                for (i in plans.indices) {
                    plan = plans[i]
                    if (remaining < plan.wordCount || i == plans.lastIndex) {
                        paraIndex = i
                        break
                    }
                    remaining -= plan.wordCount
                }
                val wordIndex = remaining.coerceIn(0.0, (plan.wordCount - 1).toDouble()).toInt()
                val sentenceIndex = plan.sentenceWordRanges.indexOfFirst { wordIndex in it }.coerceAtLeast(0)
                _activeParagraphIndex.value = paraIndex
                _activeWordIndex.value = wordIndex
                _activeSentenceIndex.value = sentenceIndex
            }
            _isSpeaking.value = false
            _activeParagraphIndex.value = -1
            _activeWordIndex.value = -1
            _activeSentenceIndex.value = -1
        }
    }

    fun stop() {
        tickerJob?.cancel()
        tickerJob = null
        speaker.stop()
        _isSpeaking.value = false
        _activeParagraphIndex.value = -1
        _activeWordIndex.value = -1
        _activeSentenceIndex.value = -1
    }

    fun release() {
        stop()
        speaker.close()
    }

    private companion object {
        val WORD_REGEX = Regex("\\S+")
        val SENTENCE_REGEX = Regex("[^.!?\\n]+[.!?]*")

        fun countWords(text: String): Int = WORD_REGEX.findAll(text).toList().size

        /** Per sentence: the inclusive-ish range of word indices (within the paragraph) it covers. */
        fun sentenceWordRanges(text: String): List<IntRange> {
            val ranges = mutableListOf<IntRange>()
            var wordCursor = 0
            for (m in SENTENCE_REGEX.findAll(text)) {
                val count = WORD_REGEX.findAll(m.value).toList().size
                if (count > 0) {
                    ranges.add(wordCursor until wordCursor + count)
                    wordCursor += count
                }
            }
            return ranges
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
