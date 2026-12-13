# Build summary — prep-app4-voice (Light prep, Job 4b/4c drafts)

**Date:** 2026-12-13 · **Branch:** `jrod-86/O-Board` · **Type:** read-only investigation + planning docs.

## What changed (files)
- `tasks/prep-app4-voice-summary.md` (new, 120 lines) — the deliverable:
  - **Job 4b:** testable surfaces in `VoiceCommands` (`action`/`edit`/`endsWithSend`/`withoutSend`/
    `punctuate`), `VoiceSpelling.apply`, `VoiceModel.url`, `VoicePrefs` defaults; minimal visibility
    changes (`VoiceSetupActivity.kt:282 download` → internal, `VoiceInputController.kt:257 writeWav`
    → internal; both optional — everything else is already public); 18 concrete test cases.
  - **Job 4c:** redirect HTTPS enforcement at `VoiceSetupActivity.kt:299-301`; 1.5 GB per-file size
    cap in the read loop `:305-320`; SHA-256 kept optional/pluggable because `VoiceModels.kt` has no
    hashes and `resolve/main` URLs are not commit-pinned (no fake hashes invented); mic-error
    busy-spin fix at `VoiceInputController.kt:360-361` (break after N consecutive negative reads);
    incognito gate for "keep recording" at `:327` (covers `:366-367` capture and `:433` write),
    using `Settings.getValues().mIncognitoModeEnabled` per `GestureDataGathering.kt:176` pattern.

## Gates
- No Gradle run, no source edits, no commits of app code (light prep spec) — nothing to gate.
- All `file:line` citations re-verified by reading the files on this tree.

## Tests changed
- None (planning only). Key testability finding: `Plugins.isOn` returns true for built-in ids when
  uninitialized (`Plugins.kt:66-70`), so `VoiceCommands` tests need no Android mocking.

## Unsure / follow-ups
- Whether Job 4b wants the two optional `internal` visibility changes (only needed to test
  `download()` and `writeWav` directly; rest is public).
- Exact N for the mic-error break threshold (suggested 10 consecutive negative reads ≈ 1 s).
- SHA-256 pinning needs real download measurement + commit-pinned URLs first (documented, not done).