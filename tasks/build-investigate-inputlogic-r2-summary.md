# Build investigate-inputlogic — Round 2 summary (read-only root-cause analysis)

## What changed (files)
- NEW: `docs/quality/inputlogic-failures-analysis.md` (122 lines) in worktree O-Board-investigate-inputlogic, committed as 5bda594 on `chore/investigate-inputlogic`. Worktree status clean; only that file in the commit.
- This summary pair written to O-Board/tasks/. No source/test/gradle edits anywhere.

## Gates and results
- Read-only investigation via source + `git diff 3f8e152..HEAD` (Load: light — no Gradle/gradlew/gradle-gate.ps1): PASS.
- Failure 1 (`autospace works in URL field when starting with quotes`, InputLogicTest.kt:556): verdict **Outdated test / harness limitation** — O-Board background threads post `what=0` callbacks (CommandPlugins.kt:70 primary) that land after the harness drain; lists never cleared in `reset()`, `removeMessages`/`hasMessages` not shadowed. Minimal fix: clear lists in `reset()` + drain-until-quiescent (test-only).
- Failure 2 (`revert autocorrect on delete`, InputLogicTest.kt:652): verdict **Real bug** — `mSuppressAutoCorrectForCurrentWord` (InputLogic.java:133, set at 1361 on revert) leaks across `reset()` because `startInput` (166-188) never clears it; suppresses part-2 autocorrect at 2441 -> typed `hullo` committed. Minimal fix: clear the flag in `InputLogic.startInput` (one line).

## Tests changed and why
- None (read-only job). Both fixes are planned, not applied: one test-only harness fix, one one-line production fix.

## Uncertainties
- Failure-1 assert line: baseline cites 927 (`messages.size`), but all O-Board posts route via `sendMessageDelayed` -> the leftover should trip 928 (`delayedMessages.size`); baseline cite likely off by one. No JUnit XML (app/build empty) to confirm which assert fired.
- Robolectric pref-listener sync timing (stale-SettingsValues hypothesis) unverifiable without a Gradle run; ruled non-operative since the flag leak alone reproduces Failure 2.
- `mLastComposedWord`/`resetComposingState` interaction in part-2 DELETE not exhaustively traced; outcome (`hullo`) is identical under both remaining sub-paths.
