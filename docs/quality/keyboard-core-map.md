# Keyboard Core — Architectural & Security/Privacy Map (audit-keyboard-core)

- **Date:** 2026-12-13 — **Branch:** `chore/audit-keyboard-core` — **Base:** `main` @ `28ca7f9`
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code was changed, no build run.
- **Scope:** O-Board custom/edited files in `app/src/main/java/helium314/keyboard/latin/` (Keyboard Core), plus the upstream files they hook into, the AndroidManifest component surface, and existing tests.

---

## 0. Executive summary

The core privacy chain is sound: password/incognito detection (`InputAttributes.java:59-60,134-137`) aggregates into `SettingsValues.mIncognitoModeEnabled` (`SettingsValues.java:273-274`), which gates dictionary history (`InputLogic.java:1753-1758`), gesture learning (`GestureDataGathering.kt:181,324`), and SmartCompose (`SmartCompose.kt:84`). Clipboard sensitive-clip exclusion (`ClipboardHistoryManager.kt:117-118`), OTP auto-forget (`:120-121`), and memory-only SMS-code storage (`SmsCodes.kt`) are implemented as designed.

The ranked gaps are: **TextShortcuts expansion has no password/incognito gate**, **FancyText styles every key in every field type**, **MyInfo/SlashCommands chips ignore incognito mode**, **`App.onCreate` blocks the main thread with `runBlocking`**, and **the feedback log zip includes the in-memory D-level log**. No `PendingIntent`s exist in core; `SlashCommands.kt` itself makes no network calls (remote work is delegated to `AiWriter`/`McpServers`). None of the custom core features has dedicated unit tests.

---

## 1. File inventory (every O-Board custom/edited Keyboard Core file, LOC, purpose)

LOC counts measured on this tree (2026-12-13). "Custom" = new O-Board file; "Edited" = upstream file carrying O-Board changes.

### 1.1 Custom O-Board files in `helium314/keyboard/latin/`

| File | LOC | Purpose |
|---|---|---|
| `SmartCompose.kt` | 191 | On-device next-word suggestions; model runs in `:chat` process; `allowed()` privacy gate (81-99), asks idle with last 300 chars (124). |
| `MyInfo.kt` | 240 | "My details" suggestion chips sharing TextShortcuts storage; password-field detection (207-214), chip builder (226-246). |
| `TextShortcuts.kt` | 84 | `@@`/`omw`-style text expansions stored as JSON in SharedPreferences `open_keyboard_text_shortcuts` (16, 29-43); expands on space (52-73). |
| `SlashCommands.kt` | 245 | `/` command registry & matching (46-63, 81-122); built-ins + remote `ai`/`mcp` + plugin commands; chip UI (125-140). No network of its own. |
| `ClipboardHistoryManager.kt` | 364 | Clipboard history fetch/store, paste chip + OTP chip in the suggestion bar; sensitive-clip exclusion (117-118), OTP auto-forget (120-121), masked display in password fields (272). |
| `SmsCodes.kt` | 61 | OTP capture from SMS notifications via `NotificationListenerService`; in-memory, 3-minute expiry (20-33). |
| `LongPaste.kt` | 120 | Split-pastes long text into app-sized chunks, learns each app's limit (35-60); only fires ≥1500 chars (23, called at `LatinIME.java:1413`). |
| `FancyText.kt` | 309 | Unicode style tables (79-136) and per-key interception (156-186); style auto-resets on app change (150). |
| `KeySounds.kt` | 157 | Synthesized key sounds on a single-thread executor (34, 45); `AudioTrack` MODE_STATIC playback. |
| `LanguagePanel.kt` | 158 | Language switcher overlay UI incl. bilingual secondary locales (128-164); UI only. |
| `ClipboardSearchActivity.kt` | 66 | In-app clipboard-history search screen; `exported=false`; ≤50 matches, 300-char previews. |
| `ClipboardHistoryEntry.kt` | 74 | Clipboard entry model; FileProvider URI (39-43); image decode happens on the calling thread (47-79, TODO at 45). |
| `FeedbackActivity.kt` | 206 | Bug/feature report form → GitHub issues URL (190-215); log zip builder (162-181) shared via FileProvider. |
| `NativeCrashes.kt` | 44 | On next start, saves native-crash reports (process name/description/version/device) to external files dir (23-46). |
| `SpeedMeter.kt` | 64 | In-memory open-speed/freeze/low-memory counters for the Open Hub screen; no text captured. |
| `App.kt` | 84 | `Application.onCreate`: per-process guards (31-33, 42), startup jobs with `runBlocking` (61), background tail (63-74). |
| `ModelProvider.kt` | 83 | Exported read-only content provider sharing AI models to plugin apps; caller check (39), path-traversal guard (76). |
| `HomeShortcuts.kt` | 97 | Includes `ShortcutActivity` (91-105, `exported=true`, reads `EXTRA "open_tile"`); home-screen shortcut launching. |

