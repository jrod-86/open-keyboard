# Quality Report — App 4: Voice Typing

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `b7a6f01` (Job 4b tests), `6146b16` (Job 4c hardening)
- **Unit tests added:** **+37 tests** (`VoiceUnitTest` 26, `VoiceHardeningTest` 11) — 0 failures.

## What Was Weak (from `docs/quality/voice-map.md`)
1. **Zero unit tests** across `VoiceCommands`, `VoiceSpelling`, `VoiceModels`, `VoicePrefs`, `VoiceSetupActivity`, and `VoiceInputController`.
2. **Security — model download redirects, size cap & integrity:** `VoiceSetupActivity.download()` followed redirect `Location` headers without verifying `https://`, had no file-size cap, and had no SHA-256 verification hook.
3. **Reliability — mic-error busy-spin:** If `AudioRecord.read()` returned negative error codes (e.g. mid-session `RECORD_AUDIO` revocation or broken audio route), the recording loop busy-spun until the 30 s timeout.
4. **Privacy — kept tuning recordings in incognito:** Optional "keep last recording" capture did not check `mIncognitoModeEnabled`.

## Security & Reliability Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Unchecked redirect scheme on model download | Added `resolveHttpsRedirect()` enforcing `https` on the initial URL and every redirect hop | `VoiceSetupActivity.kt:280-295, :361-375` |
| Unbounded model download & missing SHA-256 hook | Added `copyWithCapAndHash()` with `MAX_MODEL_FILE_BYTES = 1.5 GB` (`contentLengthLong == -1` enforced by streaming counter), optional SHA-256 verification (`VoiceModel.sha256`, default empty), and `.part` cleanup on any failure | `VoiceModels.kt:15-19`, `VoiceSetupActivity.kt:304-340, :377-390` |
| Mid-session mic-error busy-spin | Count consecutive negative `AudioRecord.read()` returns and exit cleanly via `main.post { stop() }` after `MAX_CONSECUTIVE_READ_ERRORS = 10` | `VoiceInputController.kt:334, :371-383, :715` |
| Kept recording active during incognito | Added `shouldKeepRecording(keepPref, incognito)` with null-safe `Settings.getValues()?.mIncognitoModeEnabled == true` check | `VoiceInputController.kt:22-27, :336-337` |

## What Is Left (Needs Jarrod / Follow-Ups)
- **NVIDIA Open Model License (Nemotron):** Flagged in `docs/quality/voice-map.md` — confirm licence compatibility with GPL-3.0 / Play/F-Droid distribution if you plan to bundle or link it broadly.
- **Verified SHA-256 hashes:** `VoiceModel.sha256` is wired and tested, left empty until you record the real hashes of the Hugging Face model files.
- **Full-suite Robolectric hang note:** Job 4c saw an intermittent Robolectric `Sandbox.runOnMainThread` hang during the unfiltered full suite (voice tests themselves pass in ~15 s); we will investigate/verify with a final full-suite check before wrapping up.

## Lessons for Jarrod
1. **Your voice privacy baseline was already strong:** Spoken text is never logged and the mic button is already hidden in password fields — adding the incognito guard on kept tuning recordings closes the last edge case.
2. **Always guard `AudioRecord.read() < 0` with an error counter:** On Android, revoking mic permission or losing audio focus mid-session returns negative error codes immediately on every iteration, which turns `if (n <= 0) continue` into a 100% CPU spin loop.
3. **Check `https` on every redirect hop, not just the starting URL:** Hugging Face model downloads redirect to CDN URLs; validating each hop ensures a compromised or misconfigured redirect can never silently downgrade to cleartext `http://`.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted `private fun openAudioRecord(source: Int): MicCapture?` and `private class MicCapture(record, suppressor)` out of the ~192-line `listen()` method in `app/src/main/java/helium314/keyboard/voice/VoiceInputController.kt`, leaving the capture loop, VAD windowing, and `finally` release order byte-identical. All 39/39 voice unit tests (`VoiceUnitTest` 28 + `VoiceHardeningTest` 11) passed before and after.
- **Lessons for Jarrod:**
  1. **Smaller, clearer `listen()`:** Separating microphone + noise-suppressor setup into `openAudioRecord()` makes the main recording loop much easier to read without touching delicate VAD timing.
  2. **Same failure & cleanup path:** If the mic fails to initialize, it still shows the exact same `"Microphone is not available"` toast, calls `stop()`, and releases the `AudioRecord` immediately.
