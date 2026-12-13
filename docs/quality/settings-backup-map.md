# Settings & Backup — Architecture and Security/Privacy Map

Audit date: 2026-12-13 · Branch: `chore/audit-settings-backup` · Commit base: `8b26c82`
Scope: `app/src/main/java/helium314/keyboard/settings/`, `BackupCrypto.kt`, `AutoBackup.kt`,
`AppProfiles.kt`, `AppProfilesActivity.kt`, relevant `AndroidManifest.xml` declarations, `app/src/test/`.
Read-only audit: no source was changed. LOC counts are non-blank lines.

## 1. File inventory

### 1.1 Core backup/crypto files (focus of this audit)

| File | LOC | Purpose |
|---|---|---|
| `settings/preferences/BackupCrypto.kt` | 119 | AES-256-CBC + HMAC-SHA256 locked-backup file format; PBKDF2 key derivation; enumerates "extra" prefs files for backup. |
| `settings/preferences/AutoBackup.kt` | 90 | Weekly automatic locked backup to a user-picked SAF file; password wrapped with AndroidKeyStore AES-GCM. |
| `settings/preferences/BackupRestorePreference.kt` | 474 | Manual backup/restore UI, the backup zip writer (`writeBackupZip`), restore/zip-slip logic, weekly-backup preference, password dialog. Largest file in the area. |
| `latin/AppProfiles.kt` | 290 | Per-app keyboard settings via a `SharedPreferences` wrapper storing `<pkg>\|<key>` in `open_keyboard_app_profiles`. |
| `latin/AppProfilesActivity.kt` | 71 | Compose screen listing custom apps with per-app Reset buttons. |
| `settings/SettingsActivity.kt` | 243 | Settings host activity (`SettingsActivity2` subclass at :263); crash-report export; AppProfiles shown/hidden hooks. |

Supporting files that the backup/restore flow depends on:

| File | Role |
|---|---|
| `latin/utils/DeviceProtectedUtils.java` | Device-protected prefs/files; wraps every prefs object with `AppProfiles.wrap` (:20-27). |
| `latin/utils/Ktx.kt` | `Context.prefs()` (:91) → wrapped device-protected prefs; `Context.protectedPrefs()` (:94) → credential-encrypted `<pkg>_preferences`. |
| `latin/utils/ExecutorUtils.java` | `KEYBOARD` executor (:21) used for backup/restore work. |
| `latin/common/FileUtils.java` | `copyStreamToNewFile` (:63), `copyStreamToOtherStream` (:73) — 1 KiB copy loops with no size cap. |
| `latin/LatinIME.java` | IME wiring: `AutoBackup.maybeRun` (:826), `AppProfiles.onStartInput` (:828), `languageFor` (:840), `onOpenSettings` (:1777), `"custom_app"` extra (:1784). |
| `latin/settings/Settings.java` | `stopListener` (:311) / `startListener` (:315) paused around restore. |

### 1.2 Full `settings/` package inventory