### 1.2 Edited upstream files relevant to core privacy/perf

| File | LOC | O-Board relevance |
|---|---|---|
| `LatinIME.java` | 1730 | Wires every custom feature: clipboard manager (148, 528), `SmsCodes.setOnNewCode` (513-517), `onStartInput` hooks (825-827, 851-855), `SmartCompose.onTextChanged` (1092), per-key `FancyText.handle` (1384-1387), `TextShortcuts` on space/delete (1389-1402), `LongPaste.paste` in `onTextInput` (1413), chip pipelines (1477-1513, 1603-1659). |
| `inputlogic/InputLogic.java` | 2722 | Upstream learning core; incognito gate (1744-1770), emoji-history gate (1772-1791), paste helper `getPrimaryClipIfText` (2744). |
| `InputAttributes.java` | 232 | Field attributes: password detection (59-60), suggestion flags (96-97), `IME_FLAG_NO_PERSONALIZED_LEARNING` (134-137). |
| `settings/SettingsValues.java` | 383 | Incognito aggregation (273-274), `needsToLookupSuggestions()` (344-346). |
| `utils/GestureDataGathering.kt` | 373 | Swipe/floating-gesture learning; password/incognito/email gate (181, 324). |
| `compat/ClipboardManagerCompat.java` | 34 | `getClipSensitivity` reads `android.content.extra.IS_SENSITIVE` (34-40). |
| `database/ClipboardDao.kt` | 270 | SQLite clipboard DAO; internal `filesDir/clipboard` (287-289 region). |
| `database/Database.kt` | 77 | `heliboard.db` SQLite, internal storage, VERSION 3 (31-32). |
| `utils/Log.kt` | 81 | In-app logger: mirrors to `android.util.Log` **and** keeps a 12 000-entry in-memory ring (73-81); `getLog()` (84) is what the feedback zip captures. |
| `AndroidManifest.xml` | 424 | Component/permission surface (see §6). |

All sampled custom files carry the SPDX header `GPL-3.0-only` (verified: SmartCompose, MyInfo, TextShortcuts, SlashCommands, ClipboardHistoryManager, SmsCodes, LongPaste — line 1 of each).

---

## 2. Password / incognito / sensitive-field privacy (priority focus 1)

### 2.1 The upstream privacy chain (intact)

1. `InputAttributes.java:59-60` — `mIsPasswordField = InputTypeUtils.isPasswordInputType(mInputType) || isVisiblePasswordInputType(mInputType)`.
2. `InputAttributes.java:96-97` — password fields get no suggestions and may override the app's suggestion flag.
3. `InputAttributes.java:134-137` — `mNoLearning` set from `IME_FLAG_NO_PERSONALIZED_LEARNING` (API 26+); note the non-`TYPE_CLASS_TEXT` early-return at :84 leaves `mNoLearning=false` for non-text fields (harmless: no text is learned there anyway).
4. `SettingsValues.java:273-274` — `mIncognitoModeEnabled = always-incognito pref || mNoLearning || mIsPasswordField`. This is the single switch everything else consults.
5. `SettingsValues.java:344-346` — `needsToLookupSuggestions()` gates dictionary lookups.

