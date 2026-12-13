# App 2 (Settings & Backup) — Test Plan & Refactor Drafts (LIGHT prep, read-only)

Prepared 2026-12-13. Read: `docs/quality/settings-backup-map.md` + the 4 named source files, with line
numbers verified against `FileUtils.java`, `DeviceProtectedUtils.java`, `LatinIME.java`, manifest. Read-only.

## 1. Job 2b — Safety-net unit tests (`SettingsBackupUnitTest.kt`)

Testable surfaces (all JVM/Robolectric-friendly; no androidTest needed):

- `BackupCrypto.kt`: `encrypt` :41, `decrypt` :64, `isLocked` :34, `extraPrefs(ctx)` :115,
  `prefsForEntry(ctx, entry)` :122. All public. Robolectric `Context` works; for :115 drop fake
  `*.xml` into `shared_prefs` (it uses raw `getSharedPreferences`, :118-119).
- `AutoBackup.kt`: `isOn` :31, `lastBackup` :32, `lastError` :33, `fileName` :34, plus `maybeRun` :71 /
  `runNow` :77 guard early-returns. Caveat: `key()` :36 needs `AndroidKeyStore` (not fully supported by
  Robolectric) — test prefs functions + guard paths (no file → `runNow` returns at :79), not full runs.
- `BackupRestorePreference.kt`: `restoreEntryToDir` :317 (private → see table), `backupFilePatterns` :331
  (private → see table), `writeBackupZip` :394 (already `internal`; Robolectric-testable; it writes
  pattern-matched files + prefs JSON + `extra_prefs*`; `ctx.prefs()` goes through `AppProfiles.wrap`, fine).
- `AppProfiles.kt`: `setCustom` :66, `clear` :72, `apps` :80, `wrap`/`Wrapper` :136/:139, global-key
  bypass `isGlobal` :61, `onStartInput` :94, `onSettingsShown/Hidden` :109/:119. Device-protected store
  works via Robolectric `createDeviceProtectedStorageContext()` (:50).

Visibility changes needed (minimal diff, total 2 lines; optional 3rd):

| File:line | Change | Why |
|---|---|---|
| `BackupRestorePreference.kt:317` | `private fun restoreEntryToDir` → `internal fun` | zip-slip tests |
| `BackupRestorePreference.kt:331` | `private val backupFilePatterns` → `internal val` | pattern tests |
| (optional) `BackupRestorePreference.kt:296` | `readJsonLinesToSettings` → `internal` | only if testing directly; otherwise covered indirectly via `writeBackupZip` round-trip |

No visibility change needed in `BackupCrypto` (all tested members public; `keys()` :28 covered by
round-trip) or `AppProfiles` (`wrap` public reaches private `Wrapper`).

Concrete test cases (18):

1. `encrypt`→`decrypt` round-trip: bytes identical (small payload, e.g. "hello" 5 bytes).
2. Round-trip of empty file (0-byte plaintext) succeeds; `decrypt` produces empty file.
3. Round-trip of payload spanning multiple 64 KiB blocks (e.g. 200 KiB) — exercises CBC block loop :93-96.
4. `decrypt` with wrong password throws `WrongPassword` (:100).
5. Tampered HMAC tag: flip last byte of file → `WrongPassword` (tag mismatch :86).
6. Tampered ciphertext: flip a byte mid-body → MAC fails → `WrongPassword` (encrypt-then-MAC, :80-86).
7. Truncated ciphertext (remove 10 bytes before tag) → `WrongPassword` (short read :83).
8. File shorter than MAGIC+salt+iv+tag (`bodyEnd < MAGIC.size+32`) → `WrongPassword` (:77).
9. `isLocked`: true for encrypted file, false for plain zip, false for empty stream, false for
   partial 5-byte header (:34-39).
10. Two `encrypt` runs of same plaintext produce different bytes (fresh salt+IV, :42-44).
11. `extraPrefs` excludes main prefs (`<pkg>_preferences`), `AutoBackup.PREFS`, `WebView*` (:118-119).
12. `prefsForEntry("extra_prefs/foo.json")` → prefs named `foo`; `extra_prefs_dp/` → device-protected
    context; unknown prefix / empty leaf → null (:122-130).
13. `prefsForEntry` rejects `..` in leaf (`extra_prefs/a..b.json` → null, :124). Note: only the leaf
    after `substringAfterLast('/')` is checked, so `extra_prefs/../../x.json` passes — document, don't fix silently.
14. `restoreEntryToDir` accepts nested `dicts/a/user.dict` → file created with zip content, true (:317-326).
15. `restoreEntryToDir` rejects zip-slip `../evil.txt`, `a/../../evil.txt` → false, nothing written outside base.
16. `restoreEntryToDir` entry naming the base dir itself — currently true (copies onto directory);
    after 2c hardening expect false. Assert hardened behavior.
17. `backupFilePatterns`: matches `clipboard/x.txt`, `dicts/a/b/user.dict`, `custom_font`,
    `sticker-packs/s.zip`, `design_background.png`; rejects `notes.txt`, `dicts/a/b/other.dict`,
    `layouts/x.txt` (:331-343).
