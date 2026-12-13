# Build — Part 2 Refactor Prep (Apps 5 to 9)

## What changed
- `tasks/prep-refactor-apps-5-to-9-summary.md` (new, 50 lines) — Part 2 refactor plan: one focused zero-behaviour-change job per app (Apps 5–9), Round 4 format, plus a Rejected section.
- `tasks/build-prep-refactor-apps-5-to-9-summary.md` (new) — this file.
- No source code edited. Committed ONLY these two docs on branch `jrod-86/O-Board`; the pile of other untracked tasks/* files and the `.gitignore` change were deliberately left out of the commit.

## Gates (read-only job — Gradle NOT run, by design)
- `:app:compileDebugKotlin` / `compileDebugJavaWithJavac` / `compileDebugUnitTestKotlin`: NOT run — no source edits.
- `:app:lintDebug`: NOT run — no source edits.
- Unit tests (`testDebugUnitTest` / `testRunTestsUnitTest`): NOT run — guards were identified by reading test sources and grepping test names.
- `assembleDebug`: NOT run.
- Verification actually performed instead: direct line-numbered reads of every App 5–9 target file (KokoroTts, ZonosTts, VoiceClone, BookReaderStore, Media, WhatsAppStickerProvider, StickerStoreActivity, PaddleOcr, ScanTextActivity, WritingTools, Readers, Podcasts, Audiobooks, SongFixer, Extras311b, Extras311d, MusicService, WavesHttp) + test-class greps (TtsHardeningTest, TtsUnitTest, VoiceHardeningTest, BookReaderStore(Hardening)Test, Media(Hardening)UnitTest, StickerSharePolicyTest, ChatAi(Hardening)UnitTest, OpenWaves(Hardening)UnitTest). Final re-confirmation pass re-verified all cited line numbers via findstr before writing.

## Tests changed
- None. Read-only planning job; existing test classes are only cited as guards for the proposed jobs.

## Unsure about
- App 6: the `writeAtomically` helper can only be guarded at suite level — `sendPackSticker`/`prefetchAlts` need an InputMethodService and have no direct unit tests. The two distinct temp suffixes (`.part`+threadId vs `.pre`) must be preserved exactly.
- App 9: `stripHtml`/`parseDurationMs`/`formatPodTime`/`formatBookTime` are private with no direct tests (confirmed by grep); the plan flags optional internal-visibility + direct assertions as part of the job.
- Stale inventory LOC was corrected by direct reads (Readers.kt 1066 not 994; BookReaderStore.kt 735 not 685; Media.kt 535 not 479; etc.) — future jobs should trust file reads over the inventory.
- Several audit-era findings were stale and are marked as such in the plan (Extras311d DJ log, WhatsAppStickerProvider path guard, StickerStore iconCache, BookReaderStore parseDocx/Epub sharing, Job 9c WavesHttp consolidation).