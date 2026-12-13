# Build-prep summary — Decision 5 prep (AiWriter → :chat undo map)

## What changed
- Added `tasks/prep-d5-aiwriter-undo-summary.md` (read-only research deliverable, <60 lines).
- Added this file `tasks/build-prep-d5-aiwriter-undo-summary.md`.
- No source code edits; no manifest or Gradle file changes.

## Gates and results
| Gate | Result |
|---|---|
| `:app:compileDebugKotlin` / `compileDebugJavaWithJavac` / `compileDebugUnitTestKotlin` | NOT RUN — read-only job, no Gradle per instructions |
| `:app:lintDebug` | NOT RUN (same reason) |
| `testRunTestsUnitTest` | NOT RUN (same reason) |
| `assembleDebug` | NOT RUN (same reason) |
No code changed, so no gate can regress here; these gates apply to the future build job.

## Tests changed
- None. Only a NEW test is recommended for the future build job: `AiWriterUndoTest.kt` (see prep summary §3) to pin undo/commit behaviour before the process move.

## Unsure about
1. Which SharedPreferences file `prefs()` resolves to; a dedicated handoff file is recommended to avoid the documented "two processes writing one file clash".
2. PluginActionActivity flow: stays in the IME process, so unaffected — confirmed by inspection only, not by test.
3. Exactly-once consumption semantics across process restarts: the handoff file must be cleared on consume; the race window between `insert()` and the next keyboard show needs on-device S24 verification.
4. All cited line numbers are from HEAD 4fbfa61; re-verify before any edit.

Committed on branch `jrod-86/O-Board` only (no push, no branch switch).