# Build R14-2 — Full Unit-Test Suite & Debug APK (Test 475 prep)

- **Date:** 2026-12-18 ~18:28–18:36 +11:00
- **Workspace:** `C:\Users\jrodb\orca\workspaces\open-keyboard\O-Board`, branch `main`, HEAD `ddb6f1e`
- **Files changed:** none (only this summary added; no source edits, nothing pushed/published)

## 1. Pre-check
`git status --short`: no modified tracked files (only pre-existing untracked helper/task files). HEAD confirmed `ddb6f1e` on `main`. ✅

## 2. Full unit-test suite (`gradle-suite.ps1`) — run ONCE, PASS
- **Result: 18 of 18 chunks PASSED in 6.0 min.** No re-runs, no XML harvesting (1-run rule satisfied).
- Chunks: (root) 1/3, (root) 2/3, (root) 3/3, latin 1/4–4/4, media, music 1/3–3/3, search, settings, tools, torrent, tts 1/2, tts 2/2, voice — all PASS (0.2–0.9 min each).

## 3. Debug APK (`gradle-gate.ps1 assembleDebug -TimeoutMin 10`) — PASS
- **BUILD SUCCESSFUL in 1m 2s** (gate exit 0, ~1.0 min). 41 tasks: 6 executed (incl. `minifyDebugWithR8`, `packageDebug`), 35 up-to-date. Configuration cache reused. No warnings of note.

## 4. Archived APK
- **Path:** `C:\AI\tools\open-keyboard\test-apks\O-Board-20261218-1835-ddb6f1e.apk`
- **Size:** 151.69 MB
- **SHA-256:** `B4A20858302BFF84F11AE096E23486CA8737BE4C947EE5D7BC8A9E4B4E5EA30A`
- Source: `app\build\outputs\apk\debug\OpenKeyboard_4.3-beta1-debug.apk`

## Notes / uncertainties
- Tests changed: none (no source/test edits required).
- No failures, flakes, or hangs encountered; no notable warnings.
- Ready for Architect to publish as `test-475` using the archived APK + SHA-256 above.