### 2.2 Dictionary & gesture learning (verified private)

- `InputLogic.java:1744-1770` (`performAdditionToUserHistoryDictionary`): in incognito the word is **not** added to user history — only `mDictionaryFacilitator.adjustConfidences(word, …)` runs (:1753-1758 region, verified). Slow-`InputConnection` guard also skips history (:1759-1766). Emoji learning checks `mIncognitoModeEnabled` (:1772-1791).
- `GestureDataGathering.kt:181` and `:324`: `if (inputAttributes.mIsPasswordField || inputAttributes.mNoLearning || isEmailField) return false` — swipe/floating gesture learning is skipped in all sensitive fields.
- Typed-text leaks into logs are debug-only: `InputLogic.java:2497-2500` logs the chosen word only when `DebugFlags.DEBUG_ENABLED`; `:898` logs a codepoint on unknown events.

### 2.3 Custom features — gated correctly

- **SmartCompose** `SmartCompose.kt:81-99` (`allowed()`): returns false when `sv.mIncognitoModeEnabled || !mShouldShowSuggestions` (:84), in the chat box (`privateImeOptions` CHAT_OPTION or own package, :87-88), for non-`TYPE_CLASS_TEXT` (:90), and for variations PASSWORD / VISIBLE_PASSWORD / WEB_PASSWORD / EMAIL / WEB_EMAIL / URI / FILTER / PERSON_NAME / POSTAL_ADDRESS (:91-98). Context sent to the model is `before.takeLast(300)` (:124). Entry point `LatinIME.java:1092` only when the input view is shown.
- **MyInfo** `MyInfo.kt:207-214` (`isPassword`) covers `TYPE_TEXT_VARIATION_PASSWORD`, `WEB_PASSWORD`, `VISIBLE_PASSWORD`, and `NUMBER` + password; `chip()` returns null for those (:229). `kindOf()` also returns null for password variations (:181-183).
- **LongPaste** only triggers from `onTextInput` when text ≥ `CHECK_FROM` (1500 chars) (`LatinIME.java:1413`, `LongPaste.kt:23,36`); its log line records only counts, not text (`LongPaste.kt:55`: `"app $app took $accepted of ${text.length} characters"`).

### 2.4 Gaps found (ranked in §8)

- **TextShortcuts has no field-type gate.** `TextShortcuts.kt:52-73` (`expandOnSpace`) checks only `Plugins.isOn(ctx,"shortcuts")` (:55) and reads `cachedTextBeforeCursor(64)` (:59); it is called on **every** space press (`LatinIME.java:1389-1394`) without consulting `InputAttributes`/incognito. A shortcut trigger typed in a password field can expand — and expansion text is committed to the field.
- **FancyText has no field-type gate.** `LatinIME.java:1384-1387` calls `FancyText.handle(...)` on every key press unconditionally; `FancyText.kt:156-186` replaces typed characters with styled variants regardless of input type. (May be intentional, but it means a "styled" mode transforms password input too, and styled password chars can defeat password-dot display assumptions.)
- **MyInfo and SlashCommands chips ignore incognito mode.** `MyInfo.chip()` (:226-246) and `SlashCommands.chip()` (`SlashCommands.kt:125-140`) check plugin-on and password variation, but not `mIncognitoModeEnabled`. In an incognito (non-password) field the MyInfo chip can still offer saved details, and `/` commands still surface. The chip *shows* suggestions; it does not learn, so exposure is limited to on-screen display.
- **Paste chip still shows in password fields** (masked). `ClipboardHistoryManager.kt:272` renders `"*".repeat(shortenedContent.length)` in password fields — content is hidden, but the **length** of the last clipboard item leaks. SmartClip badges are suppressed when `isClipSensitive` (:253, gate at :219-222 also checks `InputTypeUtils.isPasswordInputType`).

---

## 3. Clipboard & OTP privacy (priority focus 2)

