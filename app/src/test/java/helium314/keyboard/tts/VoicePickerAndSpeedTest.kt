// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.tts

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R8-3 gate tests: Open Read's 2-column tabbed voice picker layout, tab switching,
 * Zonos-free engines, and the Reading Speed Slider helpers (clamping, formatting,
 * quick buttons) plus speed preference persistence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoicePickerAndSpeedTest {

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).get()

    private fun picker(selectedId: String? = null, initialEngine: String? = null): View =
        VoicePickerDialog.buildContentView(
            activity(), "Choose a voice", selectedId, initialEngine, {}, null, {})

    private fun textsOf(root: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out.add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    /** Returns the LAST TextView with the given text (quick buttons sit after scale labels). */
    private fun findText(root: View, text: String, exclude: View? = null): TextView? {
        var found: TextView? = null
        fun walk(v: View) {
            if (v is TextView && v.text.toString() == text && v !== exclude) found = v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return found
    }

    // ---------- speed helpers (pure logic) ----------

    @Test
    fun clampSpeedSnapsToFivePercentStepsAndClampsToHalfThroughDouble() {
        assertEquals(0.5f, VoicePickerDialog.clampSpeed(0.1f), 0.0f)
        assertEquals(1.0f, VoicePickerDialog.clampSpeed(1.0f), 0.0f)
        assertEquals(1.25f, VoicePickerDialog.clampSpeed(1.23f), 0.0f)
        assertEquals(2.0f, VoicePickerDialog.clampSpeed(3.5f), 0.0f)
        assertEquals(VoicePickerDialog.MIN_SPEED, VoicePickerDialog.clampSpeed(-1.0f), 0.0f)
        assertEquals(1.0f, VoicePickerDialog.DEFAULT_SPEED, 0.0f)
    }

    @Test
    fun chatSpeakerClampsSpeedExactlyTheSameWay() {
        assertEquals(0.5f, ChatSpeaker.clampedSpeed(0.1f), 0.0f)
        assertEquals(1.0f, ChatSpeaker.clampedSpeed(1.0f), 0.0f)
        assertEquals(1.25f, ChatSpeaker.clampedSpeed(1.23f), 0.0f)
        assertEquals(2.0f, ChatSpeaker.clampedSpeed(3.5f), 0.0f)
    }

    @Test
    fun formatSpeedPercentReadsWholePercentages() {
        assertEquals("50%", VoicePickerDialog.formatSpeedPercent(0.5f))
        assertEquals("100%", VoicePickerDialog.formatSpeedPercent(1.0f))
        assertEquals("125%", VoicePickerDialog.formatSpeedPercent(1.25f))
        assertEquals("200%", VoicePickerDialog.formatSpeedPercent(2.0f))
    }

    @Test
    fun speedSliderViewHasThirtyStepSeekBarLiveReadoutAndQuickButtons() {
        val changes = mutableListOf<Float>()
        val view = VoicePickerDialog.buildSpeedSliderView(activity(), 1.0f) { changes.add(it) }
        val seek = view.findViewWithTag<SeekBar>("speed_seek")
        assertNotNull("speed SeekBar must exist", seek)
        assertEquals("SeekBar must cover 50%..200% in 5% steps", 30, seek!!.max)
        val readout = view.findViewWithTag<TextView>("speed_readout")
        assertNotNull("live percentage readout must exist", readout)
        assertEquals("100%", readout!!.text.toString())
        val all = textsOf(view)
        assertTrue(all.contains("-5%"))
        assertTrue(all.contains("+5%"))
        assertTrue(all.contains("50%"))
        assertTrue(all.contains("200%"))
        // quick buttons: +5% lifts, 100% resets, -5% lowers, each clamped
        findText(view, "+5%")!!.performClick()
        assertEquals(1.05f, changes.last(), 0.0f)
        findText(view, "100%", exclude = readout)!!.performClick()
        assertEquals(1.0f, changes.last(), 0.0f)
        findText(view, "-5%")!!.performClick()
        assertEquals(0.95f, changes.last(), 0.0f)
        assertEquals("95%", readout!!.text.toString())
    }

    // ---------- 2-column voice picker layout ----------

    @Test
    fun twoColumnHeadersAreSideBySideInOneHorizontalRow() {
        val view = picker()
        val male = view.findViewWithTag<TextView>("col_header_male")
        val female = view.findViewWithTag<TextView>("col_header_female")
        assertNotNull("Male column header must exist", male)
        assertNotNull("Female column header must exist", female)
        assertTrue("headers must share one parent row", male!!.parent === female!!.parent)
        val headerRow = male!!.parent as LinearLayout
        assertEquals("headers must sit side-by-side", LinearLayout.HORIZONTAL, headerRow.orientation)
        assertEquals("Male (${VoiceCatalog.kokoroMales().size})", male!!.text.toString())
        assertEquals("Female (${VoiceCatalog.kokoroFemales().size})", female!!.text.toString())
    }

    @Test
    fun everyGridRowIsHorizontalWithExactlyTwoColumns() {
        val view = picker()
        val rows = view.findViewWithTag<ViewGroup>("voice_grid_rows")
        assertNotNull("voice grid rows container must exist", rows)
        assertTrue(rows!!.childCount > 0)
        for (i in 0 until rows!!.childCount) {
            val row = rows!!.getChildAt(i) as LinearLayout
            assertEquals("row $i must be horizontal", LinearLayout.HORIZONTAL, row.orientation)
            assertEquals("row $i must have exactly 2 columns", 2, row.childCount)
        }
    }

    @Test
    fun engineTabsShowCountsAndSwitchingRebuildsTheGrid() {
        val view = picker()
        val kokoroTab = view.findViewWithTag<TextView>("tab_kokoro")
        val supertonicTab = view.findViewWithTag<TextView>("tab_supertonic")
        assertNotNull("Kokoro engine pill must exist", kokoroTab)
        assertNotNull("Supertonic engine pill must exist", supertonicTab)
        val kokoroTotal = VoiceCatalog.kokoroMales().size + VoiceCatalog.kokoroFemales().size
        val superTotal = VoiceCatalog.supertonicMales().size + VoiceCatalog.supertonicFemales().size
        assertTrue(kokoroTab!!.text.contains("Kokoro ($kokoroTotal)"))
        assertTrue(supertonicTab!!.text.contains("Supertonic 3 ($superTotal)"))
        supertonicTab!!.performClick()
        val male = view.findViewWithTag<TextView>("col_header_male")!!
        val female = view.findViewWithTag<TextView>("col_header_female")!!
        assertEquals("Male (${VoiceCatalog.supertonicMales().size})", male.text.toString())
        assertEquals("Female (${VoiceCatalog.supertonicFemales().size})", female.text.toString())
        val rows = view.findViewWithTag<ViewGroup>("voice_grid_rows")!!
        assertEquals(maxOf(VoiceCatalog.supertonicMales().size, VoiceCatalog.supertonicFemales().size),
            rows.childCount)
        assertTrue("Supertonic subtitle must appear after switching",
            textsOf(view).any { it.contains("44.1 kHz") })
    }

    @Test
    fun initialEngineFollowsSelectedIdAndInitialEngineParameter() {
        val kokoroId = TextToSpeechActivity.KOKORO_VOICES[0].id
        val bySelected = picker(selectedId = kokoroId)
        assertEquals("Male (${VoiceCatalog.kokoroMales().size})",
            bySelected.findViewWithTag<TextView>("col_header_male")!!.text.toString())
        val byParam = picker(initialEngine = TextToSpeechActivity.SUPERTONIC)
        assertEquals("Male (${VoiceCatalog.supertonicMales().size})",
            byParam.findViewWithTag<TextView>("col_header_male")!!.text.toString())
    }

    @Test
    fun noZonosVoicesAppearInEitherEngineTab() {
        val view = picker()
        assertNotNull(view.findViewWithTag<TextView>("tab_kokoro"))
        assertNotNull(view.findViewWithTag<TextView>("tab_supertonic"))
        fun assertNoZonos() {
            val rows = view.findViewWithTag<ViewGroup>("voice_grid_rows")!!
            for (i in 0 until rows.childCount) {
                val row = rows.getChildAt(i) as ViewGroup
                for (j in 0 until row.childCount) {
                    for (t in textsOf(row.getChildAt(j)))
                        assertTrue("no zonos voice expected, got '$t'", !t.contains("zonos", true))
                }
            }
        }
        assertNoZonos()
        view.findViewWithTag<TextView>("tab_supertonic")!!.performClick()
        assertNoZonos()
    }

    // ---------- speed preference persistence ----------

    @Test
    fun speedPreferencesPersistClampedValues() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val chat = app.getSharedPreferences("chat", Context.MODE_PRIVATE)
        chat.edit().putFloat("chat_tts_speed", VoicePickerDialog.clampSpeed(1.23f)).apply()
        assertEquals(1.25f, chat.getFloat("chat_tts_speed", VoicePickerDialog.DEFAULT_SPEED), 0.0f)
        val tts = app.getSharedPreferences("text_to_speech", Context.MODE_PRIVATE)
        tts.edit().putFloat("speed", VoicePickerDialog.clampSpeed(0.1f)).apply()
        assertEquals(0.5f, tts.getFloat("speed", VoicePickerDialog.DEFAULT_SPEED), 0.0f)
    }
}
