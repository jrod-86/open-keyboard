# Build R13-3 — Full Unit-Test Suite & Debug APK (Test 474)

- **HEAD:** `3785054` on `main` (tracked tree clean; only pre-existing untracked files, no source edits)
- **Date:** 2026-12-18 (AEDT)

## Gates

| Gate | Command | Result | Duration |
|---|---|---|---|
| Full unit-test suite (1 run) | `gradle-suite.ps1` | **PASS — 18 of 18 chunks passed** | 6.1 min |
| Debug APK build | `gradle-gate.ps1 assembleDebug -TimeoutMin 10` | **PASS — exit 0** | 1m 2s |

### gradle-suite.ps1 chunk results (all PASS)
(root) 1/3–3/3, latin 1/4–4/4, media, music 1/3–3/3, search, settings, tools, torrent, tts 1/2–2/2, voice.
No flakes, no re-runs (1-run rule honoured), no secondary XML harvesting needed.

### assembleDebug
`BUILD SUCCESSFUL in 1m 2s` — 41 tasks (6 executed incl. `minifyDebugWithR8`, `packageDebug`; 35 up-to-date), configuration cache reused. Log: `C:\AI\tools\locks\gate-logs\gradle-20261218-163736-18660.log`.

## Archived APK
- **Path:** `C:\AI\tools\open-keyboard\test-apks\O-Board-20261218-1638-3785054.apk`
- **Size:** 151.68 MB
- **SHA-256:** `52D0F324A9DA698D29BD0BB6EF3A9FED75EA40DEE1D11AD5E3DD96D951AF681A`
- Source: `app\build\outputs\apk\debug\OpenKeyboard_4.3-beta1-debug.apk` (built 16:38:37)

## Notes / warnings
- APK output filename is `OpenKeyboard_4.3-beta1-debug.apk` (custom `archivesBaseName`), not `app-debug.apk` — archived under the required `O-Board-<stamp>-3785054.apk` name.
- Large APK (151.68 MB) reflects bundled native libs/models; not an error.
- No source files edited; nothing pushed or published to GitHub (Architect publishes `test-474`).