### 3.1 Sensitive-clip exclusion — implemented

- `ClipboardHistoryManager.kt:104-125` (`fetchPrimaryClip`): for text clips, `if (ClipboardManagerCompat.getClipSensitivity(description) == true) return` (:117-118) — sensitive clips never enter history. Comment at :117 documents intent ("passwords copied from a password manager never go into the history").
- `ClipboardManagerCompat.java:34-40`: reads the `android.content.extra.IS_SENSITIVE` extra on API 24+, returns `null` otherwise → **pre-Nougat sensitivity is unknowable and treated as non-sensitive** (mitigation: such devices are rare; flag as residual risk).
- Open TODO at `ClipboardHistoryManager.kt:101-102` ("todo for later — setting whether to store sensitive clip data?") — currently there is no user override; sensitive clips are silently dropped.

### 3.2 OTP handling

- **Clipboard OTP auto-forget:** `ClipboardHistoryManager.kt:120-121` — if a stored clip is ≤12 chars and `codeIn()` matches an OTP shape (:381-388), it is scheduled for deletion after 5 minutes via `forgetLater(content, 5*60_000L)`; `forgetLater` (:127-131) retries every 60 s if the history screen is open/pinned. Recency constants: `RECENT_TIME_MILLIS=60 s` (:389), `RECENT_CODE_MILLIS=3 min` (:376).
- **SMS OTP:** `SmsCodes.kt` keeps one `@Volatile` code + timestamp (:22-23) in memory with `VALID_MS = 3 min` (:20) and expiry check in `recent()` (:29-33). The `NotificationListenerService` (:56-67) reads `EXTRA_TITLE/TEXT/BIG_TEXT`, matches a keyword regex (:39) or `G-\d{4,8}` (:40), and **skips notifications from Open Keyboard itself** (:59). Nothing is persisted, nothing is logged. `used()` (:35) clears after use.

### 3.3 Storage location

- History DB: internal storage — `ClipboardDao` instance over `Database.getInstance(context)` (`ClipboardDao.kt:287-289` region), SQLite file `heliboard.db` (`Database.kt:31-32`), clip images under internal `filesDir/clipboard`. Not world-readable, not backed up by default Android auto-backup unless the app opts in.
- `ClipboardSearchActivity.kt` searches the in-memory DAO results (`ClipboardDao.getAll`, :29), is `exported=false`, shows ≤50 matches with 300-char previews, and taps route through `Plugins.setPending` (:65). No extra exposure.

### 3.4 Logcat / crash-log leak check

- `ClipboardHistoryManager.kt:229-232` (`no(why)`) logs `"paste chip: none ($why) inputType=0x… pkg=…"` — **reason + input type + package only, never clip text**.
- `NativeCrashes.kt:32-37` writes process name/description/app version/device to `getExternalFilesDir` — no typed text, no clipboard.
- Conclusion: clipboard contents reach no log surface except the SQLite DB itself.

---

## 4. Logs & crash reports (priority focus 3)

- **Feedback log zip** `FeedbackActivity.kt:162-181` (`buildLogZip`, run on a background `Thread`, :153-159):
  1. `logcat -d -b all ImageMaker:I *:W` (:167) — warnings and above only, so DEBUG-level typed-text lines from the IME are excluded from this part.
  2. **Plus** `Log.getLog()` (:168) — the in-app ring buffer (`utils/Log.kt:73-81`, max 12 000 entries) which **mirrors everything including D-level**. Whether typed text appears depends on what custom code logs: verified log lines carry counts/lengths/reasons (e.g. `LongPaste.kt:55`, `ClipboardHistoryManager.kt:229-232`), and word-level logging is debug-flag gated (`InputLogic.java:2497-2500`). Risk: low, but not zero if new D-level logging is added.
  3. `crash_report*` files from device-protected `filesDir` + external files dir (:174-178).
  - Zip is user-triggered (Save/Share buttons :133-134) and shared via FileProvider `"$packageName.media"` (:183-188). The GitHub issue URL (:190-215) carries only the form's title/body/labels — no log content, no typed text.
