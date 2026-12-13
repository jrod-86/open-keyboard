# Part 2 Refactor Prep — Apps 1 to 4 (Round 4 order)

Read-only planning job. No source edited, no Gradle run. One focused, zero-behaviour-change
job per app; all line numbers verified by reading the current files. Risk = low for all.

## App 1 — Open Hub: KeyboardMcpServer.kt `call()` write/rewrite duplication
- File: `app/src/main/java/helium314/keyboard/latin/KeyboardMcpServer.kt` (245 LOC).
- Target: `call()` :209-244. The `"write"` branch (:211-223) and `"rewrite"` branch (:224-238)
  repeat the identical slot-acquire / model-check / runBlocking-timeout / fallback-message
  block: `tryAcquire(1, SECONDS) -> BUSY_MESSAGE to true`, then `try { anyDownloaded check;
  runBlocking { withTimeoutOrNull(180_000) { ... } }; (out ?: failMsg) to (out == null) }
  finally { release() }` — verbatim at :214-222 and :229-237.
- Job: extract one private helper, e.g.
  `generateWithSlot(ctx: Context, generate: () -> String?, failMsg: String): Pair<String, Boolean>`
  holding the semaphore, model check, timeout and fallback once; each branch keeps only its own
  argument validation (:212-213, :225-228) and calls the helper. Note: current code uses
  non-local returns inside `runCatching`; the helper must preserve that the BUSY/empty-input
  error pairs return unchanged.
- Guard tests: `latin/KeyboardMcpServerHardeningTest.kt` — pins busy error for write/rewrite
  with both slots held (:121, :140, :161) and that permits are not leaked on finish/early fail
  (:176). These directly cover the extracted block.
- Risk: low.

## App 2 — Settings/Backup: BackupRestorePreference.kt `doRestore` duplicated prefs blocks
- File: `app/src/main/java/helium314/keyboard/settings/preferences/BackupRestorePreference.kt` (566 LOC).
- Target: `doRestore(ctx, uri, password, onError)` :150-288 (~139 lines). The two catch-block
  prefs-restore `when` blocks are verbatim duplicates: :246-255 (oldPrefs) and :259-268
  (oldProtectedPrefs) — `is String -> putString; is Int -> putInt; is Long -> putLong;
  is Float -> putFloat; is Boolean -> putBoolean; is Set<*> -> putStringSet(key,
  value.filterIsInstance<String>().toSet())`.
- Job: extract one private helper
  `putAllFromMap(editor: SharedPreferences.Editor, map: Map<String, Any?>)` and call it for both
  maps. Optional (still one job): split the zip-entry loop (:172-224) into a helper.
- Guard tests: `settings/SettingsBackupUnitTest.kt` (restore/zip-slip/prefs round-trips :317-345,
  backup contents :399) + `settings/SettingsBackupHardeningTest.kt`. `doRestore` itself is a UI
  flow with no direct test; the helper is a pure map-copy so it is easy to pin with one small
  added unit test if desired (flagged, not required).
- Risk: low.

## App 3 — Keyboard Core: triple-duplicated ime()/dp()/Root UI helpers + dead chip code
- Files (all `app/src/main/java/helium314/keyboard/latin/`):
  - `FancyText.kt`: `ime()` :216-220, `dp()` :222, `Root` FrameLayout onMeasure :251-257;
    DEAD CODE: `SHOW_CHIP = false` :233 makes `chip()` :236-248 body unreachable.
  - `AppProfiles.kt`: `ime()` :219-223, `dp()` :225, `Root` :228-234.
  - `MyInfo.kt`: `ime()` :38-42, `dp()` :44, `Root` :49-55; plus duplicated tail in
    `type()` :136-151 and `complete()` :153-167 (resyncAfterVoiceInput + updateShiftState block).
- Job: introduce one small internal helper (e.g. `internal fun findIme(ctx): LatinIME?` and
  `internal fun dp(ctx, v): Int` + a shared collapse-Root measure) in one utils spot; replace
  the three private copies. Secondary tidy in the same job: delete the unreachable `chip()`
  body + `SHOW_CHIP` in FancyText.kt (keep `show()` behaviour identical), and fold the MyInfo
  type/complete duplicated tail into one private helper.
- Guard tests: `latin/KeyboardCorePrivacyTest.kt` covers FancyText.handle/styled (:144-205),
  MyInfo.kindOf/isPassword/completion/match (:208-276), TextShortcuts, SlashCommands — the
  behaviour the helpers feed. Helpers are private UI plumbing; verification is compile + suite green.
- Risk: low.

## App 4 — Voice Typing: VoiceInputController.kt `listen()` long-function split
- File: `app/src/main/java/helium314/keyboard/voice/VoiceInputController.kt` (717 LOC).
- Target: `private fun listen(session: Int): Boolean` :277-468 (~192 lines) — far over threshold.
  Contains: AudioRecord + noise-suppressor init :278-311, local `warmAccuracyModel` :315,
  local `takeDetectedSentences` :347, capture loop :368-434 with VAD window-feed inner loop
  (:404-428), silence-timeout :429-433, tail flush :435-445, catch :446, finally model handover :449-466.
- Job: extract the recording-init block (:278-311, incl. its `STATE_INITIALIZED` error path) into
  one small private helper (e.g. `openRecord(source): AudioRecord?`), leaving `listen()` as
  init-call + capture loop + flush + finally. Verbatim move only; do not restructure the VAD loop.
- Guard tests: `voice/VoiceUnitTest.kt` (action/edit/punctuate/spelling/prefs) +
  `voice/VoiceHardeningTest.kt` (`shouldKeepRecording` :152, download/cap/hash). `listen()`
  itself is mic-bound and has no direct test; the split is a verbatim extraction, verified by
  compile + suite green (flagged).
- Risk: low.

## Rejected (checked, no strong target)
- `McpServers.kt` long `post()` SSE loop (riskier than App 1 pick); `PluginStore.kt`/`CommandPlugins.kt`/`Plugins.kt` all functions small.
- `BackupCrypto.kt`, `AutoBackup.kt` already hardened; `AppProfiles.kt` used as App 3 helper source, not its own job.
- `TextShortcuts.kt`, `SlashCommands.kt`, `ClipboardHistoryManager.kt`: no function > ~80 lines, no duplication.
- `VoiceSetupActivity.kt` / `VoiceModels.kt`: UI/composables + small prefs object; `download()`/`copyWithCapAndHash` already split and test-pinned.