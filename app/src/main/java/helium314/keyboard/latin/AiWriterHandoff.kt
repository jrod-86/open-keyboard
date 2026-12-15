/*
 * Copyright (c) 2026 The meli project contributors
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Open Keyboard (Decision 5): the AI writer runs in its own `:chat` process, so its
 * result is handed to the IME through an atomic JSON file instead of a shared
 * static. The file lives in noBackupFilesDir, which resolves identically in both
 * processes. Written as .tmp then renamed, claimed-by-rename for exactly-once
 * delivery, deleted after consumption, stale payloads (> MAX_AGE_MS) discarded.
 * No user text is ever logged here.
 */
package helium314.keyboard.latin

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import org.json.JSONObject
import java.io.File

object AiWriterHandoff {
    private const val FILE_NAME = "ai_writer_handoff.json"
    const val MAX_AGE_MS = 5 * 60 * 1000L

    class Payload(val text: String, val undoOriginal: String, val undoResult: String)

    /**
     * Pure guard: should the IME pick up a handoff right now? Requires a real text field
     * (non-null [editorInfo], not [InputType.TYPE_NULL]), not the writer's own talk box
     * ([AiWriter.MIC_OPTION]), and a live input connection to type into. No side effects.
     */
    fun shouldConsume(editorInfo: EditorInfo?, hasConnection: Boolean): Boolean {
        if (editorInfo == null) return false
        if (editorInfo.inputType == InputType.TYPE_NULL) return false
        if (editorInfo.privateImeOptions == AiWriter.MIC_OPTION) return false
        return hasConnection
    }

    /**
     * Open Keyboard (R7-2): is this [InputConnection] still attached to a live editor?
     * `commitText()` is one-way async Binder IPC and returns true even on a dead editor,
     * so probe it synchronously first. A disconnected IC answers null to both queries;
     * only a null [ic] or a definite double-null answer means dead. No side effects,
     * and no user text is ever logged here.
     */
    fun isConnectionLive(ic: InputConnection?): Boolean {
        if (ic == null) return false
        return runCatching {
            ic.getExtractedText(ExtractedTextRequest(), 0) != null
                || ic.getTextBeforeCursor(1, 0) != null
        }.getOrDefault(false)
    }

    /** Open Keyboard (R7-2): non-destructive check that a handoff is waiting. */
    fun hasPending(ctx: Context): Boolean = File(ctx.noBackupFilesDir, FILE_NAME).exists()

    fun write(ctx: Context, text: String, undoOriginal: String, undoResult: String) {
        val dir = ctx.noBackupFilesDir
        val target = File(dir, FILE_NAME)
        val tmp = File(dir, FILE_NAME + ".tmp")
        val json = JSONObject()
            .put("text", text)
            .put("undoOriginal", undoOriginal)
            .put("undoResult", undoResult)
            .put("ts", System.currentTimeMillis())
        tmp.writeText(json.toString())
        if (!tmp.renameTo(target)) {
            // On some JVM test hosts rename over an existing file fails; overwrite instead.
            target.writeText(tmp.readText())
            tmp.delete()
        }
    }

    @JvmOverloads
    fun consume(ctx: Context, nowMs: Long = System.currentTimeMillis()): Payload? {
        val dir = ctx.noBackupFilesDir
        val target = File(dir, FILE_NAME)
        if (!target.exists()) return null
        // Claim by renaming to a unique file: concurrent consumers race on the
        // rename and only one wins, so the payload is delivered at most once.
        val claim = File(dir, FILE_NAME + ".claiming-" + System.nanoTime())
        if (!target.renameTo(claim)) return null
        try {
            val json = JSONObject(claim.readText())
            if (!json.has("text") || !json.has("ts")) return null
            if (nowMs - json.getLong("ts") > MAX_AGE_MS) return null
            return Payload(
                json.getString("text"),
                json.optString("undoOriginal", ""),
                json.optString("undoResult", ""),
            )
        } catch (e: Exception) {
            return null // corrupt or stale payload: discard safely
        } finally {
            claim.delete()
        }
    }
}