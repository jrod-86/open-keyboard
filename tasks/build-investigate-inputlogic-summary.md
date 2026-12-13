# Job 0d — investigate-inputlogic summary (read-only root-cause analysis)

## What changed (files)
- NEW + committed on `chore/investigate-inputlogic` (5bda594): `docs/quality/inputlogic-failures-analysis.md` (worktree O-Board-investigate-inputlogic). Only file touched in the worktree; `git status` clean after commit.
- No source, test, or gradle edits (Load: light respected — no Gradle/gradlew/gradle-gate run).

## Findings (2 failing InputLogicTest tests)
1. `autospace works in URL field when starting with quotes` (InputLogicTest.kt:556) — verdict: **Outdated test / harness limitation**. O-Board background threads (CommandPlugins.kt:70 primary; also McpServers/WritingTools/ClipboardHistoryManager/AutoBackup) post `what=0` callbacks to the main Handler after the harness's single-threaded drain; the shared message lists are never cleared in `reset()` and `removeMessages`/`hasMessages` are not shadowed. Fix: clear lists in `reset()` + drain-until-quiescent in `handleMessages()` (test-only).
2. `revert autocorrect on delete` (InputLogicTest.kt:652) — verdict: **Real bug (O-Board regression)**. `mSuppressAutoCorrectForCurrentWord` (InputLogic.java:133) set by part-1's revert (1361) is never cleared by `InputLogic.startInput` (166-188) nor reachable via test paths; it suppresses part-2 autocorrect at 2441, committing typed `hullo` instead of `hello`. Fix: one line — clear the flag in `InputLogic.startInput`.

## Gates and results
- Source + `git diff 3f8e152..HEAD` analysis: DONE (targeted findstr/ReadAllLines; diffs for LatinIME.java/InputLogic.java/SettingsValues.java/Settings.java/DeviceProtectedUtils.java).
- Gradle/assembleDebug: NOT run (per Round-2 rules). No JUnit XML artifacts existed (app/build empty), so failure lines reasoned from source.
- Doc commit on chore/investigate-inputlogic: clean, single file (5bda594).

## Tests changed and why
- None. Read-only job; both failures are documented with verdicts and minimal fix plans in the analysis doc.

## Uncertainties
- Baseline cites the Failure-1 assert at line 927 (`messages.size`); all O-Board posts route via `sendMessageDelayed` -> `delayedMessages`, so the failing assert is expected at 928. Baseline cite likely off by one; both are inside `handleMessages()` and the race explanation covers either.
- Whether Robolectric notifies the SharedPreferences listener synchronously (mechanism for stale SettingsValues) could not be confirmed without running; ruled non-operative because the flag leak alone reproduces the failure.
