// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Unified voice picker dialog (R7-5). Uses standard Android Views only (no
 * ComposeView), so it works inside plain [Activity] subclasses such as Open
 * Chat. Shows every installed engine with MALES/FEMALES sections sorted
 * highest-rated first, each voice badged with its rating.
 */
object VoicePickerDialog {
    /**
     * Show a picker for [title]. [selectedId] marks the current voice; tapping
     * a row dismisses the dialog and passes the chosen voice to [onPick].
     */
    fun show(activity: Activity, title: String, selectedId: String?, onPick: (TtsVoice) -> Unit) {
        val all = ChatSpeaker.voices(activity)
        val dialog = AlertDialog.Builder(activity).setTitle(title)
            .setNegativeButton("Close", null).create()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(activity, 16f)
            setPadding(pad, dp(activity, 8f), pad, dp(activity, 8f))
        }
        fun header(t: String) = column.addView(TextView(activity).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD; alpha = 0.6f; letterSpacing = 0.08f
            setPadding(0, dp(activity, 12f), 0, dp(activity, 4f))
        })
        for (engine in TextToSpeechActivity.SUPPORTED_ENGINES) {
            val engineVoices = all.filter { it.engine == engine }
            if (engineVoices.isEmpty()) continue
            header(if (engine == TextToSpeechActivity.SUPERTONIC) "SUPERTONIC 3" else "KOKORO")
            for (female in listOf(false, true)) {
                val group = VoiceCatalog.sortByGrade(engineVoices.filter { it.female == female }) {
                    it.kokoro?.grade ?: it.supertonic?.grade ?: ""
                }
                if (group.isEmpty()) continue
                header(if (female) "FEMALES" else "MALES")
                for (v in group) column.addView(row(activity, v, v.id == selectedId) {
                    dialog.dismiss(); onPick(v)
                })
            }
        }
        dialog.setView(ScrollView(activity).apply { addView(column) })
        dialog.show()
    }

    private fun row(activity: Activity, v: TtsVoice, selected: Boolean, onPick: () -> Unit): View {
        val grade = v.kokoro?.grade ?: v.supertonic?.grade ?: ""
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(activity, 4f), dp(activity, 6f), dp(activity, 4f), dp(activity, 6f))
            if (selected) background = GradientDrawable().apply {
                cornerRadius = dp(activity, 8f).toFloat(); setColor(0x334CAF50)
            }
        }
        val badge = TextView(activity).apply {
            text = grade; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            val pad = dp(activity, 8f)
            setPadding(pad, dp(activity, 3f), pad, dp(activity, 3f))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 6f).toFloat(); setColor(gradeColor(grade))
            }
        }
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.marginStart = dp(activity, 10f)
            layoutParams = lp
            addView(TextView(activity).apply {
                text = if (selected) "\u2713  " + v.name else v.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
            })
            addView(TextView(activity).apply {
                text = v.about; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); alpha = 0.7f
            })
        }
        row.addView(badge, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(texts)
        row.setOnClickListener { onPick() }
        return row
    }

    private fun gradeColor(grade: String): Int = when {
        grade.startsWith("A") -> 0xFF2E7D32.toInt() // green
        grade.startsWith("B") -> 0xFF1565C0.toInt() // blue
        else -> 0xFF616161.toInt()                  // grey
    }

    private fun dp(activity: Activity, value: Float): Int = TypedValue
        .applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, activity.resources.displayMetrics).toInt()
}