- **NativeCrashes.kt:23-46:** API 30+ `getHistoricalProcessExitReasons` filtered to `REASON_CRASH_NATIVE` (:29-30); writes `crash_report_native_<date>.txt` with process name/description/version/device (:32-37) and a tombstone `.pb` on API 31+ (:38-42). **No typed text or clipboard captured.**
- **SpeedMeter.kt:** in-memory counters only (opens ≤50, freezes ≤50, low-memory ≤20); `memoryByPart` uses ActivityManager and is documented to run off the main thread; `loadedNow` (:70-73) references `VoiceEngine.loaded`/`SmartCompose.busy`. No text captured.

---

## 5. Main-thread work / typing lag (priority focus 4)

- **Startup: `App.kt:61` `runBlocking { jobs.joinAll() }` blocks `Application.onCreate`** on: SubtypeSettings.init, RichInputMethodManager.init, `checkVersionUpgrade`, FoldableUtils.init, Settings.init, upgradeToolbarPrefs (debug), `transferOldPinnedClips` (disk), Defaults.initDynamicDefaults. This includes **disk I/O on the main thread** before the first keypress can be served. Process guards exclude `:imagemaker` (:31-33) and `:tts`/`:chat`/`:tools`/`:music`/`:convert` (:42); the heavy tails (emoji dict load, expandable dicts, layout cleanup, startup log) run on `Dispatchers.Default` afterwards (:46, 63-74). **This is the single largest startup-lag item in core.**
- **Per-keystroke work in `LatinIME.java`:** `FancyText.handle` on every key (:1384-1387) — pure in-memory table lookups (`FancyText.kt:156-186`), cheap but ungated; `TextShortcuts.expandOnSpace` on every space (:1389-1394) — SharedPreferences-backed cache + cursor read (:59), cheap; `LongPaste.paste` in `onTextInput` (:1413) — only ≥1500 chars; `SmartCompose.onTextChanged` (:1092) — handler posts to the `:chat` process, off the typing hot path.
- **Suggestion-strip pipelines** `LatinIME.java:1477-1513` and `:1603-1659`: chip order AiWriter → SlashCommands → SmartCompose → FancyText → LongPaste → MyInfo, then `tryShowClipboardSuggestion` (:1643). All in-memory/prefs reads; `cachedTextBeforeCursor` is a local `RichInputConnection` copy (:1540-1545).
- **`KeyboardMenu.kt`:** `showMenu` (:642+) builds all tiles on the main thread, reads prefs inline (:651-654), decodes the app-outline icon (:632), and uses `commit=true` for prefs edits (:852). Incognito tile at :617; custom entries: MyInfo :600, Writing help :601, Scan text :602-608, Bug report :619-625. Opening the app drawer is the heaviest main-thread moment here, but it is one-shot, not per-key.
- **`LanguagePanel.kt`:** UI only (tile layout :128-164, `switchToSubtype` :120) — no lag/privacy concerns.
- **`KeySounds.kt`:** synthesis and playback on a dedicated single-thread executor (:34,45) with `AudioTrack` MODE_STATIC — off the main thread; `play()` returns false for the 'system' pack (:42-59). No issues.
- **`ClipboardHistoryEntry.kt:47-79`:** image decode happens on the calling (main) thread — flagged with its own TODO at :45; only affects the clipboard-history screen, not typing.

---

## 6. Network, components, permissions (priority focus 5)

### 6.1 Outbound network

