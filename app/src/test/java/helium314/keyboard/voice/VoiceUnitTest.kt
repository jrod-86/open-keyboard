// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.Plugins
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Safety-net tests for the voice typing feature (App 4, Job 4b): spoken commands, punctuation,
 * spelling regions, model download URLs and voice preferences. Deterministic, no mic needed.
 */
@RunWith(RobolectricTestRunner::class)
class VoiceUnitTest {

    private lateinit var ctx: Context

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        // Make every voice command switch explicitly on, so Plugins state left over from
        // another test class (shared JVM) can never make these tests flake.
        Plugins.set(ctx, "voice_commands", true)
        for (id in listOf("vc_delete", "vc_send", "vc_stop", "vc_clear", "vc_punctuation", "vc_change", "vc_rewrite", "vc_write"))
            Plugins.set(ctx, id, true)
    }

    // ---------- VoiceCommands.action ----------

    @Test
    fun `action recognises delete-that commands including capitals and punctuation`() {
        assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action("delete that"))
        assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action("Delete That."))
        assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action("undo that"))
        assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action("scratch that"))
        assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action("delete"))
    }

    @Test
    fun `action recognises common mis-hearings of delete that`() {
        for (mishearing in listOf("delete it", "delete this", "delete the", "the lead that", "deleted that", "delete dat", "remove that", "erase that"))
            assertEquals(VoiceCommands.Action.DELETE_THAT, VoiceCommands.action(mishearing), "mishearing: $mishearing")
    }

    @Test
    fun `action only sends on a full send-message command`() {
        assertNull(VoiceCommands.action("send"), "bare 'send' in a sentence must never send by accident")
        assertEquals(VoiceCommands.Action.SEND, VoiceCommands.action("send message"))
        assertEquals(VoiceCommands.Action.SEND, VoiceCommands.action("send the message"))
        assertEquals(VoiceCommands.Action.SEND, VoiceCommands.action("Send My Message"))
        assertNull(VoiceCommands.action("please send message now"), "not the whole sentence")
    }

    @Test
    fun `action recognises stop and clear-all commands`() {
        assertEquals(VoiceCommands.Action.STOP, VoiceCommands.action("stop listening"))
        assertEquals(VoiceCommands.Action.STOP, VoiceCommands.action("stop voice typing"))
        assertEquals(VoiceCommands.Action.CLEAR_ALL, VoiceCommands.action("clear all"))
        assertEquals(VoiceCommands.Action.CLEAR_ALL, VoiceCommands.action("delete all"))
        assertEquals(VoiceCommands.Action.CLEAR_ALL, VoiceCommands.action("clear everything"))
    }

    @Test
    fun `action ignores ordinary sentences`() {
        assertNull(VoiceCommands.action("I want to buy some milk for dinner"))
        assertNull(VoiceCommands.action("the cat sat on the mat"))
        assertNull(VoiceCommands.action(""))
    }

    // ---------- VoiceCommands.edit ----------

    @Test
    fun `edit replaces one phrase with another`() {
        val edit = requireNotNull(VoiceCommands.edit("change dinner to lunch"))
        assertTrue(edit is VoiceCommands.Edit.Replace)
        val replace = edit as VoiceCommands.Edit.Replace
        assertEquals("dinner", replace.old)
        assertEquals("lunch", replace.new)

        val replace2 = VoiceCommands.edit("replace colour with color") as VoiceCommands.Edit.Replace
        assertEquals("colour", replace2.old)
        assertEquals("color", replace2.new)

        // trailing full stop is allowed
        val punctuated = VoiceCommands.edit("change dinner to lunch.") as VoiceCommands.Edit.Replace
        assertEquals("dinner", punctuated.old)
        assertEquals("lunch", punctuated.new)
    }

    @Test
    fun `edit accepts up to a four-word old phrase`() {
        val edit = VoiceCommands.edit("change the big red apple to a pear") as VoiceCommands.Edit.Replace
        assertEquals("the big red apple", edit.old)
        assertEquals("a pear", edit.new)
    }

    @Test
    fun `edit rejects an old phrase of more than four words`() {
        assertNull(VoiceCommands.edit("change the very big red apple to a pear"))
        assertNull(VoiceCommands.edit("replace the milk from the fridge with juice"))
    }

    @Test
    fun `edit recognises rewrite commands`() {
        val shorter = VoiceCommands.edit("make that shorter") as VoiceCommands.Edit.Rewrite
        assertEquals("Shorter", shorter.label)
        val friendlier = VoiceCommands.edit("make it a bit more friendly") as VoiceCommands.Edit.Rewrite
        assertEquals("Friendlier", friendlier.label)
        val professional = VoiceCommands.edit("make this more professional") as VoiceCommands.Edit.Rewrite
        assertEquals("Professional", professional.label)
    }

    @Test
    fun `edit ignores unknown rewrite labels and unrelated sentences`() {
        assertNull(VoiceCommands.edit("make that rainbow"))
        assertNull(VoiceCommands.edit("hello there how are you"))
    }

    // ---------- VoiceCommands.endsWithSend / withoutSend ----------

    @Test
    fun `trailing send is matched and stripped`() {
        assertTrue(VoiceCommands.endsWithSend("hey there send"))
        assertTrue(VoiceCommands.endsWithSend("hey there send it"))
        assertTrue(VoiceCommands.endsWithSend("buy milk, send."))
        assertEquals("hey there", VoiceCommands.withoutSend("hey there send"))
        assertEquals("hey there", VoiceCommands.withoutSend("hey there send it"))
        assertEquals("buy milk", VoiceCommands.withoutSend("buy milk, send."))
    }

    @Test
    fun `send in the middle of a sentence is not a send command`() {
        assertFalse(VoiceCommands.endsWithSend("send me the report"))
        assertEquals("send me the report", VoiceCommands.withoutSend("send me the report"))
    }

    // ---------- VoiceCommands.punctuate ----------

    @Test
    fun `punctuate turns spoken comma into a comma`() {
        assertEquals("hello, world", VoiceCommands.punctuate("hello comma world"))
    }

    @Test
    fun `punctuate turns new line and its mis-hearings into a line break`() {
        assertEquals("\n", VoiceCommands.punctuate("new line"))
        assertEquals("\n", VoiceCommands.punctuate("near line"))
        assertEquals("\n", VoiceCommands.punctuate("knew line"))
        assertEquals("\n", VoiceCommands.punctuate("newline"))
        assertEquals("\n\n", VoiceCommands.punctuate("new paragraph"))
    }

    @Test
    fun `punctuate prefers the longest spoken phrase`() {
        assertEquals("wow!", VoiceCommands.punctuate("wow exclamation mark"))
        assertEquals("wow!", VoiceCommands.punctuate("wow exclamation point"))
        assertEquals("hey?", VoiceCommands.punctuate("hey question mark"))
        assertEquals("um.", VoiceCommands.punctuate("um full stop"))
    }

    @Test
    fun `punctuate places brackets correctly`() {
        assertEquals("(hi)", VoiceCommands.punctuate("open bracket hi close bracket"))
    }

    @Test
    fun `punctuate capitalises after a sentence end`() {
        assertEquals("hello. World", VoiceCommands.punctuate("hello. world"))
        assertEquals("ok. Next part", VoiceCommands.punctuate("ok. next part"))
    }

    // ---------- VoiceSpelling ----------

    @Test
    fun `spelling leaves US text unchanged`() {
        assertEquals("I like the color center and its theater", VoiceSpelling.apply("I like the color center and its theater", EnglishRegion.US))
    }

    @Test
    fun `spelling applies our and ise maps in the UK`() {
        assertEquals("colour favourite realise organise", VoiceSpelling.apply("color favorite realize organize", EnglishRegion.UK))
    }

    @Test
    fun `spelling applies our only in Canada and keeps ise words`() {
        assertEquals("colour realize", VoiceSpelling.apply("color realize", EnglishRegion.CA))
    }

    @Test
    fun `spelling keeps the case of each word`() {
        assertEquals("COLOUR Colour colour", VoiceSpelling.apply("COLOR Color color", EnglishRegion.UK))
    }

    // ---------- VoiceModel.url ----------

    @Test
    fun `live model url points at huggingface with repo and file`() {
        val url = VoiceModel.LIVE_NEMOTRON.url("tokens.txt")
        assertTrue(url.startsWith("https://huggingface.co/"))
        assertTrue(url.contains(VoiceModel.LIVE_NEMOTRON.repo))
        assertTrue(url.endsWith("/resolve/main/tokens.txt"))
    }

    @Test
    fun `cleanup model url points at huggingface with repo and file`() {
        val url = VoiceModel.PARAKEET_EN.url("encoder.int8.onnx")
        assertTrue(url.startsWith("https://huggingface.co/"))
        assertTrue(url.contains(VoiceModel.PARAKEET_EN.repo))
        assertTrue(url.endsWith("/resolve/main/encoder.int8.onnx"))
    }

    // ---------- VoiceModel licence ----------

    @Test
    fun `every model carries a licence name https url and attribution`() {
        for (model in VoiceModel.entries) {
            assertTrue(model.licenseName.isNotBlank(), "licenceName blank for ${model.name}")
            assertTrue(model.licenseUrl.startsWith("https://"), "licenceUrl not https for ${model.name}")
            assertTrue(model.licenseAttribution.isNotBlank(), "licenceAttribution blank for ${model.name}")
        }
    }

    @Test
    fun `nemotron model names the NVIDIA Open Model License Agreement`() {
        val m = VoiceModel.LIVE_NEMOTRON
        assertEquals("NVIDIA Open Model License Agreement", m.licenseName)
        assertTrue(m.licenseAttribution.contains("NVIDIA Open Model License Agreement"))
        assertTrue(m.licenseAttribution.contains("Licensed by NVIDIA Corporation"))
    }

    // ---------- VoicePrefs ----------

    @Test
    fun `voice prefs defaults`() {
        assertTrue(VoicePrefs.noiseReduction(ctx), "noise reduction is on by default")
        assertFalse(VoicePrefs.callMic(ctx))
        assertFalse(VoicePrefs.keepRecording(ctx))
        assertEquals(EnglishRegion.US, VoicePrefs.region(ctx))
        assertEquals(0L, VoicePrefs.lastUsed(ctx))
    }

    @Test
    fun `last recording file lives under cache slash voice`() {
        assertEquals(File(ctx.cacheDir, "voice/last-recording.wav").path, VoicePrefs.lastRecording(ctx).path)
    }

    @Test
    fun `voice prefs setters round-trip`() {
        VoicePrefs.setNoiseReduction(ctx, false)
        assertFalse(VoicePrefs.noiseReduction(ctx))
        VoicePrefs.setCallMic(ctx, true)
        assertTrue(VoicePrefs.callMic(ctx))
        VoicePrefs.setKeepRecording(ctx, true)
        assertTrue(VoicePrefs.keepRecording(ctx))
        VoicePrefs.setRegion(ctx, EnglishRegion.UK)
        assertEquals(EnglishRegion.UK, VoicePrefs.region(ctx))
    }
}