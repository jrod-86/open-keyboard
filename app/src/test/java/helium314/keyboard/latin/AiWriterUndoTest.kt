package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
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
        // deliverPending now only clears pending when the commit is accepted, so stub it true.
        Mockito.`when`(ic.commitText("hello from the plugin", 1)).thenReturn(true)
        Plugins.setPending("hello from the plugin")
        assertTrue(Plugins.deliverPending(ic), "pending text should be committed")
        Mockito.verify(ic).commitText("hello from the plugin", 1)
        assertFalse(Plugins.deliverPending(ic), "pending must be cleared after delivery")
        Mockito.verify(ic, Mockito.times(1)).commitText(Mockito.anyString(), Mockito.anyInt())
    }

    @Test
    fun pluginPendingTextSurvivesRefusedCommitsAndRetriesUntilAccepted() {
        val good = Mockito.mock(InputConnection::class.java)
        val refusing = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(refusing.commitText("kept answer", 1)).thenReturn(false)
        Plugins.setPending("kept answer")
        assertFalse(Plugins.deliverPending(null), "null connection must not deliver")
        assertFalse(Plugins.deliverPending(refusing), "a refused commit must not clear pending")
        assertFalse(Plugins.deliverPending(null), "still pending after a failed try")
        Mockito.`when`(good.commitText("kept answer", 1)).thenReturn(true)
        assertTrue(Plugins.deliverPending(good), "a successful commit delivers the text")
        assertFalse(Plugins.deliverPending(good), "pending cleared after success")
        Mockito.verify(refusing).commitText("kept answer", 1)
        Mockito.verify(good).commitText("kept answer", 1)
    }

    @Test
    fun threeConsecutiveWriteInsertUndoCyclesAllDeliver() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        handoffFile(ctx).delete()
        val realField = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        for (cycle in 1..3) {
            val result = "answer $cycle"
            val original = "my draft $cycle"
            // The user tapped Insert in AiWriterActivity (in :chat):
            AiWriterHandoff.write(ctx, result, original, result)
            // The IME's onStartInput hands it over:
            val ic = Mockito.mock(InputConnection::class.java)
            assertTrue(AiWriterHandoff.shouldConsume(realField, true), "cycle $cycle must be consumed")
            val payload = AiWriterHandoff.consume(ctx)
            assertNotNull(payload, "cycle $cycle payload must survive to the IME")
            assertEquals(result, payload.text)
            Plugins.setPending(payload.text)
            WritingTools.rememberForUndo(payload.undoOriginal, payload.undoResult)
            // Transient failures must not lose the text (R6-3):
            assertFalse(Plugins.deliverPending(null), "cycle $cycle: a null IC keeps pending")
            val refusing = Mockito.mock(InputConnection::class.java)
            Mockito.`when`(refusing.commitText(result, 1)).thenReturn(false)
            assertFalse(Plugins.deliverPending(refusing), "cycle $cycle: a refused commit keeps pending")
            Mockito.`when`(ic.commitText(result, 1)).thenReturn(true)
            assertTrue(Plugins.deliverPending(ic), "cycle $cycle: text delivered")
            assertFalse(handoffFile(ctx).exists(), "cycle $cycle: handoff file consumed")
            // The user presses Undo:
            val undoIc = Mockito.mock(InputConnection::class.java)
            val ime = Mockito.mock(LatinIME::class.java)
            Mockito.`when`(ime.getCurrentInputConnection()).thenReturn(undoIc)
            Mockito.`when`(undoIc.getTextBeforeCursor(8000, 0)).thenReturn(original + result)
            WritingTools.undo(ime)
            Mockito.verify(undoIc).deleteSurroundingText(result.length, 0)
            Mockito.verify(undoIc).commitText(original, 1)
        }
    }

    @Test
    fun shouldConsumeGuardsNullTypeNullMicAndMissingConnection() {
        val realField = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        assertTrue(AiWriterHandoff.shouldConsume(realField, true), "real text field with a connection")
        assertFalse(AiWriterHandoff.shouldConsume(null, true), "no editor info")
        assertFalse(
            AiWriterHandoff.shouldConsume(
                EditorInfo().apply { inputType = InputType.TYPE_NULL }, true),
            "TYPE_NULL field"
        )
        assertFalse(
            AiWriterHandoff.shouldConsume(
                EditorInfo().apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    privateImeOptions = AiWriter.MIC_OPTION
                }, true),
            "the writer's own talk box must not consume the handoff"
        )
        assertFalse(AiWriterHandoff.shouldConsume(realField, false), "no input connection")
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

    @Test
    fun bothOnStartInputCallbacksDeliverThePendingHandoff() {
        val src = sourceFile("java/helium314/keyboard/latin/LatinIME.java").readText()
        assertTrue(
            methodBody(src, "private void onStartInputInternal(").contains("deliverPendingHandoff(editorInfo)"),
            "onStartInputInternal must call deliverPendingHandoff"
        )
        assertTrue(
            methodBody(src, "void onStartInputViewInternal(").contains("deliverPendingHandoff(editorInfo)"),
            "onStartInputViewInternal must call deliverPendingHandoff"
        )
    }

    /** Returns the brace-matched body of the first method whose signature contains [signature]. */
    private fun methodBody(src: String, signature: String): String {
        val start = src.indexOf(signature)
        assertTrue(start >= 0, "method not found: $signature")
        val open = src.indexOf('{', start)
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(open, i + 1)
                }
            }
            i++
        }
        throw AssertionError("unbalanced braces after $signature")
    }
}