| File | LOC | Purpose |
|---|---|---|
| `dialogs/ColorPickerDialog.kt` | 168 | Colour picker dialog. |
| `dialogs/ColorThemePickerDialog.kt` | 289 | Theme colour preset picker. |
| `dialogs/ConfirmationDialog.kt` | 50 | Generic confirm dialog. |
| `dialogs/CustomizeIconsDialog.kt` | 188 | Keyboard icon customisation. |
| `dialogs/DictionaryDialog.kt` | 150 | Dictionary download dialog. |
| `dialogs/InfoDialog.kt` | 37 | Info popup. |
| `dialogs/LayoutEditDialog.kt` | 134 | Custom layout editor. |
| `dialogs/LayoutPickerDialog.kt` | 219 | Layout chooser. |
| `dialogs/ListPickerDialog.kt` | 121 | Single-choice list picker. |
| `dialogs/MultiListPickerDialog.kt` | 94 | Multi-choice list picker. |
| `dialogs/NewDictionaryDialog.kt` | 148 | Add-dictionary flow. |
| `dialogs/ReorderDialog.kt` | 103 | Drag-to-reorder dialog. |
| `dialogs/SliderDialog.kt` | 81 | Numeric slider dialog. |
| `dialogs/TextInputDialog.kt` | 95 | Text input dialog. |
| `dialogs/ThreeButtonAlertDialog.kt` | 123 | Three-button alert (Apache-2.0 AND GPL-3.0-only header). |
| `dialogs/ToolbarKeysCustomizer.kt` | 156 | Toolbar key editor. |
| `preferences/AutoBackup.kt` | 90 | See 1.1. |
| `preferences/BackgroundImagePreference.kt` | 126 | Background picture picker. |
| `preferences/BackupCrypto.kt` | 119 | See 1.1. |
| `preferences/BackupRestorePreference.kt` | 474 | See 1.1. |
| `preferences/CustomFontPreference.kt` | 73 | Font picker. |
| `preferences/KeyboardScalePreference.kt` | 195 | Keyboard height/scale control. |
| `preferences/ListPreference.kt` | 74 | List setting row (no licence header). |
| `preferences/LoadGestureLibPreference.kt` | 107 | Gesture-typing library loader. |
| `preferences/Preference.kt` | 165 | Base setting row + `Setting` data class. |
| `preferences/ReorderSwitchPreference.kt` | 69 | Reorderable switch row. |
| `preferences/SliderPreference.kt` | 72 | Slider row. |
| `preferences/SwitchPreference.kt` | 91 | Switch row. |
| `preferences/TextInputPreference.kt` | 41 | Free-text row. |
| `screens/gesturedata/BackgroundGatheringSettings.kt` | 417 | Gesture data collection settings. |
| `screens/gesturedata/DateRangePickerModal.kt` | 60 | Date range picker. |
| `screens/gesturedata/GestureDataScreen.kt` | 753 | Gesture data review UI (largest file in `settings/`). |
| `screens/gesturedata/ReviewScreen.kt` | 534 | Gesture review screen. |
| `screens/gesturedata/Share.kt` | 253 | Share gesture data files. |
| `screens/AboutScreen.kt` | 218 | About/licenses screen. |
| `screens/AdvancedScreen.kt` | 295 | Advanced settings; mounts `BackupRestorePreference` (:233-234, key `SettingsWithoutKey.BACKUP_RESTORE` :85 / `SettingsContainer.kt:80`). |
| `screens/AppearanceScreen.kt` | 363 | Appearance settings. |
| `screens/ColorsScreen.kt` | 271 | Colour settings. |
| `screens/DebugScreen.kt` | 165 | Debug tools. |
| `screens/DesignScreen.kt` | 593 | Themes/designs; main-thread file+bitmap reads (:244, :247). |
| `screens/DictionaryScreen.kt` | 162 | Dictionary management. |
| `screens/GestureTypingScreen.kt` | 121 | Gesture typing settings. |
| `screens/LanguageScreen.kt` | 169 | Language/subtype selection. |
| `screens/MainSettingsScreen.kt` | 225 | Settings home; launches `AppProfilesActivity` (:141). |
| `screens/PersonalDictionariesScreen.kt` | 94 | Personal dictionary list. |
| `screens/PersonalDictionaryScreen.kt` | 320 | Per-dictionary settings. |
| `screens/PluginsScreen.kt` | 406 | Plugin management. |
| `screens/PreferencesScreen.kt` | 245 | General preferences. |
| `screens/SecondaryLayoutScreen.kt` | 76 | Secondary layout choice. |
| `screens/SubtypeScreen.kt` | 506 | Subtype keyboard config (no licence header). |
| `screens/TextCorrectionScreen.kt` | 295 | Spelling/autocorrect settings. |
| `screens/TextShortcutsScreen.kt` | 85 | Text shortcuts. |
| `screens/ThemeScreen.kt` | 259 | Theme selection. |
| `screens/ToolbarScreen.kt` | 152 | Toolbar settings. |
| `FilePicker.kt` | 79 | `filePicker` = `rememberLauncherForActivityResult(StartActivityForResult)` (:33-39); dictionary temp-file copy (:67-85). |
| `Misc.kt` | 146 | Compose helper composables (no I/O). |
| `Preview.kt` | 14 | Compose previews. |
| `SearchScreen.kt` | 241 | Settings search. |
| `SettingsActivity.kt` | 243 | See 1.1. |
| `SettingsContainer.kt` | 79 | Builds the `Setting` list; `BACKUP_RESTORE` key (:80). |
| `SettingsNavHost.kt` | 193 | Navigation host for all screens. |
| `WelcomeWizard.kt` | 264 | First-run wizard. |

