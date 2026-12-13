# Unit Test Baseline — O-Board (Job 0a)

**Date:** 2026-12-13 · **Branch:** `chore/test-baseline` · **Worktree:** `O-Board-test-baseline`
**Baseline:** HEAD `28ca7f9` (merge PR #19), HeliBoard import `3f8e152`
**Scope:** all 26 test classes under `app/src/test/java/`, run individually on Windows.

## Methodology

- Each class run separately: `gradlew.bat testDebugUnitTest --tests <FQCN> --no-daemon` from the worktree root, with `JAVA_HOME=C:\AI\tools\android-dev\jdk-21`.
- 90-second wall-clock timeout per class (kill process tree on expiry → HANG). `testDebugUnitTest` was **never** run without `--tests`.
- Results parsed from JUnit XML (`app/build/test-results/testDebugUnitTest/TEST-<FQCN>.xml`) plus the Gradle console log. Robolectric SDK 36 (`robolectric.properties`); android-all jars already cached locally (no downloads).
- A one-time warmup compiled main+test sources (`:app:compileDebugUnitTestKotlin`); every class run after that took 20–50 s wall (single-use daemon fork overhead ~15–35 s + actual test time).
- One temporary probe test (deleted before commit) verified Robolectric asset-listing behaviour — see "Root cause A" below.

**Totals: 26/26 classes recorded · 219 tests · 198 passed · 20 failed · 1 skipped · 0 HANG.**
7 classes FAIL, 19 classes PASS.

## Summary table

| # | Test class (FQCN) | File | Tests | Passed | Failed | Skipped | Wall time | Status |
|---|---|---|---|---|---|---|---|---|
| 1 | helium314.keyboard.CharacterIteratorTest | CharacterIteratorTest.kt | 4 | 2 | 2 | 0 | 40.2 s | **FAIL** |
| 2 | helium314.keyboard.InputTest | InputTest.kt | 6 | 0 | 6 | 0 | 39.7 s | **FAIL** |
| 3 | helium314.keyboard.ParserTest | KeyboardParserTest.kt | 46 | 42 | 4 | 0 | 39.7 s | **FAIL** |
| 4 | helium314.keyboard.KeySpecParserTest | KeySpecParserTest.kt | 2 | 2 | 0 | 0 | 22.9 s | PASS |
| 5 | helium314.keyboard.LayoutTest | LayoutTest.kt | 1 | 1 | 0 | 0 | 23.2 s | PASS |
| 6 | helium314.keyboard.PronounceTest | PronounceTest.kt | 1 | 1 | 0 | 0 | 23.6 s | PASS¹ |
| 7 | helium314.keyboard.SaveGestureDataTest | SaveGestureDataTest.kt | 3 | 3 | 0 | 0 | 33.5 s | PASS |
| 8 | helium314.keyboard.SpellCheckerTest | SpellCheckerTest.kt | 2 | 2 | 0 | 0 | 32.6 s | PASS |
| 9 | helium314.keyboard.SubtypeTest | SubtypeTest.kt | 2 | 2 | 0 | 0 | 33.5 s | PASS |
| 10 | helium314.keyboard.VoiceCloneTest | VoiceCloneTest.kt | 3 | 3 | 0 | 0 | 23.4 s | PASS¹ |
| 11 | helium314.keyboard.WordIteratorTest | WordIteratorTest.kt | 6 | 6 | 0 | 0 | 32.6 s | PASS |
| 12 | helium314.keyboard.XLinkTest | XLinkTest.kt | 5 | 2 | 3 | 0 | 43.5 s | **FAIL** |
| 13 | helium314.keyboard.latin.DictionaryTest | latin/DictionaryTest.kt | 4 | 4 | 0 | 0 | 32.4 s | PASS |
| 14 | helium314.keyboard.latin.InputLogicTest | latin/InputLogicTest.kt | 64 | 61 | 3 | 0 | 50.3 s | **FAIL** |
| 15 | helium314.keyboard.latin.LocaleUtilsTest | latin/LocaleUtilsTest.kt | 1 | 1 | 0 | 0 | 22.7 s | PASS |
| 16 | helium314.keyboard.latin.ScriptUtilsTest | latin/ScriptUtilsTest.kt | 1 | 1 | 0 | 0 | 23.1 s | PASS |
| 17 | helium314.keyboard.latin.StringUtilsTest | latin/StringUtilsTest.kt | 17 | 16 | 1 | 0 | 33.5 s | **FAIL** |
| 18 | helium314.keyboard.latin.SuggestTest | latin/SuggestTest.kt | 29 | 29 | 0 | 0 | 38.3 s | PASS |
| 19 | helium314.keyboard.media.StickerSharePolicyTest | media/StickerSharePolicyTest.kt | 6 | 6 | 0 | 0 | 22.7 s | PASS |
| 20 | helium314.keyboard.music.ChromaprintTest | music/ChromaprintTest.kt | 2 | 2 | 0 | 0 | 23.7 s | PASS |
| 21 | helium314.keyboard.music.LoudnessTest | music/LoudnessTest.kt | 2 | 1 | 1 | 0 | 23.6 s | **FAIL** |
| 22 | helium314.keyboard.music.PlaylistImportTest | music/PlaylistImportTest.kt | 6 | 6 | 0 | 0 | 23.4 s | PASS |
| 23 | helium314.keyboard.music.PopularityTest | music/PopularityTest.kt | 2 | 2 | 0 | 0 | 23.0 s | PASS |
| 24 | helium314.keyboard.music.StemsTest | music/StemsTest.kt | 2 | 2 | 0 | 0 | 23.9 s | PASS |
| 25 | helium314.keyboard.music.TagWriterTest | music/TagWriterTest.kt | 1 | 1 | 0 | 0 | 23.7 s | PASS² |
| 26 | helium314.keyboard.tools.BuildEmojiDictTest | tools/BuildEmojiDictTest.kt | 1 | 0 | 0 | 1 | 31.5 s | PASS³ |

¹ Passes via fallback paths: PronounceTest's lexicon (`/home/user/dl/hf/lexicon-us-en.txt`) is absent so it uses a hardcoded word set; VoiceCloneTest's engine paths (`/home/user/...`) are absent so `npyRoundTrip` returns early.
² TagWriterTest returns early unless the `TAG_SAMPLES` env var is set — vacuous pass.
³ BuildEmojiDictTest is `Assume.assumeTrue(false)`-skipped unless the `EMOJI_COMBINED` env var is set.

Note: `KeyboardParserTest.kt` declares `class ParserTest` (KeyboardParserTest.kt:47); `Shadows.kt` is a helper file, not a test class. 26 test classes in total.

## HANG results

**No class HUNG.** All 26 completed within the 90 s limit. Contrary to the job spec's warning,
`ParserTest` (KeyboardParserTest.kt) did **not** hang when run individually with `--tests` — it
finished in 39.7 s (46 tests, 4 failed). The hang presumably only occurs in the full unfiltered
`testDebugUnitTest` run; per the spec, that run was never executed here.

## Failure triage

Categories: **Real bug** / **Outdated test** / **Expected failure** (test-only issue) / **Needs investigation**.

### Root cause A (shared): Windows `File.separator` in asset paths under Robolectric

`LayoutType.folder` is built with `File.separator` (LayoutType.kt:25):
`val LayoutType.folder get() = "layouts${File.separator}${name.lowercase()}"` → on Windows
`layouts\main`. `LayoutUtils.getContent` then calls `context.assets.list(layoutType.folder)`
(LayoutUtils.kt:32) and `layouts.first { it.startsWith(layoutType.default) }` (LayoutUtils.kt:36).

A probe test run under Robolectric on this machine proved:
`assets.list("layouts\main")` → **0 entries** (empty array), while `assets.list("layouts/main")` → **82 entries**.
So on Windows the fallback lookup throws `NoSuchElementException: Array contains no element matching the predicate.`
On Android devices and on Linux/macOS CI the separator is `/`, so this does not occur there —
it is a **test-environment (Robolectric-on-Windows) issue, not an app bug**. All parser code is
unchanged since the HeliBoard import (`git log 3f8e152..HEAD` shows no changes to
`keyboard_parser/`, `LayoutUtils.kt`, `LayoutType.kt`, or `KeyboardParserTest.kt`).
(The JVM stack traces report `LayoutUtils.kt:85`, but the file is 62 lines — stale/inlined debug info;
the real throw site is LayoutUtils.kt:36.)

### helium314.keyboard.ParserTest — 4 failures (KeyboardParserTest.kt)

All four are exactly the tests that load layouts **from assets** (the other 42 parse JSON strings
inline and pass). Identical exception in all four:
`java.util.NoSuchElementException: Array contains no element matching the predicate.`
trace: LayoutUtils.getContent → LayoutParser.getLayoutFileContent (LayoutParser.kt:109) →
createCacheLambda (80) → parseLayout (43) → KeyboardParser.parseLayout (63). Root cause A.

| Method | File:line | Triage | Reason |
|---|---|---|---|
| `canLoadKeyboard` | KeyboardParserTest.kt:449 | Expected failure (test-only) | Loads `qwerty` from assets; empty `assets.list("layouts\main")` on Windows (root cause A). Passes on Linux/macOS/Android. |
| `dvorak has 4 rows` | KeyboardParserTest.kt:456 | Expected failure (test-only) | Loads `dvorak` from assets; same root cause A. |
| `de_DE has extra keys` | KeyboardParserTest.kt:463 | Expected failure (test-only) | Loads `qwertz+` (GERMANY) from assets; same root cause A. |
| `popup key count does not depend on shift for (for simple layout)` | KeyboardParserTest.kt:476 | Expected failure (test-only) | Loads `qwerty` twice from assets; same root cause A. |

### helium314.keyboard.InputTest — 6 failures (all tests)

`keyboardSwitcher.reloadMainKeyboard()` (InputTest.kt init block) parses the main layout from
assets → same root cause A → the keyboard never materialises → `keyboardSwitcher.keyboard` is null.

| Method | File:line | Triage | Reason |
|---|---|---|---|
| `pressShift` | InputTest.kt:37 | Expected failure (test-only) | `expected:<ALPHABET> but was:<null>` — keyboard is null because main-layout asset load returned nothing (root cause A). |
| `keyInput` | InputTest.kt:43 → touchKey InputTest.kt:89 | Expected failure (test-only) | NPE at `val kb = keyboardSwitcher.keyboard!!` (InputTest.kt:89) — same null keyboard (root cause A). |
| `holdShift` | InputTest.kt:49 → 89 | Expected failure (test-only) | Same NPE, same cause. |
| `slidingInput` | InputTest.kt:56 → 89 | Expected failure (test-only) | Same NPE, same cause. |
| `endCapsLockWithShift` | InputTest.kt:65 → 89 | Expected failure (test-only) | Same NPE, same cause. |
| `slidingInputFromCapsLock` | InputTest.kt:76 → 89 | Expected failure (test-only) | Same NPE, same cause. |

### helium314.keyboard.CharacterIteratorTest — 2 failures

| Method | File:line | Message | Triage | Reason |
|---|---|---|---|---|
| `lastGraphemeFails` | CharacterIteratorTest.kt:173 (assert :175) | `java.lang.AssertionError: expected:<2> but was:<4>` | Expected failure | Name ends in "Fails"; documents a known limitation — an emoji skin-tone sequence is 2 code points but the grapheme iterator treats it as one 4-char cluster. |
| `firstGraphemeFails` | CharacterIteratorTest.kt:178 (assert :180) | `ComparisonFailure: expected:<??[]> but was:<??[??]>` (emoji ZWJ sequence vs 2 chars) | Expected failure | Same known grapheme-clustering limitation, first-grapheme direction. |

### helium314.keyboard.XLinkTest — 3 failures (network/doc link tests)

| Method | File:line | Message | Triage | Reason |
|---|---|---|---|---|
| `knownDictionaries` | XLinkTest.kt:19 (split at :24) | `IndexOutOfBoundsException: Index: 1, Size: 1` | Outdated test | First line of `app/src/main/assets/dictionaries_in_dict_repo.txt` is `addon_ml_zz__experimental` (no comma), so `line.split(",")[1]` throws. The file is unchanged since the import commit — the test's `type,locale` parsing assumption is outdated (upstream normally skips it: `if (BuildConfig.BUILD_TYPE == "runTests") return`). |
| `readmeLinks` | XLinkTest.kt:36 (checkLink call :42, URL :74) | `MalformedURLException: no protocol: HELIBOARD_README.md` | Outdated test | The link regex matches any word containing "heli" ending in `.md`; O-Board's README.md:70 mentions the **local** file `` `HELIBOARD_README.md` ``, which is not a URL. Test assumes the upstream HeliBoard README (URLs only). |
| `layoutsLinks` | XLinkTest.kt:46 (checkLink :71-74) | `AssertionError: expected:<200> but was:<404>` | Outdated test | The link regex truncates `https://roccobot.github.io/HeliBoard-RLM/` at the hyphen and checks `https://roccobot.github.io/HeliBoard`, which returns 404 (verified via HEAD request; even the full `HeliBoard-RLM/` URL currently 404s — the Roccobot site appears moved/dead). `layouts.md` and the test are unchanged since import, so the doc link is simply stale. |

### helium314.keyboard.latin.InputLogicTest — 3 failures

| Method | File:line | Message | Triage | Reason |
|---|---|---|---|---|
| `autospace works in URL field when starting with quotes` | InputLogicTest.kt:556; assert inside `handleMessages()` InputLogicTest.kt:927 | `AssertionError: expected:<0> but was:<1>` | Needs investigation | One leftover message (not `MSG_UPDATE_SUGGESTION_STRIP`) remains after typing `"` → picking a suggestion → typing `i` in a URI field; the autospace/URL-detection message flow differs from what the test harness expects. |
| `insertLetterIntoWordHangulFails` | InputLogicTest.kt (name) | `ComparisonFailure: expected:<[Hangul chars]> but was:<[]>` | Expected failure | Name ends in "Fails"; documents a known Hangul letter-insertion limitation. |
| `revert autocorrect on delete` | InputLogicTest.kt:652 | `ComparisonFailure: expected:<h[e]llo> but was:<h[u]llo>` | Needs investigation | With `PREF_BACKSPACE_REVERTS_AUTOCORRECT=false`, backspace still reverted the autocorrect ("hullo" instead of "hello"). `SettingsValues` caches the pref at construction (SettingsValues.java:237), so a settings-refresh/timing change (or backspace-handling change) is suspected. |

### helium314.keyboard.latin.StringUtilsTest — 1 failure

| Method | File:line | Message | Triage | Reason |
|---|---|---|---|---|
| `detectEmojiAtStartFails` | StringUtilsTest.kt:156 (assert :159) | `ComparisonFailure: expected:<[emoji]> but was:<[]>` | Expected failure | Name ends in "Fails"; in-source comment: "fails because first grapheme contains \u200D, which sort of makes sense... but we don't want that". |

### helium314.keyboard.music.LoudnessTest — 1 failure

| Method | File:line | Message | Triage | Reason |
|---|---|---|---|---|
| `gain` | LoudnessTest.kt:29 | `AssertionError: expected:<-6.0> but was:<-10.0>` | Outdated test | Test 315 (commit `677df1e`) changed `Leveler.levels` from 4 levels (Quiet −18, Normal −14, Loud −11, Louder −8) to 5 (Quietest −20, Quiet −18, **Normal −16**, Loud −14, Louder −11) plus a Custom level. The test still assumes `level.value = 1` → Normal → −14 LUFS; level 1 is now "Quiet" (−18 LUFS), so `gainFor(-8f)` = −18−(−8) = **−10** instead of −6. The method's other two assertions (6 dB cap at −18 target; 9 dB at −14 target) still pass, confirming the code behaves as designed and only the test's level mapping is stale. |

## Tally

- **Real bug:** 0 confirmed (nothing in the failures indicates broken on-device behaviour).
- **Outdated test:** 5 (XLinkTest.knownDictionaries, XLinkTest.readmeLinks, XLinkTest.layoutsLinks, LoudnessTest.gain — plus README/doc drift behind them).
- **Expected failure (test-only):** 15 (ParserTest ×4, InputTest ×6, CharacterIteratorTest ×2, InputLogicTest.insertLetterIntoWordHangulFails, StringUtilsTest.detectEmojiAtStartFails).
- **Needs investigation:** 2 (InputLogicTest `autospace works in URL field when starting with quotes`, InputLogicTest `revert autocorrect on delete`).

## Suggested follow-ups (not done — docs-only job)

1. Make `LayoutType.folder`/tests separator-agnostic (or run the asset-based tests on Linux CI) to clear the 10 Windows-only failures (ParserTest ×4, InputTest ×6).
2. Update `LoudnessTest.gain` to the 5-level `Leveler.levels` mapping.
3. Fix `XLinkTest.knownDictionaries` to skip/parse comma-less asset lines; point `readmeLinks`/`layoutsLinks` at O-Board's actual README/layouts docs.
4. Investigate the 2 InputLogicTest failures (autospace-in-URL message flow; backspace-reverts-autocorrect pref caching).

## Reproduction

```bat
set JAVA_HOME=C:\AI\tools\android-dev\jdk-21
gradlew.bat testDebugUnitTest --tests helium314.keyboard.ParserTest --no-daemon
```
(one class per invocation; never run `testDebugUnitTest` without `--tests`)