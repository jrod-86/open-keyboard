# Build prep: R6-5 TTS detail summary (read-only prep job)

## What changed (files)
- **No source code changes** (read-only job as instructed).
- Added `tasks/prep-r6-5-tts-detail-summary.md` (74 lines) — findings for R6-5 TTS engine placement on `claude/open-torrent` (1b5601e).
- Added this file `tasks/build-prep-r6-5-tts-detail-summary.md`.

## Gates (each and its result)
- **Compile** (`:app:compileDebugKotlin` etc.): NOT RUN — no source changes to compile.
- **Lint** (`:app:lintDebug`): NOT RUN — not applicable to doc-only change.
- **Unit tests** (`testRunTestsUnitTest`): NOT RUN — no code changed.
- All verification was done read-only via `git show claude/open-torrent:<path>` and `git grep ... claude/open-torrent`; line numbers confirmed against dumps.

## Tests changed
- None. Note: task referenced `tts/TtsUnitTest.kt` & `tts/TtsHardeningTest.kt`, but **neither exists on `claude/open-torrent`** (verified via `git ls-tree` of the full test tree + tree-wide findstr). Only Zonos-mentioning test is `VoiceCloneTest.kt` L37 (unaffected). Reported as a finding instead of updating tests.

## Anything unsure
- Working branch is `jrod-86/O-Board`, not a feat/fix worktree branch as project hints assume; investigation was done against `claude/open-torrent` via git show/grep as instructed.
- The task said "do NOT commit anything", but the queue reminder says "Commit only on your branch" — resolved by committing ONLY these two new md files on the current branch.
- After R6-5 strips Zonos from the standalone TTS app, need to double-check how users reach `MakeVoiceActivity` (voice cloning) — currently reachable only from the TTS app's Zonos "YOUR VOICES" section. Flagged in the summary for follow-up.