## 2. Entry points, processes, threads and I/O

Everything below runs in the **main app process** (IME process `helium314.keyboard.latin`; `SettingsActivity`
and `AppProfilesActivity` are activities of the same app). There are no separate processes for settings/backup.

| Entry point | Trigger | Thread | I/O |
|---|---|---|---|
| `AdvancedScreen.kt:233-234` → `BackupRestorePreference` | User: Settings → Advanced → Backup & restore | Compose main thread | SAF pick; backup/restore on `KEYBOARD` executor (`BackupRestorePreference.kt:117`, `:150`) with `CountDownLatch.await()` **blocking the main thread** (:135, :259). |
| `WeeklyBackupPreference` (`BackupRestorePreference.kt:441-491`) | User picks file + password (:461-474) | Main thread for SAF/prefs | First backup via `AutoBackup.runNow` (:486) → background `Thread`. |
| `AutoBackup.maybeRun` — `LatinIME.java:826` | Every IME start (`onStartInputInternal`) | Main IME thread (cheap checks only, `AutoBackup.kt:71-75`) | Actual work on raw `Thread` (`AutoBackup.kt:82-98`). No AlarmManager/WorkManager — backups only happen while the keyboard is opened. |
| `KeyboardMenu.kt:528` → `AppProfiles.show` | "This app" tile in keyboard menu | Main UI thread | Reads/writes wrapped prefs (`AppProfiles.kt:243-329`). |
| `LatinIME.java:828,840` → `AppProfiles.onStartInput` / `languageFor` | Every field focus change | Main IME thread | Prefs reads per keystroke-context change. |
| `MainSettingsScreen.kt:141` → `AppProfilesActivity` | Settings → "Per-app settings" | Main thread | `remember { AppProfiles.apps(this) }` reads the whole profile store on main (`AppProfilesActivity.kt:46`); Reset button `AppProfiles.clear` on main (:67). |
| `SettingsActivity.kt:79,184,190` | Settings open/close | Main thread | `AppProfiles.onSettingsShown/Hidden`; init jobs on `Dispatchers.Default/IO` (:82-98) but `runBlocking { … joinAll() }` blocks main (:102-103). |

Permissions relevant to this area (manifest §11-33): `INTERNET` (:17, online lookups/MCP), `READ_CONTACTS` (:33,
spellcheck settings screen only), `WRITE_SETTINGS` (:22), `MANAGE_MEDIA` (:24), `SYSTEM_ALERT_WINDOW` (:31),
`RECORD_AUDIO` (:16). Backup/restore itself needs **no permission** — it uses SAF document URIs.

## 3. Security & privacy checklist

### 3.1 `BackupCrypto.kt` — crypto review

File format (`BackupCrypto.kt:19-25`): `"OKBACKUP1\n"` + salt(16) + iv(16) + AES-256-CBC ciphertext + HMAC-SHA256 tag(32).

| Item | Verdict | Evidence |
|---|---|---|
| Cipher/mode | AES-256-**CBC**/PKCS5Padding. Sound with encrypt-then-MAC; AEAD (GCM) would be simpler but CBC+HMAC is acceptable. | `BackupCrypto.kt:52` (encrypt), `:88` (decrypt); key length 32 bytes from `:31` |
| IV randomness | 16 random bytes from `SecureRandom`, fresh per encryption, stored in clear after the salt. Correct for CBC. | `BackupCrypto.kt:42-44`, `:52` |
| KDF | `PBKDF2WithHmacSHA256`, **200 000 rounds**, 512-bit output split: bytes 0-31 = AES key, 32-63 = HMAC key. 16-byte random salt per file. Matches OWASP guidance. | `BackupCrypto.kt:26` (ROUNDS), `:28-32` (`keys()`), `:43` (salt) |
| HMAC verify | **Constant-time**: `MessageDigest.isEqual(mac.doFinal(), tag)` before any decryption. | `BackupCrypto.kt:78-86` (verify), `:86` (isEqual) |
| Encrypt-then-MAC | **Yes, correct.** The MAC wrapper (`macOut`, :47-50) covers `MAGIC‖salt‖iv‖ciphertext`; tag is appended last (:59). On restore the MAC is verified over everything *before* the ciphertext is touched (:80-86), so a damaged/wrong-key file fails cleanly. | `BackupCrypto.kt:46-59` |
| Error handling | Single `WrongPassword` exception conflates "wrong password", "damaged file" and "truncated file" (:100, thrown at :77, :83, :86, :104). Acceptable UX-wise (message says so) but makes corruption indistinguishable from a bad password. Short reads mid-stream also map to `WrongPassword` (:83, :104). | `BackupCrypto.kt:77,83,86,100,104` |

