# Voice Typing — Architectural & Security/Privacy Map (audit-voice)

- **Date:** 2026-12-13 · **Branch:** `chore/audit-voice` · **Base:** `8b3df5a`
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code changed, no build run.
- **Scope:** `app/src/main/java/helium314/keyboard/voice/` (7 files, 1,615 LOC), voice hooks in `latin/LatinIME.java`, `AndroidManifest.xml`, the mic-key gating in `InputAttributes.java`/`SuggestionStripView.kt`, model assets, and existing tests.

---

## 0. Executive summary

Voice typing is fully on-device: sherpa-onnx transducers (streaming Nemotron for live words, Parakeet for per-sentence clean-up) plus a GTCRN denoiser and Silero VAD shipped as assets. Recognition, audio recording and text commit all run **inside the main IME process** (deliberately, for latency — `LatinIME.java:1369`), with memory freed after 5 minutes idle, on `onTrimMemory`, and on IME destroy. Spoken words are **never logged** (only status/timing lines), the "keep my last recording" WAV goes to **internal cache**, is off by default, overwritten each session, and deleted when switched off. The mic key is hidden in password and email fields, so voice cannot be triggered there.

Resource handling is thorough: `AudioRecord`, the recognizer stream, the VAD and the noise suppressor are released on every path (init failure, model-load failure, normal stop, exception, IME destroy), and all sherpa-onnx access is `@Synchronized` with a user-count guard.

Ranked gaps / observations:

1. **Model downloads have no checksum.** `download()` (`VoiceSetupActivity.kt:282-323`) verifies nothing — no SHA-256, no size check — while every other model download in the app does (`MadladTranslator.kt:111-116`, `PaddleOcr.kt:181-191`, `WritingTools.kt:331-336`, `KokoroTts.kt:97`, `ZonosTts.kt:77`, `ImageGen.kt:152`, `Sam.kt:91`). `isInstalled()` only checks file existence + length > 0 (`VoiceModels.kt:41`), so a corrupt same-length file is never re-fetched.
2. **Redirect targets are not scheme-checked.** Manual redirect following accepts any `Location` (`VoiceSetupActivity.kt:299-301`); the initial URL is HTTPS (`VoiceModels.kt:40`) but the manifest allows cleartext globally (`AndroidManifest.xml:40`).
3. **No download size limit** — streams read to EOF (`VoiceSetupActivity.kt:305-320`); progress is only against an estimate (`VoiceModels.kt:26,35`).
4. **Mid-session mic errors/permission revocation are not handled explicitly.** `record.read()` returning ≤ 0 just `continue`s (`VoiceInputController.kt:360-361`); the session only ends via the 30 s silence timeout (`:408-411`) or user/key input, busy-spinning meanwhile.
5. **No unit tests cover the `voice/` package** (see §5).
6. **The kept recording is written even in incognito mode** (`VoiceInputController.kt:366,433`) — internal cache, off by default, but worth knowing.
7. **Voice runs in the main IME process**, unlike the app's other heavy features (`:chat`, `:imagemaker`, `:tts`, `:music`); mitigated by idle release, `largeHeap` (`AndroidManifest.xml:39`) and trim-memory hooks (`LatinIME.java:1868-1883`).

---

## 1. File inventory

### 1.1 Files under `app/src/main/java/helium314/keyboard/voice/` (LOC measured on this tree)

| File | LOC | Purpose |
|---|---|---|
| `VoiceInputController.kt` | 693 | Session controller: `AudioRecord` loop, sentence segmentation (Silero VAD or endpoint rules), live text as composing text, commits via `InputConnection`, media pause/resume, spoken commands, "keep recording" capture. |
| `VoiceSetupActivity.kt` | 325 | Compose setup screen: mic permission request, model download with progress, noise/call-mic/keep-recording toggles, region picker, share-last-recording. |
| `VoiceEngine.kt` | 223 | Holds the sherpa-onnx recognizers (online + offline), GTCRN denoiser, Silero VAD factory; user-count + 5-minute idle release. |
| `VoiceCommands.kt` | 131 | Spoken commands ("delete that", "send message", …), "change X to Y" edits, spoken-punctuation → symbol conversion; gated by the `voice_commands` plugin. |
| `VoiceModels.kt` | 90 | `VoiceModel` enum (2 downloadable models: URLs, licenses, file lists) + `VoicePrefs` (SharedPreferences file `voice_typing`) incl. `lastRecording()` path. |
| `VoiceSpelling.kt` | 82 | US-English → region spelling map (colour/realise families), applied to every transcribed sentence. |
| `VoiceChimes.kt` | 71 | Synthesized mic-on/off chimes via two static `AudioTrack`s (no audio assets). |