18. `AppProfiles`: after `setCustom(true)`, wrapper `edit().putInt().apply()` stores `<pkg>|<key>`,
    wrapper `getInt` reads it back, base unchanged; a **global key** (e.g. `PREF_ENABLED_SUBTYPES`)
    writes to base only (:176-177, :56-62); `clear(pkg)` removes overrides and resets `active` (:72-78);
    `apps()` lists only custom apps, sorted (:80).

## 2. Job 2c — Security & correctness hardening (exact locations)

- **Zip-bomb / decompressed-size cap** — `BackupRestorePreference.kt`:
  - Per-entry cap: inside `restoreEntryToDir` :317-326, replace `FileUtils.copyStreamToNewFile(zip, file)`
    (:324) with a size-capped copy (e.g. 256 MiB/entry). `FileUtils.copyStreamToOtherStream`
    (`FileUtils.java:73-80`) has no cap — don't change it globally (other callers share it); cap locally.
  - Total cap: in the restore loop `BackupRestorePreference.kt:165-208` accumulate decompressed bytes
    across all entries (incl. `heliboard.db` copy :185 and `zip.readBytes()` :191/:197/:201), abort past ~1 GiB.
  - Reject `canonicalTarget == canonicalBase`: condition at :321 currently disqualifies only
    `!=` + non-prefixed paths, so equality falls through to copy-on-directory. Change to require
    `canonicalTarget.path.startsWith(canonicalBase.path + File.separator)`.
- **Zeroing key material** — `BackupCrypto.kt:28-32` (`keys()`): hold the `PBEKeySpec` in a local,
  call `clearPassword()` on it after `generateSecret` (:29-30), and zero the 64-byte `encoded` array
  (`bytes`) after both `SecretKeySpec`s are built (:31). Callers already zero their own arrays
  (`BackupRestorePreference.kt:131`, `AutoBackup.kt:52,88`).
- **Atomic `running` guard** — `AutoBackup.kt`: `@Volatile private var running` :27 →
  `private val running = AtomicBoolean(false)`; replace check-then-set at :78/:81 with
  `running.compareAndSet(false, true)` (or `getAndSet` + early return), reset at :96 with
  `running.set(false)`. Also closes the `maybeRun` :72 → `runNow` :78 double-check race.
- **Duplicate dir walk** — `writeBackupZip`, `BackupRestorePreference.kt:396-404`:
  `ctx.filesDir` (:397) and `DeviceProtectedUtils.getFilesDir(ctx)` (:400) are the SAME directory
  (`AndroidManifest.xml:43 defaultToDeviceProtectedStorage="true"`; `DeviceProtectedUtils.java:61-63`),
  so files are walked twice and appear in the zip both bare and under `unprotected/` (:411-417).
  Guard: if `filesDir.canonicalFile == protectedFilesDir.canonicalFile`, skip the second walk (and
  its `unprotected/`-prefixed entries).
- Edge cases / callers affected:
  - `writeBackupZip` callers: `AutoBackup.runNow` (`AutoBackup.kt:86`) and `backupLauncher`
    (`BackupRestorePreference.kt:121`). Restore handles both bare and `unprotected/` entries
    (:170-181), so dropping duplicates is backward-compatible with old backups (old ones still restore).
  - Under Robolectric, `filesDir` vs dp-filesDir may or may not coincide — keep the canonical-path
    comparison so the guard is self-adapting.
  - Total-cap abort must land inside the existing try/catch rollback (:222-254) so the old filesDir is restored.
  - `copyStreamToNewFile` also used for `heliboard.db` (:185) — cap that path too or the total cap is bypassable.

## 3. Job 2d — Small refactor (optional, low risk)

- `AppProfiles.kt` thread-safety:
  - `target` snapshot: `AppProfiles.kt:46` (`get() = active ?: editing`) reads two `@Volatile` fields
    non-atomically (:43, :45). Low-risk fix: one `@Volatile private var snapshot` updated by mutators
    (`setCustom` :66, `clear` :72, `onStartInput` :94, `onSettingsShown/Hidden` :109/:119); **risky-ish**
    (5 mutators touched) — optional, exposure is tiny (all mutators on IME/Settings main thread).
  - Volatile fields: `storeCache` :48, `wrapped` :134 non-volatile, benign double-creation race —
    adding `@Volatile` to both is a 2-line zero-risk change; do it. `lastUsed` :101, `editingOwner` :102,
    `languageBefore` :192 are main-thread-only — leave.
  - Listener attribution: forward listener filters `"${target}|"` at notification time (:162-166) while
    `WrapEditor` captures target at `edit()` time (:157) — target change mid-notification misattributes
    UI listener events. **Leave** (UI-only; prefix filter already limits damage).
- `BackupRestorePreference.kt` small cleanup: extract the restore-entry copy as an internal helper
  with a size limit, e.g. `internal fun copyEntryCapped(zip: ZipInputStream, target: File, capBytes: Long): Boolean`,
  called from `restoreEntryToDir` (:317-326). This IS the per-entry zip-bomb cap from 2c, so fold it
  into that job rather than duplicating work.
- **Leave untouched (risky):** `WrapEditor.clear()` clearing only base (:185) — looks intentional;
  `commit/apply` own-then-base ordering (:186-187); `languageFor`/`languageBefore` restore logic
  (:192-215); the restore rollback block (:222-254); the `"b"`/`"r"` error-prefix convention
  (:100-106) — contained, retyping it is churn.