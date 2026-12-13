# Prep — App 3 (Keyboard Core): Test Plan & Security Fix Drafts

Light, read-only investigation. All `file:line` verified against this tree on 2026-12-13.
No source changed, no Gradle run, no commit.

## 1. Job 3b — Safety-net unit tests (`KeyboardCorePrivacyTest.kt`)

### Testable surfaces (verified)

| Surface | Entry points | Purity |
|---|---|---|
| `TextShortcuts.kt` | `load` (:27), `save` (:38), `expandOnSpace` (:52), `undoOnDelete` (:76), `forget` (:90) | All public; mockable via `InputConnection` mocks. `expandOnSpace` casts ctx to `LatinIME` for `cachedTextBeforeCursor` but falls back to `ic.getTextBeforeCursor(64,0)` (:59), so a plain mock ctx works. Singleton `cache` (:25) — refresh via `save()` between tests. |
| `FancyText.kt` | `styles` (:79), `styled` (:138), `style` (:146), `onStartInput` (:150), `handle` (:156) | `styled`/style tables fully pure. `handle` needs a mocked IC; **style has `private set`** — see visibility changes below. |
| `MyInfo.kt` | `kindOf` (:171), `match` (:196), `isPassword` (:207), `completion` (:217), `chip` (:226) | `kindOf`/`isPassword`/`completion` pure (EditorInfo/strings only) — ideal test targets; all currently `private`. |
| `SlashCommands.kt` | `calc` (:166), `convert` (:241), `match` (:81), `inCommand` (:73), `chip` (:125) | `calc`/`convert` pure and already public. `match(text, ime=null)` pure for built-ins (avoid `/write`, `/mcp` remotes). `inCommand` checks `Plugins.isOn("slash")` — built-ins default ON (Plugins.kt:66-68). |
| `SmsCodes.kt` | `find` (:45), `recent` (:29), `used` (:35), `offer` (:52) | `find` pure regex. `recent`/`offer` use `SystemClock.elapsedRealtime` + main Handler → Robolectric-controllable. Already public, nothing to change. |
| `ClipboardHistoryManager.kt` | `codeIn` (:381, public), `isClipSensitive` (:219, private), `fetchPrimaryClip` (:104, private), `getClipboardSuggestionView` (:224) | `codeIn` is public and pure. Chip-view path needs full LatinIME mock — test `codeIn` + gate logic directly instead. |

Plugin defaults: built-in ids (`shortcuts`, `slash`, `app_fancy_text`) are **ON by default**
(`Plugins.kt:66-68`, `isOutside` false → `getBoolean(key, true)`), so tests need no plugin seeding.

### Minimal `private -> internal` visibility changes

- `FancyText.kt:146` — `@Volatile var style: Style? = null; private set` → `internal set` (let tests turn a style on without the private `turn()` UI path).
- `MyInfo.kt:171` — `private fun kindOf` → `internal`.
- `MyInfo.kt:196` — `private fun match` → `internal`.
- `MyInfo.kt:207` — `private fun isPassword` → `internal`.
- `MyInfo.kt:217` — `private fun completion` → `internal`.
- `ClipboardHistoryManager.kt:219` — `private fun isClipSensitive` → `internal` (optional; only if testing the mask gate directly).
- Nothing else needed: `TextShortcuts`, `SlashCommands`, `SmsCodes` test surfaces are already public.

### 18 concrete test cases

**TextShortcuts (pin current behaviour + new gating)**
1. `save`→`load` round-trip preserves trigger/text through JSON prefs.
2. `load` with corrupt JSON falls back to built-in examples (omw/brb).
3. `expandOnSpace` with `"omw"` before cursor commits `"On my way! "` and returns true.
4. Trigger match is case-insensitive (`"OMW "` expands).
5. `expandOnSpace` returns false when last token is empty / whitespace-only.
6. `undoOnDelete` restores the token immediately after an expansion; any other key (`forget`) voids it.
7. **NEW GATE:** password field (`EditorInfo` TYPE_TEXT_VARIATION_PASSWORD / WEB / VISIBLE / NUMBER+PASSWORD) → `expandOnSpace` returns false.
8. **NEW GATE:** incognito (`mIncognitoModeEnabled` or always-incognito pref) → false.

**FancyText**
9. `styled(Bold, "aA1")` → `"𝐚𝐀𝟙"`-style mapping; punctuation/spaces pass through unchanged.
10. Reverse style ("Upside down") reverses letter order.
11. `handle` with no style returns false; with style set, commits the mapped codepoint and returns true.
12. `handle` isDelete removes the full styled length (e.g. combining-mark style = letter+mark together).
13. `onStartInput` with a different package resets `style` to null (:150).
14. **NEW GATE:** password/incognito field → `handle` returns false even with a style on.

**MyInfo**
15. `kindOf`: TYPE_CLASS_PHONE→PHONE; email/WEB_EMAIL variations→EMAIL; POSTAL_ADDRESS→ADDRESS; PERSON_NAME→NAME; password variations→null; hint text ("Email") fallback works.
16. `isPassword`: true for TEXT/WEB/VISIBLE password + NUMBER password variations; false for plain text/phone/email.
17. `completion`: token ≥3 chars matching a saved text prefix returns pair; <3 chars → null.
18. `match`: email regex rejects malformed; phone requires ≥6 digits.