Weaknesses / notes (no severity beyond "low", none blocking):

- **Password material not zeroed inside `BackupCrypto`.** The `PBEKeySpec`/derived key bytes are never cleared;
  callers do clear their `CharArray` (`BackupRestorePreference.kt:131`, `AutoBackup.kt:52,88`), but the 512-bit
  KDF output `bytes` (`BackupCrypto.kt:30-31`) survives until GC. Minor.
- `AutoBackup.turnOn` does `String(password).toByteArray()` (`AutoBackup.kt:48`) — an intermediate `String` copy
  that cannot be zeroed, then fills the caller's array (:52). Minor.
- `decrypt` re-opens the URI **three times** (`BackupCrypto.kt:64` takes `open: () -> InputStream`; passes at :68,
  :80, :89) because SAF streams may not be seekable. Pass 1 reads the entire file just to size it (:73, `skipAll`
  :106). Costs time on large backups but is correct and robust against non-seekable streams.
- No cap on the plaintext/ciphertext size during encrypt/decrypt (see 3.2 zip-bomb note).
- `extraPrefs` (:115-120) and `prefsForEntry` (:122-130) — the restore side of "extra" prefs rejects names
  containing `..` (:124), so pref-file names cannot escape `shared_prefs`.

### 3.2 Backup/Restore & `AutoBackup.kt` — scope, destination, unzip safety

**What is backed up** (`writeBackupZip`, `BackupRestorePreference.kt:394-439`):

| Data | Included? | Evidence |
|---|---|---|
| Files matching `backupFilePatterns` | Yes | `BackupRestorePreference.kt:331-343` |
| — personal dictionaries (`dicts/**/user.dict`) | Yes | pattern at `:334` |
| — clipboard **files** (`clipboard/.*`) | Yes | pattern `:339`; files live in `File(filesDir, "clipboard")` (`ClipboardDao.kt:288`) |
| — clipboard **text** (DB table) | Yes | `heliboard.db` is zipped whole (`:418-425`); `CLIPBOARD` table (`ClipboardDao.kt:258`) |
| — blacklists, custom layouts, user history, custom font/emoji font, custom background, `design_background.png`, sticker packs | Yes | patterns `:332-333,335-338,341-342` |
| Main prefs + credential-encrypted prefs (JSON) | Yes | `preferences.json` `:426-428`, `protected_preferences.json` `:429-431` |
| **MCP server Bearer key** | Yes — `open_keyboard_mcp_server` prefs → `extra_prefs` | `KeyboardMcpServer.kt:31,42-46`; extra-prefs mechanism `BackupRestorePreference.kt:432-437` + `BackupCrypto.kt:115-120` |
| **MCP client tokens** (`Bearer` per server) | Yes — stored in main wrapped prefs JSON | `McpServers.kt:23,32-39` |
| **KLIPY API key** | Yes — `stickers_gifs` prefs → `extra_prefs` | `Media.kt:26,440` (prefs name), key access `GifSetupActivity.kt:131` |
| **AcoustID API key** | Yes — `music` prefs → `extra_prefs` | `AcoustId.kt:27-28` |
| Per-app profile store (`open_keyboard_app_profiles`) | Yes — `extra_prefs` | `AppProfiles.kt:38`; not in the exclusion list (`BackupCrypto.kt:116-119`) |
| Auto-backup's own prefs (wrapped password) | **No — deliberately excluded** | `AutoBackup.kt:24` ("left out of backups"), exclusion at `BackupCrypto.kt:118` |
| Voice models (too big) | No — kept on restore | comment + rename `BackupRestorePreference.kt:215-216` |
| Chat/music/image-maker prefs (O-Board additions) | Yes via `extra_prefs` | mechanism above; prefs excluded only if `WebView*`, main prefs, or AutoBackup's own (`BackupCrypto.kt:118-119`) |