All seven files carry the `// SPDX-License-Identifier: GPL-3.0-only` header (line 1 of each).

### 1.2 Voice-related hooks outside `voice/`

| Hook | Location | Notes |
|---|---|---|
| IME wiring | `latin/LatinIME.java:93-94,126-128,503-510` | `VoiceInputController` constructed in `onCreate` with finish/resync/listening callbacks. |
| Mic key event | `latin/LatinIME.java:1367-1373` | `KeyCode.VOICE_INPUT` → `toggle()`; any other key while active → `cancel()`. |
| Keyboard hide | `latin/LatinIME.java:770-779` | `onFinishInputView` → `mVoiceInput.cancel()`. |
| App-sent detection | `latin/LatinIME.java:753-762,1079-1091` | Stops voice when the app clears the box after sending. |
| Preload on open | `latin/LatinIME.java:849-854` | `mVoiceInput.prepare()` loads the live model early if voice was used in the last week. |
| Mic key visibility | `latin/suggestions/SuggestionStripView.kt:669-682` | Shows/hides + highlights the mic key. |
| Password/email gate | `latin/InputAttributes.java:59-60,81,96-106` | `mShouldShowVoiceInputKey=false` for password fields, email variations, non-text classes, `noMicrophone` imeOptions. |
| Toolbar key | `latin/utils/ToolbarUtils.kt:65,143-145` | `ToolbarKey.VOICE` → `KeyCode.VOICE_INPUT`; mic pinned by default. |
| Hands-free (Chat) | `latin/ChatActivity.kt:56-88,830-845`; `latin/LatinIME.java:538-557,997-1003` | Chat's Talk mode broadcasts `CHAT_LISTEN`; AI-writer talk box auto-starts the mic too. |
| AI-writer handoff | `latin/AiWriter.kt:295-316` | "write a …" sentences go to the writing model in Chat's `:chat` process. |
| Writing commands | `latin/WritingTools.kt:158-163,317,503` | "make that shorter" runs via `WriterService` (`:chat` process), never in the keyboard process. |
| Voice translation | `latin/MadladTranslator.kt:25-27,44,84-116`; `latin/TranslatePanel.kt:95-111` | Optional local translation of transcribed text; Madlad model SHA-256-verified. |
| Plugin gate | `latin/Plugins.kt:27,60-71` | `voice_commands` is a built-in plugin, on by default. |
| Memory pressure | `latin/LatinIME.java:1868-1894` | `onTrimMemory` → `VoiceEngine.releaseIfIdle(0 / 30_000)`. |
| Manifest | `AndroidManifest.xml:15-17` | `RECORD_AUDIO` + `INTERNET` ("internet only to download speech models"). |
| Manifest | `AndroidManifest.xml:39-40` | `largeHeap="true"`, `usesCleartextTraffic="true"` (app-wide). |
| Manifest | `AndroidManifest.xml:55-63` | `LatinIME` service — **no `android:process`** → main process. |
| Manifest | `AndroidManifest.xml:304-309` + `res/xml/media_paths.xml:6` | FileProvider `.media` (`exported=false`, `grantUriPermissions=true`) exposes `cache/voice/`. |
| Manifest | `AndroidManifest.xml:323-326` | `VoiceSetupActivity`, `exported=false`, no `android:process` → main process. |
| Assets | `app/src/main/assets/gtcrn_simple.onnx`, `app/src/main/assets/silero_vad.onnx` | Denoiser (~0.5 MB) and VAD (~0.6 MB), both MIT per `VoiceEngine.kt:142,181`. |
| Dependency | `app/build.gradle.kts:128-129` | `com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.1` (Apache-2.0 per the comment). |

