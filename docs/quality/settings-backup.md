# Quality Report — App 2: Settings, Backup & App Profiles

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `fc0923a` (Job 2b tests), `16978ac` (Job 2c hardening)
- **Unit tests added:** **+39 tests** (`SettingsBackupUnitTest` 28, `SettingsBackupHardeningTest` 11) — 0 failures.

## What Was Weak (from `docs/quality/settings-backup-map.md`)
1. **Zero unit tests** for `BackupCrypto` (PBKDF2-SHA256 200k + AES-CBC + HMAC-SHA256), `AutoBackup`, `BackupRestorePreference`, and `AppProfiles`.
2. **Security — unbounded zip restore (zip-bomb):** `restoreEntryToDir` and preferences reads copied zip streams without per-entry or total decompressed size caps, and accepted entries resolving to the base directory itself (`"."` / `""`).
3. **Security — key material lifetime & `prefsForEntry` path check:** `BackupCrypto` did not zero derived PBKDF2 key bytes / `PBEKeySpec` after building keys; `prefsForEntry` only checked the leaf for `..`, not intermediate path segments.
4. **Concurrency & duplication bugs:** `AutoBackup.running` had a check-then-set race (`@Volatile Boolean`) and non-daemon thread; `AppProfiles.storeCache` and `wrapped` lacked `@Volatile`; `writeBackupZip` walked the same directory twice when `filesDir` and `protectedFilesDir` canonicalized equal.

## Security Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Zip-bomb on backup restore | Added `copyStreamCapped` & `readBytesCapped` enforcing `MAX_ENTRY_BYTES` (256 MiB), `MAX_TOTAL_BYTES` (1 GiB), and `MAX_PREFS_BYTES` (16 MiB) across DB, prefs, and dir entries; overflow triggers existing `catch` rollback | `BackupRestorePreference.kt:169-224, :320-375` |
| Base-dir entry & zip-slip | `restoreEntryToDir` now rejects `canonicalTarget == canonicalBase` (`"."`/`""`) and escaping paths with `-1L` without opening a stream; `BackupCrypto.prefsForEntry` rejects `..` anywhere in the path | `BackupRestorePreference.kt:357-369`, `BackupCrypto.kt` |
| Derived key bytes left in RAM | `BackupCrypto` clears `PBEKeySpec` in `finally` and zeroes the 64-byte derived key buffer right after constructing AES + HMAC `SecretKeySpec`s | `BackupCrypto.kt` |
| Check-then-set race in `AutoBackup` | Replaced `@Volatile var running` with `AtomicBoolean` (`compareAndSet(false, true)` + `running.set(false)` in `finally`) on a daemon thread | `AutoBackup.kt:28, :78-105` |
| Thread-visibility & duplicate dir-walk | Added `@Volatile` on `AppProfiles.storeCache` & `wrapped`; skipped duplicate `protectedFilesDir` walk when both dirs canonicalize equal (old backups with `unprotected/` still restore cleanly) | `AppProfiles.kt:48, :134`, `BackupRestorePreference.kt:458-476` |

## What Is Left (Low-Risk / Follow-Ups)
- **Windows-only regex escape in `backupFilePatterns`:** `UserHistoryDictionary` pattern uses `File.separator` inside a regex string (harmless on Android Linux `/`, fails only on Windows `\`); left untouched to avoid changing backup path matching without a dedicated migration check.
- **Unprotected/protected split cleanup:** Restore still accepts both bare and `unprotected/` entries for backwards compatibility with older backups.

## Lessons for Jarrod
1. **Your crypto design was already solid:** `BackupCrypto` used encrypt-then-MAC with PBKDF2-SHA256 (200k rounds) and fresh random salt+IV — our tests verified tamper detection on both ciphertext and HMAC tag. Zeroing key material in `finally` simply tightens the remaining window.
2. **Always cap decompressed bytes, not just compressed file size:** A tiny 50 KB zip can decompress to gigabytes; `copyStreamCapped` + a running total budget stops zip bombs cleanly and rolls back to the pre-restore state.
3. **Characterisation tests pay for themselves immediately:** Writing `SettingsBackupUnitTest` caught a latent edge case with base-dir zip entries and gave us 39 automated checks covering crypto, restore, and `AppProfiles`.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted `internal fun putAllFromMap(editor, map)` in `app/src/main/java/helium314/keyboard/settings/preferences/BackupRestorePreference.kt`, replacing the two identical `when (value)` rollback loops in `doRestore`'s error handler (`oldPrefs` and `oldProtectedPrefs`). Added 1 unit test (`putAllFromMapWritesAllSixValueTypes`) in `SettingsBackupUnitTest.kt`; all 40/40 settings tests passed before and after.
- **Lessons for Jarrod:**
  1. **Single rollback path:** Both normal and device-protected SharedPreferences now share one typed-copy helper, so future preference types only need to be updated once.
  2. **Pure helpers are easy to pin:** Extracting a 12-line map-copy helper out of a UI/file-I/O function let us unit-test all 6 SharedPreferences types (including mixed-type set filtering) directly without needing a full restore UI.
