# Prep — Decision 5: move AiWriterActivity to :chat, keep undo working

Read-only research. No source edits, no Gradle runs. Line numbers from current tree (HEAD 4fbfa61).

## 1. Where things happen (file:line)
- **Launch**: `AiWriter.kt:123` — `startActivity(Intent(context, AiWriterActivity)…NEW_TASK)` from `AiWriter.start()` (BOX mode). Manifest `AndroidManifest.xml:171` — AiWriterActivity has NO `android:process` → runs in the IME process. `ChatActivity` and `WriterService` are `:chat` (manifest :~160, :195).
- **Text-commit link**: `AiWriterActivity.kt:153-157` `insert()` → `Plugins.setPending(text)` (:155) → consumed once by `LatinIME.java:1008` `Plugins.INSTANCE.deliverPending(pluginIc)` → `Plugins.kt:171-177` `ic.commitText`, then resync via ExtractedText.
- **Undo link**: `AiWriterActivity.kt:156` `WritingTools.rememberForUndo("", text)` → `WritingTools.kt:77-78` in-memory `undoText`/`undoResult`; set at `:313`; Undo pill shown at `:401` only `if (undoText != null)`; `undo()` at `:672-685` requires `ime(context) as? LatinIME` + `currentInputConnection`, guards `before.endsWith(result)` else "Can't undo now" toast (:678), clears both fields (:683). Same `rememberForUndo` also in writer-mode paths `AiWriter.kt:244,312,330` (already IME-process).
- **Auto-mic link**: `AiWriter.kt:58,121` `autoMic`; consumed one-shot at `AiWriter.kt:137-139 takeAutoMic()` from `LatinIME.java:999`; request field sets `privateImeOptions = AiWriter.MIC_OPTION` (`AiWriterActivity.kt:65`).

## 2. Why the move breaks both links
`Plugins.pending` (`Plugins.kt:147`) and `WritingTools.undoText/undoResult` (`WritingTools.kt:77-78`) are per-process singleton in-memory fields. With `android:process=":chat"`, `AiWriterActivity.insert()` writes the **:chat copy** of `Plugins`/`WritingTools`; `LatinIME` (IME process) reads its own copies and sees nothing: (a) `deliverPending` finds null → text never committed; (b) Undo pill never appears (`undoText` null in IME process); (c) even if it did, `undo()` cannot run in :chat — `ime(context)` returns null, no InputConnection. Auto-mic is the exception: it travels via `privateImeOptions` (a constant) and `takeAutoMic` is consumed by the IME-process `AiWriter` copy, which had `autoMic=true` set before launch — that link survives the move. `PluginActionActivity` (`Plugins.kt:205 setPending`) is the same-process precedent that would break identically if moved.
Benefit: `WritingTools.remote` (`WritingTools.kt:161`) is false in :chat, so `AiWriter.write` would load the engine locally there — the same engine `WriterService` holds — removing the Messenger round-trip for streaming. **No fundamental blocker; the move is viable with a rebuilt handoff.**

## 3. Recommendation
- **First unit test (before the move)**: new `app/src/test/java/helium314/keyboard/latin/AiWriterUndoTest.kt` (Robolectric; patterns: `ChatAiUnitTest`, `PluginStoreHardeningTest`) pinning today's behaviour: after the insert() handoff, `Plugins.deliverPending(ic)` commits the written text exactly once and clears `pending`; after `WritingTools.rememberForUndo("", text)`, `undo()` restores the original and rejects with "Can't undo now" when the field no longer ends with the result. The test must still pass after the move (via the new handoff path).
- **Rebuild the link — persist, don't broadcast**:
  1. :chat side (`insert()`): write `{text, undoOriginal, undoResult, ts}` to a dedicated prefs file (e.g. `ai_writer_handoff`, MODE_PRIVATE) or a small JSON in `filesDir` — one writer, one reader, so the documented "two processes writing one file clash" does not apply.
  2. IME side: in `LatinIME.onStartInputInternal` next to `Plugins.deliverPending` (:1008), check-and-consume the handoff exactly once (read, then clear) → feed `Plugins.setPending`/`deliverPending` and `WritingTools.rememberForUndo` in the IME process.
  3. Timing is unchanged from today: the activity `finish()`es, the handoff is consumed the next time the keyboard shows — same race window the existing `deliverPending` already has.
  - Rejected alternatives: plain broadcast (delivery race with keyboard show); Messenger via `WriterService` (service may be unbound when insert() runs; more moving parts); ResultReceiver (activity lifecycle independent of IME).
- **Drop-the-move trigger**: if exactly-once consumption across process restarts proves flaky on the S24, keep the activity in the IME process (status quo) — the undo is not worth a flaky IPC.

## 4. Allowed files (build spec)
- `app/src/main/AndroidManifest.xml` (add `android:process=":chat"` to AiWriterActivity)
- `app/src/main/java/helium314/keyboard/latin/AiWriterActivity.kt` (handoff write in `insert()`)
- `app/src/main/java/helium314/keyboard/latin/WritingTools.kt` (handoff consume + `rememberForUndo` wiring) — or a new small `AiWriterHandoff.kt` helper if preferred
- `app/src/main/java/helium314/keyboard/latin/Plugins.kt` (only if the consume hook lands here)
- `app/src/main/java/helium314/keyboard/latin/LatinIME.java` (consume call next to :1008, if not inside WritingTools)
- New test: `app/src/test/java/helium314/keyboard/latin/AiWriterUndoTest.kt`
- **Expected NOT to change**: `AiWriter.kt`, `WriterService.kt`/`WriterClient`, `SlashCommands.kt`, `KeyboardMenu.kt` (verify during build; the only possible exception is persisting `AiWriter.autoMic`, which inspection says is not needed).