---

## 2. Entry points, process, threads

- **Primary entry:** mic button on the suggestion strip/toolbar (`ToolbarKey.VOICE`, `ToolbarUtils.kt:65,143-145`) → `KeyCode.VOICE_INPUT` → `LatinIME.onEvent` (`LatinIME.java:1368-1369`) → `VoiceInputController.toggle()` (`VoiceInputController.kt:137-144`, 400 ms debounce). The in-layout shortcut key is enabled/disabled via `MainKeyboardView.updateShortcutKey` (`MainKeyboardView.java:659-669`) and `PopupKeysKeyboardView.java:113`.
- **Secondary entries:** Chat Hands-free (`LatinIME.java:543-557` receiver; `ChatActivity.kt:835-845` broadcast) and the AI-writer talk box (`LatinIME.java:999-1003`) auto-start the mic on their own boxes only.
- **Process:** everything voice runs in the **main IME process**. The service declaration has no `android:process` (`AndroidManifest.xml:55-63`), and `VoiceSetupActivity` likewise (`AndroidManifest.xml:323-326`). The design comment says it outright: "voice typing runs inside the keyboard" (`LatinIME.java:1369`). Only the AI-writer/Writing-help models it can invoke are offloaded to `:chat` (`WritingTools.kt:158-163,317`; `AndroidManifest.xml` `WriterService` `process=":chat"`).
- **Threads:**
  - Main thread: all UI, `Handler(Looper.getMainLooper())` posts, media focus/nudge (`VoiceInputController.kt:34,54-115`).
  - `voice-input` thread: the recording loop, one per session (`VoiceInputController.kt:170-175`).
  - `voice-prepare` thread: `Thread.MIN_PRIORITY`, model preload (`VoiceInputController.kt:187-202`).
  - `finalPass`: single-thread executor for accuracy-model work; `shutdownNow()` on release with `RejectedExecutionException` handling (`VoiceInputController.kt:35,236-242,249-255`).
  - sherpa-onnx native threads: `numThreads = 4` for both recognizers (`VoiceEngine.kt:93,120`), `numThreads = 1` for denoiser/VAD (`VoiceEngine.kt:150,197`).
  - Downloads: `Dispatchers.IO` in the setup activity (`VoiceSetupActivity.kt:282`).
- **No coroutines in the recording path**; coroutines appear only in the setup UI.

---

## 3. Audio recording lifecycle (`AudioRecord`)

1. `start()` (`VoiceInputController.kt:146-183`): checks `RECORD_AUDIO` + live model installed, else toast + opens `VoiceSetupActivity` (`:148-155`). Commits keyboard composing text, resets session state, pauses media, plays chime, spawns the `voice-input` thread (`:170-175`).
2. `listen(session)` (`VoiceInputController.kt:267-448`):
   - `AudioRecord` with `VOICE_RECOGNITION` or `VOICE_COMMUNICATION` source (call-mic pref), 16 kHz mono PCM16, buffer ≥ 5 s (`:269-275`).
   - Init failure → toast + `record.release()` + return (`:276-278`).
   - `NoiseSuppressor` created on the record session when enabled (`:280-282`).
   - Waits out the start chime, `startRecording()`, `VoiceEngine.begin()` (`:284-290`).
   - Live recognizer load; failure → `VoiceEngine.end()`, stop/suppressor/release, return (`:291-302`).
   - Read loop: 100 ms chunks, live decode, VAD-driven sentence cuts or endpoint-rule cuts, live text posted to main as composing text (`:357-415`). `record.read() ≤ 0` → `continue` (`:360-361`).
   - 30 s silence auto-stop (`:408-411`, constant `:684`).
   - `finally` (`:427-447`): `record.stop()`, `suppressor?.release()`, `record.release()`, `stream.release()`, `vad?.release()`, optional `writeWav`, then `VoiceEngine.end()` + smart-compose resume + idle-release scheduling via `onFinal`; if the final-pass executor is already shut down (keyboard destroyed), `VoiceEngine.end()` runs inline (`:447`).
