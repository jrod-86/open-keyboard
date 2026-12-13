# Build prep — App 6 (Stickers, GIFs & Image Maker) light prep

Date: 2026-12-13 · Branch: `jrod-86/O-Board` · Mode: LIGHT, READ-ONLY investigation.

## What changed (files)
- `tasks/prep-app6-stickers-image-summary.md` (NEW, 102 lines) — Job 6b test plan (17 concrete
  unit-test cases for `SafePrompt`, `ImageShapes`, `StickerPacks.importZips`, WhatsApp path guards,
  Klipy redirect/size helpers) + Job 6c hardening drafts with verified `file:line` cites.
- No source files modified. No Gradle run. No commits besides the two task files.

## Gates
- This job ran **no Gradle gates** (light prep, read-only by instruction).
  - Compile/lint/tests: not run — nothing to compile (docs only).
  - Deliverable line-count check: summary is 102 lines (< 120 limit) — verified via file write.
- Implementer gates for the follow-up jobs (from `.goosehints`):
  `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac`, `:app:compileDebugUnitTestKotlin`,
  `:app:lintDebug`, targeted `:app:testDebugUnitTest --tests "helium314.keyboard.media.MediaUnitTest"`,
  then `testRunTestsUnitTest` / `assembleDebug` before finishing the real work.

## Tests changed and why
- None changed. New `MediaUnitTest.kt` planned (17 cases) to complement the only existing media test
  (`StickerSharePolicyTest`, 6 tests) — the audit found zip-handling and version-mismatch bugs in
  untested code, so safety-net tests are the priority (audit §3.6, rec #7).

## Unsure / flags for the implementer
1. WhatsApp `image_data_version` semantics: changing staged `meta.json "version"` from "2" to
   `PACK_VERSION` ("3") also changes what WhatsApp is told (`WhatsAppStickerProvider.kt:131`).
   Spec-wise it is an opaque int, but **needs a real-WhatsApp phone test**; zero-risk alternative is
   setting `PACK_VERSION = "2"` instead.
2. Robolectric PNG decoding: prefer GIF/WebP fixtures for `importZips` tests; verify any PNG test
   under Robolectric 4.16 native graphics.
3. `Klipy.download` 50 MB cap assumed safe for all current callers (catalog.json, pack zips, icons);
   store-pack zips have no checksums today (separate audit follow-up, rec #1).
4. Test classpath has no MockWebServer — plan extracts pure helpers instead of adding a dependency.