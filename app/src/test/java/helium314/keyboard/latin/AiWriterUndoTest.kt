package helium314.keyboard.latin

import android.app.Application
import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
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
        // R7-2: a live connection must answer the liveness probe, otherwise deliverPending
        // refuses at the probe before it ever reaches commitText.
        Mockito.`when`(ic.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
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
        // R7-2: both connections must pass the liveness probe, so the refused-commit path
        // (not a dead-connection refusal) is what gets exercised.
        Mockito.`when`(good.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
        Mockito.`when`(refusing.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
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
            // R7-2: live-connection stubs so deliverPending reaches commitText.
            Mockito.`when`(refusing.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
                .thenReturn(ExtractedText())
            Mockito.`when`(refusing.commitText(result, 1)).thenReturn(false)
            assertFalse(Plugins.deliverPending(refusing), "cycle $cycle: a refused commit keeps pending")
            Mockito.`when`(ic.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
                .thenReturn(ExtractedText())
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
    fun isConnectionLiveProbesBothQueriesAndNeverCrashes() {
        assertFalse(AiWriterHandoff.isConnectionLive(null), "null connection is not live")
        val dead = Mockito.mock(InputConnection::class.java)
        // Mockito's default answers are null for both queries: a disconnected IC.
        assertFalse(AiWriterHandoff.isConnectionLive(dead), "both queries null: disconnected")
        val extractedLive = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(extractedLive.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
        assertTrue(AiWriterHandoff.isConnectionLive(extractedLive), "extracted text answers: live")
        val cursorLive = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(cursorLive.getTextBeforeCursor(1, 0)).thenReturn("")
        assertTrue(AiWriterHandoff.isConnectionLive(cursorLive), "before-cursor answers: live")
        val crashing = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(crashing.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenThrow(RuntimeException("dead binder"))
        Mockito.`when`(crashing.getTextBeforeCursor(1, 0)).thenThrow(RuntimeException("dead binder"))
        assertFalse(AiWriterHandoff.isConnectionLive(crashing), "a crashing probe is not live")
    }

    @Test
    fun disconnectedIcDefersHandoffAndPendingUntilLiveIcArrives() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        handoffFile(ctx).delete()
        // Simulate the :chat process having written the writer's answer to the handoff file:
        AiWriterHandoff.write(ctx, "messenger answer", "", "messenger answer")
        assertTrue(AiWriterHandoff.hasPending(ctx), "the written handoff must be reported")
        val realField = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        // Messenger fires a transient onStartInput with a disconnected IC right after
        // AiWriterActivity.finish(), then reconnects ~90 ms later.
        val deadIc = Mockito.mock(InputConnection::class.java) // both liveness probes answer null
        assertFalse(AiWriterHandoff.isConnectionLive(deadIc), "the transient IC must probe as dead")
        assertFalse(
            AiWriterHandoff.shouldConsume(realField, AiWriterHandoff.isConnectionLive(deadIc)),
            "a dead connection must not consume the handoff"
        )
        assertTrue(AiWriterHandoff.hasPending(ctx), "the handoff file must still be there")
        Plugins.setPending("messenger answer")
        assertFalse(Plugins.deliverPending(deadIc), "a dead connection must refuse the commit")
        Mockito.verify(deadIc, Mockito.never()).commitText(Mockito.anyString(), Mockito.anyInt())
        assertTrue(Plugins.hasPending(), "pending text must survive the dead connection")
        assertTrue(handoffFile(ctx).exists(), "the handoff file must not be consumed on a dead IC")
        // The real InputConnection arrives ~90 ms later:
        val liveIc = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(liveIc.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
        Mockito.`when`(liveIc.commitText("messenger answer", 1)).thenReturn(true)
        assertTrue(AiWriterHandoff.isConnectionLive(liveIc), "the reconnected IC probes as live")
        assertTrue(
            AiWriterHandoff.shouldConsume(realField, AiWriterHandoff.isConnectionLive(liveIc)),
            "a live connection must consume the handoff"
        )
        val payload = AiWriterHandoff.consume(ctx)
        assertNotNull(payload, "the payload must survive until the real connection arrives")
        Plugins.setPending(payload.text)
        assertTrue(Plugins.deliverPending(liveIc), "the text must be delivered on the live connection")
        Mockito.verify(liveIc).commitText("messenger answer", 1)
        assertFalse(Plugins.hasPending(), "pending cleared after delivery")
        assertFalse(handoffFile(ctx).exists(), "handoff file gone after consumption")
    }

    @Test
    fun hasPendingIsNonDestructive() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        handoffFile(ctx).delete()
        assertFalse(AiWriterHandoff.hasPending(ctx), "no handoff yet")
        assertFalse(Plugins.hasPending(), "no pending text yet")
        AiWriterHandoff.write(ctx, "kept for later", "", "kept for later")
        assertTrue(AiWriterHandoff.hasPending(ctx), "written handoff must be pending")
        Plugins.setPending("kept for later")
        assertTrue(Plugins.hasPending(), "pending text must be reported")
        // Repeated checks must not consume anything:
        assertTrue(AiWriterHandoff.hasPending(ctx), "hasPending must not consume the file")
        assertTrue(Plugins.hasPending(), "hasPending must not clear pending")
        val payload = AiWriterHandoff.consume(ctx)
        assertEquals("kept for later", payload?.text)
        val liveIc = Mockito.mock(InputConnection::class.java)
        Mockito.`when`(liveIc.getExtractedText(Mockito.any(ExtractedTextRequest::class.java), Mockito.anyInt()))
            .thenReturn(ExtractedText())
        Mockito.`when`(liveIc.commitText("kept for later", 1)).thenReturn(true)
        assertTrue(Plugins.deliverPending(liveIc), "deliver the leftover pending text (keeps isolation)")
        assertFalse(Plugins.hasPending(), "pending cleared at the end of the test")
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