**SlashCommands**
19. `calc`: `12*7`=84, `2^10`=1024, `(1+2)*3`=9, `50%`=0.5, garbage→null.
20. `convert`: `5 km to mi`≈`3.1069 mi`; `10 kg to lb`; cross-group (`3 km to g`)→null.
21. `match`: `/calc 12*7` yields insert `"84"`; `= 2+2` yields `"4"`; unknown `/xyz` → null.
22. `inCommand`: true inside `/cal` on the current line, false after a newline with no command.

**SmsCodes**
23. `find`: `G-123456`→`123456`; keyword text `"Your code is 4821"`→`4821`; year-like `2024` skipped; no keyword → null.
24. `recent()` expires after `VALID_MS` (3 min, Robolectric clock); `used()` clears it.

**ClipboardHistoryManager**
25. `codeIn` detects OTP-shaped text (`"123456"`, spaced variants) and rejects sentences/long numbers.
26. **NEW (after 3d):** password-field paste chip shows a fixed mask that does **not** reveal clip length.

## 2. Job 3c — Password & Incognito Gating (highest-risk fixes)

### How LatinIME detects password / incognito (cite)

- `InputAttributes.java:59-60` — `mIsPasswordField = InputTypeUtils.isPasswordInputType(mInputType) || InputTypeUtils.isVisiblePasswordInputType(mInputType)`.
- `utils/InputTypeUtils.java:47-51` / `:54-57` — password variation sets (TEXT/WEB/NUMBER password; VISIBLE password).
- `InputAttributes.java:134-137` — `mNoLearning = (editorInfo.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0` (API 26+; else false).
- `settings/SettingsValues.java:273-274` — `mIncognitoModeEnabled = always-incognito pref || mNoLearning || mIsPasswordField` — the single switch to consult.
- LatinIME access pattern: `mSettings.getCurrent()` (e.g. `LatinIME.java:1093`, `:1404`); field info via `getCurrentInputEditorInfo()`.

### Fix sites

1. **TextShortcuts expansion gate** — call site `LatinIME.java:1389-1394` (`event.getCodePoint() == ' '` → `TextShortcuts.INSTANCE.expandOnSpace`), implementation `TextShortcuts.kt:52-73` (today it only checks `Plugins.isOn(ctx,"shortcuts")` at :55). Fix: gate at the call site on `mSettings.getCurrent().mIncognitoModeEnabled` (covers password + NO_PERSONALIZED_LEARNING + always-incognito) — or add the same check inside `expandOnSpace`. Keep `undoOnDelete`/`forget` (:1395-1402) unaffected so a prior undo still works.
2. **FancyText keystroke transform gate** — call site `LatinIME.java:1384-1387` (unconditional per-key `FancyText.INSTANCE.handle`), implementation `FancyText.kt:156-186`. Fix: skip when `mIncognitoModeEnabled` (styled password chars defeat password-dot display and leak style choice). Style auto-reset on app change stays as-is (`onStartInput`, `LatinIME.java:825`).
3. **MyInfo / SlashCommands chip incognito gate** — `MyInfo.kt:226-246` (password-only check at :229) and `SlashCommands.kt:125-140` (no field check at all). Fix: add `ime.mSettings.getCurrent().mIncognitoModeEnabled` early-return in both `chip()` functions, in addition to the existing password checks. Chip call sites: `LatinIME.java:1484` + `:1612` (SlashCommands), `:1508` + `:1636` (MyInfo) — gating inside `chip()` covers all four without touching the pipeline.

Risk notes: `mIncognitoModeEnabled` is already recomputed per input session (SettingsValues.java:273), so no new state is needed. TextShortcuts/FancyText gates change per-keystroke behaviour → must keep the fast path (no EditorInfo re-read beyond `getCurrentInputEditorInfo()`/current SettingsValues, both already cached in LatinIME).

## 3. Job 3d — Optional hardening / cleanup

- **`ClipboardHistoryManager.kt:272`** — `"*".repeat(shortenedContent.length)` in password fields hides content but leaks the clip **length** (and the mask can wrap differently per length). Safe fix: fixed mask (e.g. `"••••"` or `"****"`) ignoring length; display-only change, tap still pastes real content (:274-281). Low risk, test 26 covers it.
- `ClipboardHistoryManager.kt:101-103` TODO ("store sensitive clips?") — leave; no user override requested.
- Pre-Android-7 clip sensitivity unknowable (`ClipboardManagerCompat.getClipSensitivity`, map §3.1) — residual, document only.
- **Too risky overnight:** `App.kt:61` `runBlocking` startup refactor (already bounded to 10s in Job 0b-v2); `InputLogic.java` incognito/history chain (2722 lines, upstream, covered by existing `InputLogicTest`); `RichInputConnection.cachedTextBeforeCursor` copy semantics (TextShortcuts/FancyText/MyInfo all depend on it); `KeyboardMenu` tile-building refactor.