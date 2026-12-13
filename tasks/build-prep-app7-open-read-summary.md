# Build prep report — App 7 (Open Read) light prep

**Job type:** LIGHT, read-only investigation + planning. No source edits, no Gradle, per task spec.

## What changed (files)
- `tasks/prep-app7-open-read-summary.md` (new, 98 lines) — Job 7b test plan (18 concrete unit-test
  cases for `BookReaderStore`, 7× `private → internal` visibility changes listed with exact lines)
  and Job 7c hardening drafts (zip-bomb caps, URL import limits, XXE regression test, path-traversal
  confirmation, PDF RAM caveat, download-cancellation + engine-release gaps, service skim).
- `tasks/build-prep-app7-open-read-summary.md` (this file).

## Gates
- N/A — read-only job; no compile/lint/test gates run (no Gradle invoked, per instructions).
- Files read: `docs/quality/open-read-map.md` (all 271 lines), `tts/BookReaderStore.kt` (full),
  `tts/ReaderPlaybackService.kt` (full), `convert/Readers.kt:33–52` (cap model), test infra
  (`app/build.gradle.kts:179–185`, `robolectric.properties` sdk=36, `PronounceTest.kt` style).

## Tests changed
- None. No existing test touched. Planned new file (future slice): `BookReaderStoreTest.kt`.

## Unsure about / follow-ups
- Whether `importUrl` scheme-normalisation should be extracted into an internal helper for testing
  (optional refactor flagged, not required).
- Cap values (64 MB per zip entry / 300 MB total books / 15 MB URL body) are suggestions aligned
  with `convert/Readers.kt`'s 600 MB model; Jarrod should confirm.
- XXE "PASS" is a library-behaviour claim (jsoup 1.21.2), not test-proven — regression test proposed.
- Committed on branch `jrod-86/O-Board` (matches prior App 4/5/6 prep commits on this branch).