# Build Prep — Refactor Planning Part 2 (Apps 1–4) summary

## What changed
- Added `tasks/prep-refactor-apps-1-to-4-summary.md` (76 lines) — one focused,
  zero-behaviour-change refactor job per App 1–4, each with exact files, line
  ranges, guard test class and risk = low:
  1. App 1 Open Hub — `KeyboardMcpServer.kt` `call()` write/rewrite duplicated
     slot/model-check/timeout blocks → single private `generateWithSlot` helper.
  2. App 2 Settings/Backup — `BackupRestorePreference.kt` `doRestore` duplicated
     prefs-restore `when` blocks → single private `putAllFromMap(editor, map)`.
  3. App 3 Keyboard Core — triple-duplicated `ime()`/`dp()`/`Root` view helpers
     in `FancyText.kt` / `AppProfiles.kt` / `MyInfo.kt` → one internal helper
     set; plus dead `chip()`/`SHOW_CHIP` deletion and `MyInfo` tail fold.
  4. App 4 Voice Typing — `VoiceInputController.kt` `listen()` (~192 lines)
     recording-init block → private `openRecord(source): AudioRecord?` (verbatim move).
- No source code modified. No Gradle run (read-only planning job).

## Gates
- Read-only job: compile / lint / unit-test gates not applicable.
- Deliverable line-count gate: `find /c /v ""` → 76 lines (< 80 cap). PASS.
- All cited line ranges verified by reading the source files this session.
- Guard-test coverage verified by reading the test classes:
  `KeyboardMcpServerHardeningTest`, `SettingsBackupUnitTest`,
  `SettingsBackupHardeningTest`, `KeyboardCorePrivacyTest`, `VoiceUnitTest`,
  `VoiceHardeningTest`.

## Tests changed
- None. No source or test edits in this job.

## Unsure / flags for the build agent
- `doRestore` (App 2) has no direct unit test (UI flow); the proposed helper is
  a pure map copy — optional small pin test suggested in the prep summary.
- `VoiceInputController.listen()` (App 4) is mic-bound and untested directly;
  the extraction is a verbatim move — verify by compile + suite green only.
- `KeyboardCorePrivacyTest` does not directly pin the private `ime()`/`dp()`/
  `Root` Android view helpers; verification is compile + suite green.
- `VoiceModels.kt` :74-75 has a misplaced doc comment — cosmetic, excluded.
- Repo has a pre-existing dirty state (~297 entries); left untouched — this
  commit contains only the two new `tasks/` deliverable files.