Privacy consequence: an **unlocked** backup (`No password` → `.zip`, `BackupRestorePreference.kt:351-352`)
contains clipboard history, personal dictionary, all API keys and the full settings tree **in the clear**;
a locked backup (`.okbackup`) encrypts all of it (3.1). The weekly backup is always locked
(`AutoBackup.kt:87` → `BackupCrypto.encrypt`).

**Where backups are written:**

- Manual backup: SAF `ACTION_CREATE_DOCUMENT` (`BackupRestorePreference.kt:353-356`) — the user chooses; can be
  internal app storage, shared external storage, or a cloud provider (the UI explicitly suggests Google Drive,
  `:69-70`). Written via `contentResolver.openOutputStream(uri)` (`:119,124`).
- Weekly backup: one user-picked file, `OBoard_weekly_backup.okbackup` default name
  (`BackupRestorePreference.kt:461-463`); persistable read+write URI permission taken at setup
  (`AutoBackup.kt:46`), released on turn-off (:57-58); each run overwrites with mode `"wt"` (`AutoBackup.kt:87`).
  So the destination is **external/shared as far as the app is concerned** — it is whatever provider the user
  picked, not app-private storage.
- Temp plaintext files are internal cache only and deleted after use: `backup-plain.tmp`
  (`BackupRestorePreference.kt:116,130`), `auto-backup-plain.tmp` (`AutoBackup.kt:83,90`),
  `restore-plain.tmp` (`:162,210`). Note the plaintext zip exists on disk **before** encryption
  (`BackupRestorePreference.kt:119-125`), so during a locked manual backup an unencrypted copy briefly exists
  in cache.

**Restore safety (zip handling):**

