# Build Prep — App 2 (Settings & Backup) summary

## What changed
- `tasks/prep-app2-settings-backup-summary.md` (new) — light, read-only prep deliverable:
  test plan for `SettingsBackupUnitTest.kt` (Job 2b), hardening locations (Job 2c), refactor drafts (Job 2d).
- No source files modified. No Gradle run. No commits to source branches.

## Gates
- Read-only job: no compile/lint/test gates applicable (no source changed).
- Deliverable line-count gate: kept under 120 lines (verified with `find /c /v ""` after trims).
- Line numbers in the deliverable were verified against the actual files via findstr
  (`restoreEntryToDir` :317, `backupFilePatterns` :331, `writeBackupZip` :394 already `internal`,
  `BackupCrypto.keys` :28, `AutoBackup.running` :27/:78/:81/:96, manifest :43).

## Tests changed
- None. (Job 2b will add `SettingsBackupUnitTest.kt`; requires making
  `BackupRestorePreference.kt:317 restoreEntryToDir` and `:331 backupFilePatterns`
  `private` → `internal` — 2-line diff, flagged in the summary.)

## Unsure / flags for the build agent
- `AutoBackup.key()` uses `AndroidKeyStore` — not fully supported under Robolectric; only
  prefs-level and guard-path tests are safe without instrumentation.
- `BackupCrypto.prefsForEntry` checks `..` only in the leaf name after `substringAfterLast('/')`;
  traversal-shaped entries collapse to a safe leaf. Recommend documenting, not "fixing".
- `AppProfiles` `target` snapshot refactor touches 5 mutators — optional; the `@Volatile` additions
  on `storeCache`/`wrapped` are the safe subset.
- Zip-bomb cap interacts with the restore rollback path (:222-254) — the cap-abort must throw
  inside the existing try so rollback runs.