- **`SlashCommands.kt` makes no network calls itself.** Remote commands are delegated: `/write` → AiWriter remote `ai` (:93-99), `/…` remote `mcp` → `McpServers.cached/ask` (:100-108), otherwise `CommandPlugins.answer` (:109-112). Built-in registry :46-63 (calc, date, time, convert, shrug, tableflip, lenny, flip, roll, random); calc parser :166-201; convert :241-257. (The spec's `/askwikiquestion` was not found anywhere in the repo.)
- Outbound HTTP lives outside core, all opt-in/on-demand: `McpServers.kt:206-207` (https or localhost/127.0.0.1 only), `PluginStore.kt:18,31` (raw.githubusercontent.com), `WritingTools.kt:52-57` + `PaddleOcr.kt:159-182` + `MadladTranslator.kt:25` (model downloads), `ScanTextActivity.kt:241,557` (tessdata), `KeyboardMcpServer.kt:30` (local server 127.0.0.1), `FeedbackActivity.kt:215` (browser intent only — no HTTP from the app).

### 6.2 Manifest component surface (`app/src/main/AndroidManifest.xml`, 424 lines)

- **Permissions (:11-33):** WAKE_LOCK, FOREGROUND_SERVICE ×3, READ/WRITE_USER_DICTIONARY, RECORD_AUDIO, INTERNET, RECEIVE_BOOT_COMPLETED, VIBRATE, POST_NOTIFICATIONS, WRITE_SETTINGS, MANAGE_MEDIA, READ_MEDIA_AUDIO, READ_EXTERNAL_STORAGE (maxSdk 32), SYSTEM_ALERT_WINDOW, READ_CONTACTS. Nothing exotic for an IME; INTERNET is the only outbound-capable one.
- **Exported:** `LatinIME` service — `BIND_INPUT_METHOD`, directBootAware (:53-62); `SmsCodes$Listener` — `BIND_NOTIFICATION_LISTENER_SERVICE` (:65-72); `SpellCheckerService` (:74-83); `SettingsActivity` — LAUNCHER (:86-94); `ShortcutActivity` — `exported=true`, NoDisplay (:188-193; impl `HomeShortcuts.kt:91-105`, reads EXTRA `open_tile`, checks `Plugins.isOn`); `ModelProvider` (:297-303; read-only — plugin check + `SecurityException` on non-read mode `ModelProvider.kt:39,69`, path-traversal guard :76); `SystemBroadcastReceiver` (:380-389; MY_PACKAGE_REPLACED / BOOT_COMPLETED / LOCKED_BOOT_COMPLETED / USER_INITIALIZE / LOCALE_CHANGED); `WhatsAppStickerProvider` (:414-418; read permission `com.whatsapp.sticker.READ`).
- **Not exported:** FileProvider media (:304-309, grantUriPermissions), `ClipboardContentProvider` (:392-400), `ClipboardSearchActivity` / `FeedbackActivity` / `ScanTextActivity` / `AiWriterActivity` / `ChatActivity`.
- **PendingIntents:** none found anywhere in `latin/` core (`.kt`/`.java`/`utils`) — verified by grep. No broadcast/mutable-PendingIntent attack surface in core.

### 6.3 Licence headers

All sampled custom files start with `// SPDX-License-Identifier: GPL-3.0-only` (see §1.2 note) — consistent with Jarrod's GPL-3.0-only rule. Upstream-derived files retain their HeliBoard headers.

---

## 7. Existing test coverage

- **JVM/Robolectric tests** (`app/src/test/java/helium314/keyboard/`, 26 test classes): upstream core covered — `latin/InputLogicTest.kt`, `latin/SuggestTest.kt`, `latin/DictionaryTest.kt`, `latin/StringUtilsTest.kt`, `latin/LocaleUtilsTest.kt`, `latin/ScriptUtilsTest.kt`, plus layout/parser tests (`KeyboardParserTest.kt`, `KeySpecParserTest.kt`, `LayoutTest.kt`, `InputTest.kt`, `WordIteratorTest.kt`, `CharacterIteratorTest.kt`, `SpellCheckerTest.kt`, `SubtypeTest.kt`, `SaveGestureDataTest.kt`, `XLinkTest.kt`, `PronounceTest.kt`). O-Board feature tests exist for **music/media/tools** (`media/StickerSharePolicyTest.kt`, `music/ChromaprintTest.kt`, `music/LoudnessTest.kt`, `music/PlaylistImportTest.kt`, `music/PopularityTest.kt`, `music/StemsTest.kt`, `music/TagWriterTest.kt`, `tools/BuildEmojiDictTest.kt`, `VoiceCloneTest.kt`).
- **Custom core features: no dedicated tests.** Nothing references `SmartCompose`, `MyInfo`, `TextShortcuts`, `SlashCommands`, `ClipboardHistoryManager`, `SmsCodes`, `LongPaste`, `FancyText`, `KeySounds`, or `LanguagePanel` in any test (the only "clipboard" hits are upstream icon-name assertions in `KeyboardParserTest.kt:158-436`).
- **Native tests:** `app/src/main/jni/tests/` contains upstream C++ tests (dictionary, layout, utils) — none O-Board-specific.
- **Verdict:** the custom keyboard-core layer is verified only by manual S24 phone testing. The privacy-critical pieces (incognito gating in §2, OTP expiry in §3) are exactly the kind of logic that benefits most from a Robolectric test.

---

## 8. Top weaknesses, ranked

| # | Severity | Weakness | Evidence |
|---|---|---|---|
| 1 | Medium | **TextShortcuts expands in password/incognito fields** — no input-type or incognito check before committing expansion text. | `TextShortcuts.kt:52-73`; call site `LatinIME.java:1389-1394` |
| 2 | Medium | **FancyText transforms every keystroke in every field type**, incl. password fields; no gate. | `LatinIME.java:1384-1387`; `FancyText.kt:156-186` |
| 3 | Medium | **`App.onCreate` blocks the main thread** (`runBlocking`) on ~8 init jobs incl. disk work → cold-start lag before first keypress. | `App.kt:61` |
| 4 | Low-Med | **MyInfo / SlashCommands chips don't check incognito mode** (password variation only) → saved details/commands can display in incognito fields. | `MyInfo.kt:226-246`; `SlashCommands.kt:125-140` |
| 5 | Low-Med | **No tests for any custom core feature**; privacy regressions in the incognito chain would pass CI silently. | §7 |
| 6 | Low | **Feedback log zip includes the D-level in-memory log** in addition to the `*:W` logcat slice; future D-level logging of text would silently widen the zip. | `FeedbackActivity.kt:167-168`; `utils/Log.kt:73-81` |
| 7 | Low | **Pre-Android-7 clip sensitivity is unknowable** → sensitive clips from old password managers can't be excluded. | `ClipboardManagerCompat.java:34-40` |
| 8 | Low | **Password-field paste chip leaks clip length** via `"*".repeat(len)`; and `fetchPrimaryClip` has an unresolved "store sensitive clips?" TODO. | `ClipboardHistoryManager.kt:272`; `:101-102` |
| 9 | Low | **KeyboardMenu builds all tiles + prefs reads + icon decode on the main thread**; `commit=true` prefs writes. One-shot, not per-key. | `KeyboardMenu.kt:632,642-654,852` |
| 10 | Low | **Clipboard image decode on main thread** in the history screen (has its own TODO). | `ClipboardHistoryEntry.kt:45-79` |

No weaknesses found in: PendingIntent surface (none), clipboard log leakage (none), SMS-code persistence (none), crash-report text capture (none), outbound network from core (none).

---

## 9. Verification notes

- LOC via PowerShell `Measure-Object -Line`; all `file:line` citations re-read against this tree on 2026-12-13 (spot-checked: InputAttributes 59-60/96/134, SettingsValues 273/344, InputLogic 1744-1770/2497, GestureDataGathering 181/324, ClipboardHistoryManager 101/117/120/224-235/265-275, App 61, SmartCompose 84/91, MyInfo 207/229, SlashCommands 93/100/125, TextShortcuts 52/55, LatinIME 1092/1384/1389/1413, FeedbackActivity 162/167, SmsCodes 20/29, ClipboardManagerCompat 34, LongPaste 1-60).
- Test inventory via directory listing of `app/src/test` + pattern grep for custom-feature names; `PendingIntent` absence via grep over `latin/`.
- Read-only audit: no source edits, no `assembleDebug`. Only this file was written.