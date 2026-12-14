package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowToast
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AiWriterUndoTest {
    @Test
    fun pluginPendingTextIsCommittedOnceAndCleared() {
        val ic = Mockito.mock(InputConnection::class.java)
        Plugins.setPending("hello from the plugin")
        assertTrue(Plugins.deliverPending(ic), "pending text should be committed")
        Mockito.verify(ic).commitText("hello from the plugin", 1)
        assertFalse(Plugins.deliverPending(ic), "pending must be cleared after delivery")
        Mockito.verify(ic, Mockito.times(1)).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun undoDeletesTheAiResultAndRestoresTheOriginal() {
        val ic = Mockito.mock(InputConnection::class.java)
        val ime = Mockito.mock(LatinIME::class.java)
        Mockito.`when`(ime.getCurrentInputConnection()).thenReturn(ic)
        Mockito.`when`(ic.getTextBeforeCursor(8000, 0)).thenReturn("typed text AI RESULT")
        WritingTools.rememberForUndo("typed text ORIGINAL", "AI RESULT")
        WritingTools.undo(ime)
        Mockito.verify(ic).deleteSurroundingText("AI RESULT".length, 0)
        Mockito.verify(ic).commitText("typed text ORIGINAL", 1)
    }

    @Test
    fun undoRefusesWhenTheResultIsNoLongerAtTheCursor() {
        val ic = Mockito.mock(InputConnection::class.java)
        val ime = Mockito.mock(LatinIME::class.java)
        Mockito.`when`(ime.getCurrentInputConnection()).thenReturn(ic)
        // the refusal path builds a real Toast, which needs real resources from the context
        Mockito.`when`(ime.getResources())
            .thenReturn(ApplicationProvider.getApplicationContext<Application>().resources)
        Mockito.`when`(ic.getTextBeforeCursor(8000, 0)).thenReturn("typed text something else")
        WritingTools.rememberForUndo("typed text ORIGINAL", "AI RESULT")
        WritingTools.undo(ime)
        Mockito.verify(ic, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
        Mockito.verify(ic, Mockito.never()).deleteSurroundingText(Mockito.anyInt(), Mockito.anyInt())
        assertEquals("Can't undo now", ShadowToast.getTextOfLatestToast())
    }

    // ---- Decision 5: AiWriterHandoff (cross-process file handoff) ----

    private fun handoffFile(ctx: Context): File = File(ctx.noBackupFilesDir, "ai_writer_handoff.json")

    @Test
    fun aiWriterHandoffDeliversPayloadExactlyOnceAndDeletesFile() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        handoffFile(ctx).delete()
        AiWriterHandoff.write(ctx, "generated answer", "prompt text", "generated answer")
        val payload = AiWriterHandoff.consume(ctx)
        assertNotNull(payload, "written payload must be consumable")
        assertEquals("generated answer", payload.text)
        assertEquals("prompt text", payload.undoOriginal)
        assertEquals("generated answer", payload.undoResult)
        assertFalse(handoffFile(ctx).exists(), "handoff file must be deleted after consumption")
        assertNull(AiWriterHandoff.consume(ctx), "second consume must return null (exactly-once)")
    }

    @Test
    fun aiWriterHandoffDiscardsStalePayloadAndDeletesFile() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        handoffFile(ctx).delete()
        AiWriterHandoff.write(ctx, "old answer", "old prompt", "old answer")
        val tooLate = System.currentTimeMillis() + AiWriterHandoff.MAX_AGE_MS + 60_000L
        assertNull(AiWriterHandoff.consume(ctx, tooLate), "payload older than MAX_AGE_MS must be discarded")
        assertFalse(handoffFile(ctx).exists(), "stale handoff file must be deleted")
    }

    @Test
    fun aiWriterHandoffDiscardsCorruptPayloadSafely() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = handoffFile(ctx)
        file.delete()
        file.writeText("{not valid json!!")
        assertNull(AiWriterHandoff.consume(ctx), "corrupt JSON must be discarded without crashing")
        assertFalse(file.exists(), "corrupt handoff file must be deleted")
    }

    // ---- Decision 5: manifest check (AiWriterActivity must run in :chat) ----

    /** Finds [relative] under src/main or app/src/main; :app:testDebugUnitTest runs with cwd = app/. */
    private fun sourceFile(relative: String): File {
        for (base in listOf("src/main", "app/src/main")) {
            val file = File(base, relative)
            if (file.isFile) return file
        }
        throw AssertionError("Missing $relative (looked under src/main and app/src/main)")
    }

    @Test
    fun aiWriterActivityRunsInChatProcess() {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(sourceFile("AndroidManifest.xml")).documentElement
        val nodes = root.getElementsByTagName("activity")
        val matches = (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .filter { it.getAttribute("android:name") == "helium314.keyboard.latin.AiWriterActivity" }
        assertEquals(1, matches.size, "Expected exactly one <activity> for AiWriterActivity")
        assertEquals(":chat", matches.first().getAttribute("android:process"))
    }
}