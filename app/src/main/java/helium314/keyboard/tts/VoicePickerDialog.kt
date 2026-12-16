// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.Intent
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import helium314.keyboard.media.UiKit

/**
 * Open Read's voice picker and reading speed slider, rebuilt with standard Android Views
 * only (no Compose), so they work inside plain [Activity] subclasses like Open Chat and
 * the Text to Speech tile. The picker is a bottom-docked sheet with engine pill tabs
 * (Kokoro / Supertonic 3) and a 2-column side-by-side Male / Female grid sorted
 * highest-rated first. The speed slider covers 50% to 200% in 5% steps.
 */
object VoicePickerDialog {
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.0f
    const val DEFAULT_SPEED = 1.0f
    /** SeekBar covers 50%..200% in 5% steps: progress 0..30, percent = 50 + progress * 5. */
    private const val SPEED_STEPS = 30

    /** Snaps a speed to the nearest 5% step and clamps it to 50%..200%. */
    fun clampSpeed(speed: Float): Float =
        (Math.round(speed * 100f / 5f) * 5f / 100f).coerceIn(MIN_SPEED, MAX_SPEED)

    fun formatSpeedPercent(speed: Float): String = "${(clampSpeed(speed) * 100f).toInt()}%"

    /**
     * Open Read's Reading Speed Slider as a reusable View: a live percentage readout,
     * a SeekBar (50%..200% in 5% steps), a "50% / 100% / 200%" scale row and
     * "-5% / 100% / +5%" quick buttons. Every change calls [onSpeedChanged] with a
     * clamped speed.
     */
    fun buildSpeedSliderView(activity: Activity, initialSpeed: Float, onSpeedChanged: (Float) -> Unit): View {
        val accent = UiKit.ACCENT
        val textColor = if (UiKit.night(activity)) Color.WHITE else Color.BLACK
        val dimColor = if (UiKit.night(activity)) 0xFF9EA3AA.toInt() else 0xFF6B7078.toInt()
        val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 8f)
            layoutParams = lp
        }
        val label = TextView(activity).apply {
            text = "Reading speed"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(textColor)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
        }
        val readout = TextView(activity).apply {
            tag = "speed_readout"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent); gravity = Gravity.END
        }
        header.addView(label); header.addView(readout)
        column.addView(header)

        val seek = SeekBar(activity).apply {
            tag = "speed_seek"; max = SPEED_STEPS
        }
        var speed = clampSpeed(initialSpeed)
        fun apply(newSpeed: Float) {
            speed = clampSpeed(newSpeed)
            readout.text = formatSpeedPercent(speed)
            seek.progress = ((speed * 100f).toInt() - 50) / 5
            onSpeedChanged(speed)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) apply((50 + progress * 5) / 100f)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        val seekLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        seekLp.bottomMargin = dp(activity, 6f)
        seek.layoutParams = seekLp
        column.addView(seek)

        val scale = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 8f)
            layoutParams = lp
        }
        for (p in listOf(50, 100, 200)) scale.addView(TextView(activity).apply {
            text = "$p%"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(dimColor)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 8f)
            layoutParams = lp
        })
        column.addView(scale)

        val quick = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        fun quickButton(text: String, target: Float) = TextView(activity).apply {
            this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(Color.TRANSPARENT); setStroke(dp(activity, 1f), accent)
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 8f)
            layoutParams = lp
            setOnClickListener { apply(target) }
        }
        // quick buttons aim relative to the current speed; -5%, normal speed, +5%
        quick.addView(TextView(activity).apply {
            text = "-5%"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(Color.TRANSPARENT); setStroke(dp(activity, 1f), accent)
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
            setOnClickListener { apply(speed - 0.05f) }
        })
        quick.addView(TextView(activity).apply {
            text = "100%"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(Color.TRANSPARENT); setStroke(dp(activity, 1f), accent)
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 8f)
            layoutParams = lp
            setOnClickListener { apply(DEFAULT_SPEED) }
        })
        quick.addView(TextView(activity).apply {
            text = "+5%"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad / 2, pad, pad / 2)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(Color.TRANSPARENT); setStroke(dp(activity, 1f), accent)
            }
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 8f)
            layoutParams = lp
            setOnClickListener { apply(speed + 0.05f) }
        })
        column.addView(quick)

        seek.progress = ((speed * 100f).toInt() - 50) / 5
        readout.text = formatSpeedPercent(speed)
        return column
    }

    /** Open Read's speed dialog: bottom-docked sheet with a Done button around the slider. */
    fun showSpeedDialog(activity: Activity, currentSpeed: Float, onSpeedChanged: (Float) -> Unit): Dialog {
        val dialog = bottomSheet(activity)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 14f)
            setPadding(pad, pad, pad, dp(activity, 18f))
        }
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 10f)
            layoutParams = lp
        }
        val title = TextView(activity).apply {
            text = "Reading speed"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (UiKit.night(activity)) Color.WHITE else Color.BLACK)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
        }
        val done = TextView(activity).apply {
            text = "Done"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(UiKit.ACCENT)
            val pad = dp(activity, 8f)
            setPadding(pad, dp(activity, 4f), pad, dp(activity, 4f))
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(title); header.addView(done)
        column.addView(header)
        column.addView(buildSpeedSliderView(activity, currentSpeed, onSpeedChanged))
        dialog.setContentView(scrollOf(activity, column))
        dialog.show()
        dockBottom(dialog)
        return dialog
    }

    /**
     * Builds Open Read's 2-column tabbed voice picker sheet content. [initialEngine]
     * picks the starting tab (default: the engine of [selectedId], else Kokoro).
     * Tapping a voice calls [onPick]; the Done button calls [onDismiss]. When the
     * selected engine isn't installed, a download banner offers to download it
     * ([onRequestDownload], else the Text to Speech tile is opened).
     */
    fun buildContentView(
        activity: Activity,
        title: String,
        selectedId: String?,
        initialEngine: String? = null,
        onDismiss: () -> Unit,
        onRequestDownload: ((String) -> Unit)? = null,
        onPick: (TtsVoice) -> Unit,
    ): View {
        val night = UiKit.night(activity)
        val accent = UiKit.ACCENT
        val textColor = if (night) Color.WHITE else Color.BLACK
        val dimColor = if (night) 0xFF9EA3AA.toInt() else 0xFF6B7078.toInt()

        val kokoroVoices = TextToSpeechActivity.KOKORO_VOICES
        val supertonicVoices = TextToSpeechActivity.SUPERTONIC_VOICES
        fun gradeOf(v: TtsVoice) = v.kokoro?.grade ?: v.supertonic?.grade ?: ""
        fun engineVoices(engine: String): List<TtsVoice> =
            VoiceCatalog.sortByGrade(
                if (engine == TextToSpeechActivity.SUPERTONIC) supertonicVoices else kokoroVoices) { gradeOf(it) }

        var engine = initialEngine ?: selectedId?.let { id ->
            kokoroVoices.firstOrNull { it.id == id }?.engine ?: supertonicVoices.firstOrNull { it.id == id }?.engine
        } ?: TextToSpeechActivity.KOKORO

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 14f)
            setPadding(pad, pad, pad, dp(activity, 18f))
            background = GradientDrawable().apply {
                setColor(if (night) UiKit.cardColor(activity) else Color.WHITE)
                cornerRadii = floatArrayOf(0f, 0f, 0f, 0f,
                    dp(activity, 20f).toFloat(), dp(activity, 20f).toFloat(),
                    dp(activity, 20f).toFloat(), dp(activity, 20f).toFloat())
            }
        }

        // Header row: title (weight 1f) + Done button.
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 2f)
            layoutParams = lp
        }
        val titleView = TextView(activity).apply {
            text = title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(textColor)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
        }
        val done = TextView(activity).apply {
            text = "Done"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD; setTextColor(accent)
            val pad = dp(activity, 8f)
            setPadding(pad, dp(activity, 4f), pad, dp(activity, 4f))
            setOnClickListener { onDismiss() }
        }
        header.addView(titleView); header.addView(done)
        column.addView(header)

        val subtitle = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(accent)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 10f)
            layoutParams = lp
        }
        column.addView(subtitle)

        // Tab clicks call refresh indirectly (local fun is declared below).
        var doRefresh: () -> Unit = {}
        // Engine pill tabs.
        val pills = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 10f)
            layoutParams = lp
        }
        val tabKokoro = TextView(activity).apply {
            tag = "tab_kokoro"
            text = "\u26A1 Kokoro (${VoiceCatalog.kokoroMales().size + VoiceCatalog.kokoroFemales().size})"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad, pad, pad)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
            setOnClickListener { engine = TextToSpeechActivity.KOKORO; doRefresh() }
        }
        val tabSupertonic = TextView(activity).apply {
            tag = "tab_supertonic"
            text = "\uD83C\uDF99\uFE0F Supertonic 3 (${VoiceCatalog.supertonicMales().size + VoiceCatalog.supertonicFemales().size})"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val pad = dp(activity, 9f)
            setPadding(pad, pad, pad, pad)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 8f)
            layoutParams = lp
            setOnClickListener { engine = TextToSpeechActivity.SUPERTONIC; doRefresh() }
        }
        pills.addView(tabKokoro); pills.addView(tabSupertonic)
        column.addView(pills)

        // Download banner (shown when the selected engine isn't installed).
        val banner = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 12f)
            setPadding(pad, pad, pad, pad)
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 10f)
            layoutParams = lp
            visibility = View.GONE
            tag = "download_banner"
        }
        column.addView(banner)

        // 2-column Male / Female headers.
        val columnsHeader = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(activity, 6f)
            layoutParams = lp
        }
        val colMale = TextView(activity).apply {
            tag = "col_header_male"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            setTextColor(dimColor)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginEnd = dp(activity, 8f)
            layoutParams = lp
        }
        val colFemale = TextView(activity).apply {
            tag = "col_header_female"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            setTextColor(dimColor)
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            layoutParams = lp
        }
        columnsHeader.addView(colMale); columnsHeader.addView(colFemale)
        column.addView(columnsHeader)

        val gridRows = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            tag = "voice_grid_rows"
        }
        column.addView(gridRows)

        fun refresh() {
            val supertonic = engine == TextToSpeechActivity.SUPERTONIC
            pillStyle(tabKokoro, !supertonic, night)
            pillStyle(tabSupertonic, supertonic, night)
            subtitle.text = if (supertonic)
                "\uD83C\uDF99\uFE0F ${VoiceCatalog.supertonicMales().size + VoiceCatalog.supertonicFemales().size} studio 44.1 kHz offline voices \u00B7 ultra-fast & consistent"
            else
                "\u26A1 ${VoiceCatalog.kokoroMales().size + VoiceCatalog.kokoroFemales().size} lightweight offline Kokoro voices \u00B7 highest to lowest"
            val installed = if (supertonic) SupertonicTts.installed(activity) else KokoroTts.installed(activity)
            val missingBytes = if (supertonic) SupertonicTts.missingBytes(activity) else KokoroTts.missingBytes(activity)
            val sizeMb = (missingBytes + 500_000L) / 1_000_000L
            val engineName = if (supertonic) "Supertonic" else "Kokoro"
            banner.removeAllViews()
            if (installed) {
                banner.visibility = View.GONE
            } else {
                banner.visibility = View.VISIBLE
                val note = TextView(activity).apply {
                    text = "$engineName voices aren't downloaded yet (~$sizeMb MB, one-time, 100% offline)."
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(textColor)
                }
                val download = TextView(activity).apply {
                    text = "Download $engineName (~$sizeMb MB)"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE); gravity = Gravity.CENTER
                    val pad = dp(activity, 9f)
                    setPadding(pad, pad, pad, pad)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10f).toFloat(); setColor(accent)
                    }
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    lp.topMargin = dp(activity, 8f)
                    layoutParams = lp
                    setOnClickListener {
                        if (onRequestDownload != null) onRequestDownload(engine)
                        else activity.startActivity(Intent(activity, TextToSpeechActivity::class.java))
                    }
                }
                banner.addView(note); banner.addView(download)
            }
            val males = engineVoices(engine).filter { !it.female }
            val females = engineVoices(engine).filter { it.female }
            colMale.text = "Male (${males.size})"
            colFemale.text = "Female (${females.size})"
            gridRows.removeAllViews()
            val rowCount = maxOf(males.size, females.size)
            for (rowIndex in 0 until rowCount) {
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    lp.bottomMargin = dp(activity, 6f)
                    layoutParams = lp
                }
                row.addView(cellOrSpacer(activity, males.getOrNull(rowIndex), selectedId, night, onPick))
                row.addView(cellOrSpacer(activity, females.getOrNull(rowIndex), selectedId, night, onPick))
                gridRows.addView(row)
            }
        }
        doRefresh = ::refresh
        refresh()
        return column
    }

    /** Show a picker for [title]. [selectedId] marks the current voice; tapping a
     * voice dismisses the sheet and passes the chosen voice to [onPick]. */
    fun show(activity: Activity, title: String, selectedId: String?, onPick: (TtsVoice) -> Unit) {
        val dialog = bottomSheet(activity)
        dialog.setContentView(buildContentView(activity, title, selectedId,
            onDismiss = { dialog.dismiss() },
            onRequestDownload = null,
            onPick = { v -> dialog.dismiss(); onPick(v) }))
        dialog.show()
        dockBottom(dialog)
    }

    /** One voice cell, or an empty weight-1f spacer when this column has no voice for the row. */
    private fun cellOrSpacer(
        activity: Activity, v: TtsVoice?, selectedId: String?, night: Boolean, onPick: (TtsVoice) -> Unit,
    ): View {
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val margin = dp(activity, 8f)
        if (v == null) return View(activity).apply { layoutParams = lp }
        val selected = v.id == selectedId
        val accent = UiKit.ACCENT
        val textColor = if (night) Color.WHITE else Color.BLACK
        val dimColor = if (night) 0xFFB6BAC2.toInt() else 0xFF6B7078.toInt()
        val cell = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 8f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10f).toFloat()
                setColor(if (selected) (accent and 0xFFFFFF or (0x2E shl 24)) else UiKit.cardColor(activity))
                if (selected) setStroke(dp(activity, 1f), accent) else setStroke(dp(activity, 1f), UiKit.lineColor(activity))
            }
            layoutParams = lp.apply { marginStart = if (cellMarginStart(activity)) 0 else margin }
            setOnClickListener { onPick(v) }
        }
        val grade = v.kokoro?.grade ?: v.supertonic?.grade ?: ""
        val badge = TextView(activity).apply {
            text = grade; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            minWidth = dp(activity, 28f)
            val pad = dp(activity, 5f)
            setPadding(pad, dp(activity, 2f), pad, dp(activity, 2f))
            val gradeColor = when {
                grade.startsWith("A") -> 0xFF2E7D32.toInt()
                grade.startsWith("B") -> 0xFF1565C0.toInt()
                else -> 0xFF616161.toInt()
            }
            if (selected) {
                setTextColor(Color.WHITE)
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 6f).toFloat(); setColor(accent)
                }
            } else {
                setTextColor(gradeColor)
                val alpha = if (grade.startsWith("A")) 0x33 else if (grade.startsWith("B")) 0x2E else 0x22
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 6f).toFloat()
                    setColor(gradeColor and 0xFFFFFF or (alpha shl 24))
                }
            }
            val blp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            blp.bottomMargin = dp(activity, 4f)
            layoutParams = blp
        }
        val name = TextView(activity).apply {
            text = if (selected) "\u2713 ${v.name}" else v.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            setMaxLines(1)
        }
        val about = TextView(activity).apply {
            text = v.about; setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(dimColor); alpha = 0.62f; setMaxLines(1)
        }
        cell.addView(badge); cell.addView(name); cell.addView(about)
        return cell
    }

    private fun cellMarginStart(activity: Activity): Boolean = false

    private fun pillStyle(pill: TextView, selected: Boolean, night: Boolean) {
        if (selected) {
            pill.setTextColor(Color.WHITE)
            pill.background = GradientDrawable().apply {
                cornerRadius = dp(activity(pill), 10f).toFloat(); setColor(UiKit.ACCENT)
            }
        } else {
            pill.setTextColor(if (night) Color.WHITE else Color.BLACK)
            pill.background = GradientDrawable().apply {
                cornerRadius = dp(activity(pill), 10f).toFloat()
                setColor(if (night) 0x22FFFFFF else 0x16000000)
            }
        }
    }

    private fun activity(pill: TextView) = pill.context as Activity

    private fun bottomSheet(activity: Activity): Dialog {
        val dialog = Dialog(activity)
        val bg = GradientDrawable().apply {
            setColor(if (UiKit.night(activity)) UiKit.cardColor(activity) else Color.WHITE)
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f,
                dp(activity, 20f).toFloat(), dp(activity, 20f).toFloat(),
                dp(activity, 20f).toFloat(), dp(activity, 20f).toFloat())
        }
        dialog.window?.setBackgroundDrawable(bg)
        return dialog
    }

    private fun dockBottom(dialog: Dialog) {
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val attrs = dialog.window?.attributes
        if (attrs != null) {
            attrs.gravity = Gravity.BOTTOM
            dialog.window?.attributes = attrs
        }
    }

    private fun scrollOf(activity: Activity, content: View): ScrollView =
        ScrollView(activity).apply { addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT)) }

    private fun dp(activity: Activity, value: Float): Int = TypedValue
        .applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, activity.resources.displayMetrics).toInt()
}