3. **Media pause/resume:** `AUDIOFOCUS_GAIN_TRANSIENT` requested when listening starts (`:43-49,58-63`); focus abandoned 600 ms after the mic closes (`handBack`, `:70-82`); a watcher presses MEDIA_PLAY at most twice if the player did not resume (`nudgePlayer`, `:95-115`). Focus also abandoned in `release()` (`:239`).
4. **Stop/cancel paths:** `stop()` (`:204-210`), `cancel()` on field change/keyboard hide (`:224-233`; `LatinIME.java:772,1372,1411`), `onAppSent()` (`:214-222`; `LatinIME.java:756-759,1090`), `appClearedBox()` self-detection (`:536-556`), full `release()` on IME destroy (`:236-242`; `LatinIME.java:670-671`).
5. **Session fencing:** every `main.post` checks `session == sessionId` (e.g. `:393,460-466,486-505`), so stale sentences from an old session are dropped after cancel/stop.

---

## 4. Security & Privacy checklist

### 4.1 Audio & transcript privacy

- **Spoken words are never logged.** Every `Log` call in `voice/` carries only status/timing data — verified exhaustively: `VoiceEngine.kt:61,73,75,95,154,199` and `VoiceInputController.kt:63,81,102,105,140-141,150,205,218,228,287,293,296,314,378,425,478,549,629`. None includes `partial`, final sentence text, or audio. The in-app log ring (`latin/utils/Log.kt:74-84`) that feeds bug reports (`FeedbackActivity.kt:168`, `AboutScreen.kt:188`) therefore contains no transcript either.
- **AI-writer handoff** passes the sentence to the writing model in `:chat` (`AiWriter.kt:299-316`); only the fact is logged (`AiWriter.kt:306`), not the text.
- **"Keep my last recording":** off by default (`VoiceModels.kt:82`). Stored at `cacheDir/voice/last-recording.wav` — **internal app cache**, not shared storage (`VoiceModels.kt:84`). Capped at 3 minutes ≈ 5.76 MB (`VoiceInputController.kt:366`), written as WAV with a hand-built 44-byte header (`:257-264`), **overwritten every session** (`:433`), deleted when the toggle is switched off (`VoiceSetupActivity.kt:213-216`), and shared only on demand via FileProvider `.media` (`exported=false`, `AndroidManifest.xml:304-309`; path whitelist `res/xml/media_paths.xml:6`; share button `VoiceSetupActivity.kt:224-232`). The system can clear cache at any time. Note: it is written regardless of incognito mode.
- **Password fields:** the mic key is hidden for password/visible-password fields, email variations, non-text input classes, and apps setting `noMicrophone` (`InputAttributes.java:59-60,81,96-106` → `SettingsValues.java:203` → `SuggestionStripView.kt:669-674`). Since the only manual trigger is that key, voice cannot be started in a password field; the auto-start paths are limited to Chat's and the AI writer's own boxes (`LatinIME.java:547,999-1002`).
- **Incognito mode:** voice keeps no history of its own; committed text goes through the normal commit path, whose dictionary learning is incognito-gated (`InputLogic.java:1754,1777`). The only persistent artifact is the optional recording above.
- **Network surface:** recognition is entirely local; `INTERNET` exists for model downloads only (`AndroidManifest.xml:15-17`), as the setup screen states (`VoiceSetupActivity.kt:90-93`). Optional voice translation is also on-device (`TranslatePanel.kt:99-111` → `MadladTranslator.kt` / foxlet).

### 4.2 Model downloads