| Check | Verdict | Evidence |
|---|---|---|
| Zip-slip guard | **Present for file entries.** `restoreEntryToDir` canonicalises target and requires it to be inside the base dir. | `BackupRestorePreference.kt:317-326` |
| Guard coverage | File-pattern entries go through the guard (:173, :179). Fixed-name entries (`heliboard.db`, `preferences.json`, `protected_preferences.json`) write to fixed paths — inherently safe (:183-204). `extra_prefs*` entries resolve through `prefsForEntry`, which rejects `..` (`BackupCrypto.kt:124`). | as cited |
| Edge case | `restoreEntryToDir` allows `canonicalTarget == canonicalBase` (`:321` uses `!=` only as a disqualifier), i.e. an entry naming the base dir itself would fall through to `copyStreamToNewFile` on a directory and throw — harmless, caught by the outer try (:222). | `BackupRestorePreference.kt:317-326` |
| **Unbounded unzip** | **No cap** on per-entry or total decompressed size: `copyStreamToNewFile`/`copyStreamToOtherStream` copy in 1 KiB chunks forever (`FileUtils.java:63-80`); the restore loop has no total-size budget (:165-208). A zip bomb can fill internal storage before failing. Low–medium severity: the input is a user-picked file (usually the user's own backup), not untrusted network content. | `FileUtils.java:63-80`, `BackupRestorePreference.kt:165-208` |
| Decrypt-then-unzip | Locked files are fully decrypted to `restore-plain.tmp` first (`:163`), so the same unbounded-unzip note applies to the decrypted size too; MAC verification happens before decryption (`BackupCrypto.kt:86`), so garbage never reaches the unzip stage. | as cited |
| Failure rollback | On any exception, old `filesDir`/prefs are restored (:222-254); restore listener paused during the operation (:168, resumed :262). Good. | as cited |
| Restore replaces whole data dir | `filesDir` renamed aside then rebuilt from the zip (:154-159). Because `defaultToDeviceProtectedStorage="true"` (manifest :43), `ctx.filesDir` and `DeviceProtectedUtils.getFilesDir` are the **same** directory, so the `unprotected/` prefix split is effectively a no-op: `writeBackupZip` walks the same dir twice (:396-401) and matching files appear twice in the zip (once bare, once under `unprotected/`), restoring onto the same location. Harmless but duplicated work/entries. | `BackupRestorePreference.kt:154-159,170-177,396-401,413`; `DeviceProtectedUtils.java:61-63`; manifest :43 |

**`AutoBackup` specifics:**

- Password at rest: AndroidKeyStore AES-GCM key (`AutoBackup.kt:36-43`), ciphertext+IV base64 in prefs (:47-51),
  `GCMParameterSpec(128, iv)` on read (:63-68). Key is hardware/TEE-backed where available; the password never
  enters any backup file.
- Scheduling: `maybeRun` on every IME start from the main thread (`LatinIME.java:826` → `AutoBackup.kt:71-75`),
  gated by a 7-day `WEEK` check (:26,:73). `running` is `@Volatile` (:27) but the
  check-then-set at :72/:78 is not atomic — two rapid IME starts could in principle both pass; impact is at most
  a duplicated backup. Low.
- Error handling: failures are logged and retried "tomorrow" by rolling `last` back (:92-95); a lost password is
  reported as an error string (:85). Callback is posted to the main looper (:97).
- Turn-off clears prefs and deletes the keystore entry (:56-61). Clean.

### 3.3 `AppProfiles.kt` / `AppProfilesActivity.kt`

**Storage:** one `SharedPreferences` file `open_keyboard_app_profiles` in **device-protected** storage
(`AppProfiles.kt:38,49-52`), keys `"<package>|<key>"` (:53), values only overridden settings; global keys are
never stored per-app (:56-62). It is wrapped into the normal prefs object at
`DeviceProtectedUtils.java:20-27` (cached singleton, `AppProfiles.wrap` :136-137). The store is included in
backups via `extra_prefs` (3.2). Device-protected means it is readable before user unlock (directBoot) —
consistent with `directBootAware="true"` (manifest :44).

**Main-thread I/O:**

- `AppProfilesActivity.kt:46` — `remember(tick) { AppProfiles.apps(this) }` reads **all** keys of the store on
  the main thread during composition; per-app `summary` (:65) and `clear` (:67) also run on main. Fine for a
  small store; would matter if thousands of apps were customised.
- `AppProfiles.show` (`AppProfiles.kt:243-329`) runs on the IME main thread and reads prefs/PM labels/icons
  (:245-253) — one-shot overlay, acceptable.
- `onStartInput`/`languageFor` (`LatinIME.java:828,840`) run per field focus on the IME main thread; each does
  a couple of prefs reads (`AppProfiles.kt:94-100,201-215`). SharedPreferences reads are in-memory after first
  load, so this is cheap.

**Race conditions / thread-safety:**

| Item | Detail | Evidence |
|---|---|---|
| `active`/`editing` are `@Volatile` but `target` reads both non-atomically | `get() = active ?: editing` — a change between the two reads can momentarily misroute; all mutators run on the IME/Settings main thread, so exposure is tiny. | `AppProfiles.kt:43-46` |
| `storeCache`, `wrapped`, `lastUsed`, `languageBefore` not volatile | `storeCache`/`wrapped` (:48-52, :134-137) can be created twice under a race (benign, same object semantics); `lastUsed`/`languageBefore` (:101, :192) are main-thread-only in practice. | as cited |
| Listener forwarding reads `target` at notification time | `Wrapper` registers a forward listener that filters by `"${target}\|"` **when the notification fires** (:162-166), while `WrapEditor` captures the target at `edit()` time (:157). If the target app changes between a write and its notification, the change can be attributed to the wrong app's listeners. Low impact (UI-only listeners). | `AppProfiles.kt:157,162-166` |
| `WrapEditor.clear()` clears only the base store | Per-app overrides survive a "clear" (:185) — appears intentional, but worth a comment; `commit/apply` write own-then-base with no cross-store atomicity (:186-187), so a crash mid-write could leave base and profile store inconsistent. | `AppProfiles.kt:185-187` |
| Process boundary | All of the above lives in one process (IME == settings app), so there is no IPC race; the only background threads (backup executor) touch the store only via `BackupCrypto.extraPrefs`, which uses raw `getSharedPreferences`, not the wrapper (`BackupCrypto.kt:118-119`). | as cited |

### 3.4 `settings/` screens & manifest

**Exported components relevant to this area** (`AndroidManifest.xml`):

| Component | Exported | Lines | Note |
|---|---|---|---|
| `SettingsActivity` | **true** (LAUNCHER) | :86-95 | Reachable from any app; shows the whole settings tree. Intents accepted: `open_screen`, `custom_app`, `spellchecker`, ACTION_VIEW dict URIs (`SettingsActivity.kt:80,100,165-172`). |
| `SettingsActivity2` | **true** | :329-341 | Duplicate host for the app-icon-less launch case (`SettingsActivity.kt:262-263`); VIEW intent for `.dict` files. |
| `SpellCheckerSettingsActivity` | **true** | :343-350 | Spellchecker subset screen. |
| `ModelProvider` | **true** | :297-303 | Outside settings but grants file access to voice models. |
| `AppProfilesActivity` | false | :311-314 | Good — not reachable by other apps. |
| `ClipboardContentProvider` | false, `grantUriPermissions` | :392-399 | Clipboard files shared only via granted URIs. |
| `GestureFileProvider` | false | :403-409 | Gesture data sharing via granted URIs. |

No exported receiver/service/provider inside `settings/` itself. **No `PendingIntent`, `AlarmManager` or
custom `BroadcastReceiver` anywhere under `settings/`** (verified by grep; the only match is
`SystemBroadcastReceiver.toggleAppIcon` usage at `AdvancedScreen.kt:184`). Weekly backup scheduling is
IME-start-driven, not alarm-driven (3.2).

**Application-level attributes with privacy/security relevance:**

- `usesCleartextTraffic="true"` (:40) — allows HTTP for online lookups (music/lyrics/MCP); not settings-specific but noted.
- `allowBackup="true"` (:42) — Android's own auto-backup copies app data **in addition** to O-Board's backup;
  combined with `defaultToDeviceProtectedStorage` this means device-protected prefs are included. Users relying
  solely on O-Board backups should know cloud transfer includes this second path.
- `defaultToDeviceProtectedStorage="true"` (:43) + `directBootAware="true"` (:44) — all app storage is
  device-encrypted (Direct Boot); this is what makes the restore `unprotected/` split a no-op (3.2).

**Huge files (>400 LOC in this area):** `BackupRestorePreference.kt` (474), `GestureDataScreen.kt` (753),
`ReviewScreen.kt` (534), `SubtypeScreen.kt` (506), `DesignScreen.kt` (593), `PluginsScreen.kt` (406).
`BackupRestorePreference.kt` mixes UI, zip writer, restore engine, password dialog and the weekly-backup
preference in one file — the main refactor candidate if this area grows further.

**Duplicated logic:**

- `SettingsActivity2` is a deliberate one-line subclass duplicate (`SettingsActivity.kt:262-263`).
- Error reporting uses a `"b"`/`"r"` string-prefix convention instead of typed errors
  (`BackupRestorePreference.kt:100-106,127,253`) — fragile but contained.
- Prefs rollback maps are re-written inline for main and protected prefs (`BackupRestorePreference.kt:227-252`).
- `writeBackupZip` walks `filesDir` and the device-protected files dir separately (:396-401) although they are
  the same directory under `defaultToDeviceProtectedStorage` (3.2).
- Settings-listening pause/resume around restore is hand-rolled (:168, :262) rather than tied to lifecycle.

**Main-thread I/O hot spots found:**

| Location | What | Lines |
|---|---|---|
| `SettingsActivity.kt:102-103` | `runBlocking` awaiting `ComposeView` creation + all init jobs on main | :102-103 |
| `SettingsActivity.kt:224-245` | `saveCrashReports` zips and deletes crash files on the caller (main) thread | :224-245 |
| `DesignScreen.kt:244` | `loadMyDesigns` (file read) inside `remember` | :200-201, :244 |
| `DesignScreen.kt:247` | `loadPicture` → `BitmapFactory.decodeFile` inside `remember` | :211, :247 |
| `AppProfilesActivity.kt:46,65,67` | whole-store read + per-app summary/clear on main | as above |
| `BackupRestorePreference.kt:135,259` | `CountDownLatch.await()` blocks main while the KEYBOARD executor works | :113-135, :149-259 |
| `BackupRestorePreference.kt:143` | `isLocked` opens the picked URI on main thread | :143 |

### 3.5 Existing tests

`app/src/test/` contains **27 Kotlin test files** (Robolectric/JUnit); there is **no `app/src/androidTest`**.

- **Zero tests** touch Settings UI, Backup/Restore, `BackupCrypto` or `AppProfiles`: grep for
  `Backup|AppProfiles|Crypto` across `app/src/test/**` returns no matches.
- Nearest coverage is incidental: `SubtypeTest.kt` (subtype serialisation used by AppProfiles' language
  handling), `latin/InputLogicTest.kt` / `StringUtilsTest.kt` etc. match the word "settings" only in passing.
- Consequence: the crypto round-trip (encrypt→decrypt, wrong-password, tampered-tag), the zip-slip guard,
  `backupFilePatterns` matching and the AppProfiles wrapper redirection are all **unverified by automation**.
  `BackupCrypto` and `AppProfiles` are plain JVM-friendly objects, so unit tests are cheap to add
  (Robolectric already in use). This is the single biggest quality gap found in this area.

## 4. Summary of findings

| # | Finding | Severity | Evidence |
|---|---|---|---|
| 1 | No unit tests for crypto/backup/restore/AppProfiles | Medium (quality) | §3.5 |
| 2 | Restore unzip has no decompressed-size cap (zip-bomb exposure on user-picked files) | Low–Medium | `BackupRestorePreference.kt:165-208`, `FileUtils.java:63-80` |
| 3 | Unlocked `.zip` backups carry clipboard, dictionaries and all API keys in clear (documented trade-off; locked path is solid) | Info/Low | `BackupRestorePreference.kt:351-352`, §3.2 |
| 4 | `unprotected/` split is a no-op under `defaultToDeviceProtectedStorage`; files are walked and zipped twice | Low (correctness/size) | manifest :43, `BackupRestorePreference.kt:396-401,413` |
| 5 | AppProfiles listener forwarding can misattribute changes if `target` changes mid-notification; non-atomic `target` read | Low | `AppProfiles.kt:46,157,162-166` |
| 6 | Main-thread I/O: settings init `runBlocking`, crash-report zip, DesignScreen bitmap decode, AppProfilesActivity store read, backup/restore latch waits | Low (UX) | §3.4 table |
| 7 | Licence headers missing on `preferences/ListPreference.kt` and `screens/SubtypeScreen.kt`; `dialogs/ThreeButtonAlertDialog.kt` carries a dual Apache-2.0 AND GPL-3.0-only header (GPL-compatible) | Low (compliance) | first lines of each file |
| 8 | Password-derived key bytes not zeroed inside `BackupCrypto`; `String(password)` copy in `AutoBackup.turnOn` | Low | `BackupCrypto.kt:30-31`, `AutoBackup.kt:48` |
| 9 | `WrongPassword` conflates wrong password / damaged / truncated files | Info | `BackupCrypto.kt:77,83,86,100` |
| 10 | Weekly backup depends on the keyboard being opened (no AlarmManager/WorkManager) — acceptable by design, but a stale "last backup" can persist if the IME is never opened | Info | `LatinIME.java:826`, `AutoBackup.kt:71-75` |

**What is solid:** encrypt-then-MAC with constant-time verification and 200k-round PBKDF2-SHA256
(`BackupCrypto.kt:26-32,46-59,86`); fresh SecureRandom salt+IV per file (:42-44); zip-slip guard on all
file entries (:317-326) plus `..` rejection for pref entries (`BackupCrypto.kt:124`); full rollback on failed
restore (`BackupRestorePreference.kt:222-254`); AndroidKeyStore-wrapped auto-backup password with clean
turn-off (`AutoBackup.kt:36-68`); no exported settings components beyond the intended activities; no
`PendingIntent`s; AppProfilesActivity and both file providers unexported.