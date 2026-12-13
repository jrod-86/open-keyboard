# Build Summary — Prep App 5 (TTS & DJ Announcer), light read-only

## What changed
- `tasks/prep-app5-tts-summary.md` (NEW) — the deliverable: Job 5b safety-net unit-test
  plan (18 cases for `TtsUnitTest.kt`, minimal `private -> internal` visibility changes)
  and Job 5c security/privacy hardening drafts (exact file:line), both verified against
  the current tree.
- `tasks/build-prep-app5-tts-summary.md` (NEW) — this file.
- No source files modified.

## Gates
- **Gradle compile / lint / unit tests:** NOT RUN — light read-only prep per instructions
  (no code changes, so nothing to compile).
- **Investigation-only gates:** no edits under `app/`, no Gradle, no push (per .goosehints).
- All cited `file:line` references verified by direct read of the tree
  (`KokoroTts.kt`, `ZonosTts.kt`, `VoiceClone.kt`, `Pronounce.kt`, `Extras311d.kt:530–590`,
  `docs/quality/tts-map.md`, `PronounceTest.kt`, `VoiceCloneTest.kt`).

## Tests changed
- None. Existing `PronounceTest` and `VoiceCloneTest` were read only, to ensure the
  proposed 18 new cases complement rather than duplicate them.

## Key findings carried into the deliverable
- DJ log leaks spoken sentence at `music/Extras311d.kt:558` → log length/mode/timing only.
- Redirect `Location` accepted on any scheme at `KokoroTts.kt:106` and `ZonosTts.kt:93`;
  `VoiceClone.kt:75-77` uses default auto-redirect following (no scheme control).
- Download size caps already present everywhere (KokoroTts.kt:126, ZonosTts.kt:115,
  VoiceClone.kt:99 + :107) — "add caps if missing" resolves to optional early-abort hardening.
- `Pronounce.prepare()` is public end-to-end; no visibility change needed for most tests.
  ZonosTts `split()` is the best pure test target once made internal.

## Unsure about / follow-ups
- Exact expected assertion strings (money/date/ordinal expansions) need validation when
  `TtsUnitTest.kt` is actually written — they are drafts, not final.
- VoiceClone redirect handling: option (a) manual validated loop vs (b) scheme-validate
  after default following is a design decision for the Job 5c implementer.
- Zonos Range-resume interaction (:91-96) must be preserved when the redirect check lands.