- **URLs:** HTTPS-only by construction — `https://huggingface.co/<repo>/resolve/main/<file>` (`VoiceModels.kt:40`). Note `resolve/main` tracks the branch tip, not a pinned commit (other app downloads pin commits, e.g. `MadladTranslator.kt:25`).
- **SHA-256: absent.** `download()` (`VoiceSetupActivity.kt:282-323`) contains no `MessageDigest`/hash/size verification. This differs from every other model download in the app (`MadladTranslator.kt:111-116`, `PaddleOcr.kt:181-191`, `WritingTools.kt:331-336`, `KokoroTts.kt:97`, `ZonosTts.kt:77`, `ImageGen.kt:152`, `Sam.kt:91`, `ScanTextActivity.kt:240-250`).
- **Timeouts:** connect 20 s, read 60 s per request (`VoiceSetupActivity.kt:297`).
- **Redirects:** followed manually, `instanceFollowRedirects=false`, max 5, but the `Location` target's scheme is not checked (`VoiceSetupActivity.kt:294-301`); with `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`) a hostile/compromised redirect could downgrade to HTTP.
- **Atomicity/resume:** each file downloads to `<name>.part` then `renameTo` (`VoiceSetupActivity.kt:290,322`); existing complete files are skipped (`:288-289`).
- **Size limits:** none — the stream is read to EOF (`:305-320`); progress is computed against `approxMb` estimates (`VoiceModels.kt:26,35`; `VoiceSetupActivity.kt:284,312-317`).
- **Zip-slip / extraction: not applicable.** Model payloads are raw `.onnx`/`.txt` files (`VoiceModels.kt:25,34`) written directly; there is no zip/tar extraction in the voice path. (The app's zip-slip-relevant extraction lives elsewhere: stickers `media/Sam.kt:102`, backup `BackupRestorePreference.kt:165,317`, converter `convert/Readers.kt:38`.)
- **Install verification:** `isInstalled()` = all files exist and length > 0 (`VoiceModels.kt:41`) — no content check, so a same-length corrupt/truncated download is treated as installed.
- **Storage & cleanup:** internal `filesDir/voice-models/<MODEL>` (`VoiceModels.kt:38`); legacy model folders removed on setup open (`VoiceModels.kt:44-52`; `VoiceSetupActivity.kt:64`); "Delete models" button releases the engine and deletes recursively (`VoiceSetupActivity.kt:139-148`).

### 4.3 Permissions & denial handling

- `RECORD_AUDIO` declared (`AndroidManifest.xml:16`) and requested at runtime from the setup screen (`VoiceSetupActivity.kt:101`).
- **Denial before start:** `start()` checks the permission and opens the setup activity with a toast (`VoiceInputController.kt:148-155`); `prepare()` silently skips preloading without it (`:191`).
- **Revocation mid-session:** not handled explicitly. When the OS revokes access, `AudioRecord.read()` returns a negative error; the loop does `if (n <= 0) continue` (`VoiceInputController.kt:360-361`) and keeps spinning until the 30 s silence timeout fires (`:408-411`) or the user taps/keys something. No crash, but no immediate feedback and a brief busy-loop.

### 4.4 Thread & resource safety

- **`AudioRecord` always released:** init-failure path (`VoiceInputController.kt:276-278`), model-load-failure path (`:299-301`), and the `finally` block covering normal stop, exception and cancel (`:428-430`). The recognizer `stream` (`:431`), `Vad` (`:432`) and `NoiseSuppressor` (`:429`) are released on the same paths.
- **sherpa-onnx lifecycle:** all recognizer access is `@Synchronized` (`VoiceEngine.kt:53-54,57-65,81-110,112-138,143-156,217-222`); a recogniser swap releases the old instance first (`:89,118`); `transcribeFinal` releases its stream in `finally` (`:204-214`); `release()` frees online, offline and denoiser (`:218-221`) and is called from IME destroy (`LatinIME.java:671`) and model deletion (`VoiceSetupActivity.kt:141`).
- **User counting:** `begin()`/`end()` around each session (`VoiceInputController.kt:290,436`), with the handover-failure fallback `VoiceEngine.end()` inline (`:447`); `releaseIfIdle` never frees while `users > 0` (`VoiceEngine.kt:58-65`).
- **Idle release:** 5 minutes (`VoiceEngine.kt:44`), scheduled after every session (`VoiceInputController.kt:443-446`) and after preload (`:198-199`); also `onTrimMemory` at `TRIM_MEMORY_BACKGROUND+` (level 0) and `RUNNING_LOW` (30 s) (`LatinIME.java:1868-1883`).
- **Race handling:** `sessionId` fencing on all cross-thread posts (`VoiceInputController.kt:393,460-466,486-505`); `@Volatile running` (`:118`); 400 ms toggle debounce (`:137-143`); `finalPass.shutdownNow()` in `release()` with `RejectedExecutionException` tolerance (`:240,249-255`) — this fixed a real 2026-11-16 crash when the keyboard closed mid-session (comment `:245-248`).
- **Keyboard hide:** `onFinishInputView` cancels (`LatinIME.java:770-772`); typed keys cancel and keep on-screen text (`LatinIME.java:1370-1372`); paste cancels (`LatinIME.java:1411`).
- **Sharp edges observed:** (a) the `n <= 0 continue` spin on mic error/revocation (`VoiceInputController.kt:360-361`); (b) `keep` recording doubles audio in a `ByteArrayOutputStream` up to ~5.76 MB per session (`:365-367`); (c) `SampleBuffer` grows unbounded within a sentence until an endpoint cut (`:666-679`) — bounded in practice by the 25 s max-speech VAD rule (`VoiceEngine.kt:194`).

### 4.5 Process & memory footprint

- **Yes, voice runs in the main IME process** (§2). This is a deliberate trade-off against the standing "heavy work out of the IME process" rule: the comment at `LatinIME.java:1369` states it, and preload-on-open exists precisely to avoid a 2-3 s first-word delay (`VoiceEngine.kt:67-77`).
- **Mitigations for the footprint:**
  - Models are int8 and only ~633 MB + ~661 MB **on disk** (`VoiceModels.kt:26,35`); resident memory is much smaller and is freed after 5 min idle (`VoiceEngine.kt:44,58-65`), under memory pressure (`LatinIME.java:1868-1883`), and on IME destroy (`LatinIME.java:670-671`).
  - `largeHeap="true"` (`AndroidManifest.xml:39`).
  - The denoiser and VAD are per-session/per-sentence objects released in the session `finally` (`VoiceInputController.kt:431-432`; `VoiceEngine.kt:186-200`).
  - The heavy AI-writer/Writing-help models invoked *from* voice stay in `:chat` (`WritingTools.kt:158-163,317`).
- **Downloads** run in the IME process too (`VoiceSetupActivity.kt:282`), but stream in 64 KB buffers (`:307`), so the transient cost is small.

### 4.6 Licence compliance & existing tests

- **Source headers:** all 7 `voice/` files: `GPL-3.0-only` (line 1 of each). `media_paths.xml:2` likewise.
- **Models:** Nemotron live model — "NVIDIA Open Model License" (`VoiceModels.kt:23,26`); Parakeet clean-up — "CC-BY-4.0" (`VoiceModels.kt:32,35`). Both permit commercial use (Jarrod's GPL rule); worth a human double-check that the NVIDIA Open Model License's attribution terms are satisfied in the credits UI (descriptions at `VoiceModels.kt:23,32` do credit NVIDIA).
- **Bundled assets:** GTCRN denoiser "MIT licence" (`VoiceEngine.kt:142`), Silero VAD "MIT licence" (`VoiceEngine.kt:181`); sherpa-onnx v2.0.1 marked Apache-2.0 (`app/build.gradle.kts:128-129`).
- **Existing unit tests (`app/src/test/`):** **none cover `helium314.keyboard.voice`** — no test file imports the package (verified by search over all of `app/src/test/java`). The only voice-named test, `VoiceCloneTest.kt`, tests TTS voice *cloning* (`helium314.keyboard.tts.VoiceClones`: resample, silence trim, npy round-trip — `VoiceCloneTest.kt:15-49`), not voice typing. There is no `app/src/androidTest` directory. Candidate untested pure-logic units: `VoiceCommands.action/edit/punctuate` (`VoiceCommands.kt:47-51,68-80,120-131`), `VoiceSpelling.apply` (`VoiceSpelling.kt:66-79`), and the WAV header builder (`VoiceInputController.kt:257-264`).

---

## 5. Test & build gates

- No tests were changed or added (read-only audit).
- `assembleDebug` not run (non-goal per spec).
- `git status` after this commit shows only `docs/quality/voice-map.md` on `chore/audit-voice`.