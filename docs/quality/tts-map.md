# TTS & DJ Announcer — Architectural & Security/Privacy Map (audit-tts)

- **Date:** 2026-12-13 · **Branch:** `chore/audit-tts` · **Base:** `cd9d6cf`
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code changed, no build run.
- **Scope:** `app/src/main/java/helium314/keyboard/tts/` (10 files, 5,826 LOC), the DJ-Announcer hooks in `music/Extras311d.kt` + `music/DjScriptBank.kt`, `latin/ModelProvider.kt` / `latin/ModelManager.kt`, `AndroidManifest.xml` entries, proguard rules, model assets, and the two existing tests (`PronounceTest`, `VoiceCloneTest`).

---

## 0. Executive summary

Text-to-speech is fully on-device. Kokoro-82M (Apache-2.0) runs through sherpa-onnx (`com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.1`, `app/build.gradle:129`); ZONOS3-Mini runs as a **child process** (`libzonos3_server.so`) bound to **127.0.0.1 only** (`tts/ZonosTts.kt:18-20`, spawned with `--host 127.0.0.1 --port 0`, `ZonosTts.kt:149-167`). Voice-typing (the IME) never touches this code; TTS lives in the `:tts` process, Chat's talk mode uses `ChatSpeaker` inside `:chat`, and the Open Waves DJ uses it inside `:music` — each process has its own in-memory engine singletons and shares only the model files on disk.

Privacy posture is good: spoken text is **not logged** anywhere in `tts/` (the only text-ish log lines are character counts and durations, `TextToSpeechActivity.kt:440,472`), user-made voice embeddings live in internal storage only (`VoiceClone.kt:115,126-132`) and are excluded from what plugin apps can see (`ModelProvider.kt:46`), and the raw microphone recording is held **in memory only** — never written to a WAV file (`MakeVoiceActivity.kt:201-213`); the temporary `clip.npy` used for encoding is deleted (`VoiceClone.kt:145-168`).

Ranked findings (details in §4):

1. **DJ Announcer logs the spoken line itself** — `music/Extras311d.kt:558` logs the full DJ sentence (the only place in this feature area where spoken content reaches logcat; everything under `tts/` logs only lengths/timings).
2. **Redirect targets are not scheme-checked** in the manual redirect loops — `KokoroTts.kt:106`, `ZonosTts.kt:93` accept any `Location` (initial URLs are HTTPS-pinned; `VoiceClone.kt` relies on default redirect following with no explicit check either). Compounded by global cleartext allowance (`AndroidManifest.xml:40`).
3. **Zonos model bundle ships no LICENSE file** — `ZonosTts.kt:52-55` lists only the two GGUFs, while Kokoro ships its LICENSE (`KokoroTts.kt:78`). Licences are documented in a comment (`ZonosTts.kt:17`) but not delivered with the artefacts (Jarrod's licence rule).
4. **`ModelProvider` is `exported="true"` with no `readPermission`/`pathPattern`** (`AndroidManifest.xml:297-303`) — access control is entirely in code (plugin allow-list `ModelProvider.kt:28-44`, read-only `:69`, traversal guard `:74-76`). It holds up, but the manifest gives no defence in depth.
5. **Test coverage is thin relative to the surface** — 82 LOC across two files, asserting only number/ordinal spelling, resample, tidy and an optional native npy round-trip; no tests for downloads, verification, locking, the JSON voice store, or the reader parsers (§6).
6. Minor: Open Reader's inline Kokoro download passes an always-false cancel callback (`BookReaderActivity.kt:1616`), so it cannot be cancelled mid-flight; `extra-lexicon.txt` is written into the shared model dir from multiple processes (`KokoroTts.kt:160`) mitigated by content-diff write (`Pronounce.kt:42`).

---

## 1. File inventory (`app/src/main/java/helium314/keyboard/tts/`)

All ten files start with `// SPDX-License-Identifier: GPL-3.0-only` on line 1.

| File | LOC | Purpose (one line) |
|---|---|---|
| `BookReaderActivity.kt` | 2,592 | "Open Read" UI + `ReaderSpeaker`: streams books aloud with Kokoro (2-slot synthesis pool, 3-thread pipeline, MediaSession-driven). |
| `BookReaderStore.kt` | 615 | Internal library store: imports TXT/PDF/DOCX/EPUB/URL into `filesDir/reader`, parses to paragraphs, bookmarks, thumbnails. |
| `ChatSpeaker.kt` | 303 | Speaks Chat replies sentence-by-sentence inside `:chat` (producer/player queue, idle engine release after 60 s). |
| `KokoroTts.kt` | 213 | Kokoro-82M v1.0 download (SHA-256 verified) + sherpa-onnx engine management with 2 per-slot synchronized engines. |
| `MakeVoiceActivity.kt` | 333 | "Make a voice" screen: records/plays a mic clip or picks a file, encodes a Zonos voice, saves it. |
| `Pronounce.kt` | 242 | Pure-Kotlin text preparation for Kokoro: numbers/dates/times/phones → words, letter-sound spelling of unknowns, extra-lexicon writer. |
| `ReaderPlaybackService.kt` | 265 | Foreground `mediaPlayback` service for background reading: MediaSession, immutable PendingIntents, wake lock. |
| `TextToSpeechActivity.kt` | 685 | TTS main screen: voice pickers, model downloads, speak/save/share WAV, help + model removal. |
| `VoiceClone.kt` | 300 | `VoiceClones`: clone-engine download, reference-encoder run, audio tidy/resample, JSON voice store in internal storage. |
| `ZonosTts.kt` | 278 | ZONOS3-Mini download + spawns `libzonos3_server.so` as a localhost HTTP engine; speak() POSTs text, streams PCM. |

Related files outside `tts/` that are part of this feature area:

| File | Role |
|---|---|
| `music/Extras311d.kt` (~1,400 LOC) | `Announcer` object (:279) — Open Waves DJ Announcer; calls into `KokoroTts`/`ZonosTts`/`ChatSpeaker.forSpeech` from `:music` (§2, §4.3). |
| `music/DjScriptBank.kt` (670 LOC) | Instant-mode 5-hour zero-repeat DJ script bank (`assets/music/dj_bank_extra.txt`, :35); text fed to the TTS engines. |
| `latin/ModelProvider.kt` (92 LOC) | ContentProvider door for plugin apps to read shared models (§4.1). |
| `latin/ModelManager.kt` (143 LOC) | Lists every downloaded model incl. `tts-models/*` and `tts-voices` (`ModelManager.kt:25-38`); delete path releases engines (`:111-112`). |
| `latin/ChatActivity.kt` | Instantiates `ChatSpeaker` (:128), lifecycle hooks (:231, :245, :259). |
| `assets/zonos-voices/*.json` | 10 built-in Zonos voices (cillian, imogen, jett, morgana, rupert, sakura, savannah, thaddeus, willow, wyatt) — reference codes only, no audio. |

---

## 2. Entry points & manifest map

| Component | Manifest | Process | Exported | Notes |
|---|---|---|---|---|
| `TextToSpeechActivity` | `AndroidManifest.xml:132-140` | `:tts` (taskAffinity `…openkeyboard.tts`) | **false** | `singleTask`, `excludeFromRecents`; accepts `EXTRA_TEXT` intent (`TextToSpeechActivity.kt:664-668`). |
| `MakeVoiceActivity` | `:141-148` | `:tts` | **false** | Voice cloning screen. |
| `BookReaderActivity` | `:149-157` | `:tts` (taskAffinity `…reader`) | **false** | "Open Read". |
| `ReaderPlaybackService` | `:158-161` | `:tts` | **false** | `foregroundServiceType="mediaPlayback"`; requires `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (`:27`). |
| `ModelProvider` | `:297-303` | main app | **true** | Authority `${applicationId}.models`; **no** `readPermission`, **no** `pathPattern`, **no** `grantUriPermissions`; gating is in code (§4.1). |
| `FileProvider` | `:304-309` | main app | false | `grantUriPermissions="true"`, paths from `@xml/media_paths`; used for WAV share (`TextToSpeechActivity.kt:590-599`). |

Permissions relevant to TTS: `RECORD_AUDIO` (`:16`, used only by `MakeVoiceActivity`), `INTERNET` (`:17`, model downloads + reader URL import only), `WAKE_LOCK` (`:11`), `POST_NOTIFICATIONS` (`:20`, requested at `BookReaderActivity.kt:143-147`), `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (`:27`). Note `android:usesCleartextTraffic="true"` (`:40`) — app-wide, weakens the HTTPS-only story if a redirect ever downgrades (§4.2).

The IME process itself has **no** direct entry into `tts/` — voice typing uses `voice/VoiceEngine.kt` (separate sherpa models). TTS entry points are the three `:tts` activities/service, `ChatSpeaker` in `:chat`, and `Announcer` in `:music`.

---

## 3. Processes, threads, JNI & lifecycles

### 3.1 Process isolation

- **`:tts`** hosts all TTS UI + `ReaderPlaybackService`. Engines are per-process singletons: `KokoroTts` object state (`KokoroTts.kt:139-144`) and `ZonosTts` child process (`ZonosTts.kt:134-189`).
- **`:chat`** runs `ChatSpeaker` (created `ChatActivity.kt:128`); it opens its own Kokoro/Zonos engines in-process and releases them after 60 s idle (`ChatSpeaker.kt:32,120-126`, thread `chat-voice-free`).
- **`:music`** runs `Announcer` (`Extras311d.kt:279`); all TTS calls go through a `Mutex ttsLock` (`Extras311d.kt:384,386`), engines load at `THREAD_PRIORITY_LOWEST` (`:391-392`), and an idle timer unloads after 10 minutes (`:373-382`). `tick()` is driven from `MusicService.kt:61`.
- Because each process has separate in-memory engine state, "unload races" are per-process only; the shared resource is the **model directory on disk** (`filesDir/tts-models/...`), written by downloads (`.part` + rename, §4.2) and by `extra-lexicon.txt` (`KokoroTts.kt:160` → `Pronounce.writeExtraLexicon`, content-diff write at `Pronounce.kt:42` so concurrent writers produce identical content).

### 3.2 Threads

| Thread name | Where | Role |
|---|---|---|
| `tts-warm` | `TextToSpeechActivity.kt:234-243` | Pre-loads engine for the selected voice. |
| `tts-download` | `TextToSpeechActivity.kt:387-416` | Model download; cancel = `!downloading \|\| isDestroyed`. |
| `tts-speak` / `tts-play` | `TextToSpeechActivity.kt:420-493` (player at `:442`) | Synthesize on one thread, play on another via queue. |
| `tts-preview` / `tts-replay` | `TextToSpeechActivity.kt:496-515` / `:519-536` | Voice previews (cached) and sample replay. |
| `voice-record` | `MakeVoiceActivity.kt:199-225` | Mic capture (`AudioRecord`), capped at `(MAX_SECONDS+2)*rate` (`:210`). |
| `voice-decode` / `voice-make` | `MakeVoiceActivity.kt:181-188` / `:277-316` | Decode picked clip; run encoder + save voice. |
| `chat-voice-make` / `chat-voice-play` / `chat-voice-free` | `ChatSpeaker.kt:188` / `:200` / `:120-126` | Chat sentence synthesis, playback, idle engine release. |
| `open-reader-dispatch` / `open-reader-play` / `open-reader-sync` / `open-reader-kokoro-$s` | `BookReaderActivity.kt:485` / `:636` (`THREAD_PRIORITY_AUDIO` `:489`) / `:514,:552` (25 ms poll) / `:409-415` (2-thread pool, `MORE_FAVORABLE`) | Reader pipeline: dispatch → 2 Kokoro slots (`slot = seq % 2`, `:453`) → ordered playback. |
| Zonos engine log reader | `ZonosTts.kt:172-176` | Daemon thread parsing `listening on http://127.0.0.1:PORT`; logs engine stdout (`:175`), never spoken text. |

### 3.3 JNI & engine locking

- **Kokoro (sherpa-onnx JNI):** two independent ONNX sessions, each guarded by its own lock object — `slotLocks = Array(2) { Any() }` (`KokoroTts.kt:139`). Load/release/voice-switch all run under `synchronized(slotLocks[s])` (`:156`, `:206-212`); `generateAt` holds the slot lock across load **and** generate (`:187-193`), which is what prevents the use-after-free seen in build test 426 (comment at the call site in `BookReaderActivity.kt`). Word-list loading is `@Synchronized` (`:196-204`). The native callback contract is `SpeechChunks : (FloatArray) -> Int` (`TextToSpeechActivity.kt:683-685`) kept by R8 because sherpa calls `invoke([F)Ljava/lang/Integer;` reflectively from native code (`proguard-rules.pro:18-19`; library API `OfflineTts.generateWithCallback` confirmed present in the v2.0.1 AAR).
- **Zonos (subprocess, no JNI in-process):** engine is `libzonos3_server.so` run via `ProcessBuilder` with `--host 127.0.0.1 --port 0` so the OS picks a free port; only loopback is exposed (`ZonosTts.kt:18-20,149-167`). `start()`/`stop()` are `@Synchronized` (`:134-189`, `:193-197`); startup has a 120 s timeout (`:181`); `speak()` POSTs to `http://127.0.0.1:$port/v1/audio/speech` with 10 s connect / 120 s read timeouts (`:235`) and streams float PCM; text is split into ≤400-char sentences (`:266-277`). `codesCache` is synchronized (`:199-206`).
- **DJ guard:** `Announcer.speech()` wraps everything in `ttsLock.withLock` (`Extras311d.kt:384-386`) so music-process TTS is serialised against itself.
- **Reader race guard:** generation `AtomicInteger` (`BookReaderActivity.kt:261`, checked `:357,:447`); `stop()` bumps the generation, abandons audio focus, interrupts all threads and shuts the pool (`:271-286`).

### 3.4 AudioTrack / AudioRecord lifecycles

- `MakeVoiceActivity`: `AudioRecord` created `:205`, `finally { rec.stop(); rec.release() }` `:217`; mic errors throw and surface a friendly message (`:212,:221-223`). Playback `AudioTrack` MODE_STATIC `:255-273`, `stopPlayback()` stops+releases, `onDestroy` sets flags and stops playback (`:328-332`).
- `TextToSpeechActivity`: `openTrack` `:538-551`, bounded drain loop (max 3 s) `:554-557`, `stopPlayback` synchronized pause/flush/stop/release `:559-565`, `onDestroy` stops + `ZonosTts.stop()` when finishing (`:670-675`).
- `ChatSpeaker`: MODE_STREAM PCM_FLOAT with transient-duck focus `:272-285`; `closeTrack()` pause/flush/stop/release + abandon focus `:287-294`; `cancel()` `:296-301`; `ChatActivity.onDestroy` calls `speaker.close()` (`ChatActivity.kt:245`), `onStop` calls `speaker.stop()` (`:231`).
- `BookReaderActivity.ReaderSpeaker`: MODE_STREAM PCM_FLOAT `:495-508`, `writeAll`/`writeSilence` `:685-711`, full teardown in `stop()` `:271-286`; activity `onDestroy` stops speaker + service (`:168-172`).
- `ReaderPlaybackService`: partial wake lock with 6 h cap (`"OpenReader::BackgroundPlayback"`, `ReaderPlaybackService.kt:144`), released in `onDestroy` along with the media session (`:94-102`); `START_NOT_STICKY` throughout.

---

## 4. Security & Privacy Checklist

### 4.1 Voice-clone & spoken-text privacy

| Item | Status | Evidence |
|---|---|---|
| Where user recordings live | **PASS — memory only** | Mic capture accumulates into an in-memory `FloatList` (`MakeVoiceActivity.kt:201,213`); no WAV is ever persisted. Picked files are decoded without copying (`MakeVoiceActivity.kt:181-188`). The transient `clip.npy` for encoding is written to `cacheDir/zonos3-clone` and deleted (`VoiceClone.kt:145-168`, `work.deleteRecursively()`); encode first stops the running TTS engine to free memory (`:146`). |
| Where embeddings live | **PASS — internal only** | User voices are stored as JSON in internal `filesDir/tts-voices` (`VoiceClone.kt:115`); each file holds name, made-timestamp, clip length, the permission note ("the maker ticked that this is their voice or they have permission", `:130`) and the int32 reference codes (`:126-132`). Rename/delete covered (`:134-140`). |
| Consent | **PASS** | Make button gated by a consent CheckBox (`MakeVoiceActivity.kt:110-115`, `:155`); the consent is recorded inside the saved JSON (`VoiceClone.kt:130`). |
| `ModelProvider` isolation | **PASS (code) / finding (manifest)** | Only switched-on plugin apps pass `callerLabel()` (`ModelProvider.kt:28-44`, refusal logged `:39`); user-made voices filtered out of the shared list (`:46` — `ModelManager.kt:30` marks `tts-voices` as `userMade`); `openFile` is read-only (`:69`), caller-checked (`:70`), and path-traversal-guarded via canonical-path prefix check (`:74-76`); writes/deletes are no-ops (`:82-86`). **Finding:** manifest declares the provider `exported="true"` with no `readPermission`/`pathPattern` (`AndroidManifest.xml:297-303`), so all enforcement is in code. |
| Logging of spoken text | **PASS in `tts/`; FINDING in DJ** | `TextToSpeechActivity.kt:440` logs `"speaking ${text.length} chars with ${v.id} at $s"` — length + voice id only; `:472` logs duration. `KokoroTts.kt:176` logs load timing. `ZonosTts.kt:175` logs engine stdout (model load lines). `BookReaderActivity.kt:462` logs chunk RTF for the first 4 chunks only, `:564` a mid-play wait. **`Extras311d.kt:558` logs the full DJ line** (`"announcer: line ready in … ms: $line"`) — spoken content reaches logcat in `:music`. `BookReaderStore.kt:392` logs a PDF's title + page count (book metadata, not speech). |
| Exports of user data | **PASS** | Share WAV goes to `cacheDir/tts` via FileProvider with `FLAG_GRANT_READ_URI_PERMISSION` (`TextToSpeechActivity.kt:590-599`); "Save" writes a 16-bit WAV to MediaStore `Music/O-Board` (`:601-627`) — user-initiated, externally visible. Nothing else leaves the app; no analytics on speech. |
| Model deletion | **PASS** | Help screen offers "Remove model" (`TextToSpeechActivity.kt:631-658`); `ZonosTts.delete()` keeps cloned voices (`ZonosTts.kt:121-125`); `MakeVoiceActivity.removeModels()` likewise (`:318-322`); Model Manager delete releases engines first (`ModelManager.kt:111-112`). |

### 4.2 Model downloads

| Item | Kokoro | Zonos | Clone models | Reader URL import |
|---|---|---|---|---|
| HTTPS origin | ✅ `KokoroTts.kt:68` (HF, commit-pinned) | ✅ `ZonosTts.kt:48` | ✅ `VoiceClone.kt:42` (raw.githubusercontent, commit-pinned `80ba83a…`) | ✅ forced `https://` (`BookReaderStore.kt:276`) |
| Redirect scheme check | ❌ any `Location` accepted (`KokoroTts.kt:106`, ≤6 hops, `instanceFollowRedirects=false` `:103`) | ❌ same pattern (`ZonosTts.kt:93`, ≤6 hops `:89`) | ❌ default following, no explicit check | n/a (Jsoup) |
| Timeouts | ✅ 20 s / 60 s (`KokoroTts.kt:104`) | ✅ 20 s / 60 s (`ZonosTts.kt:90`) | ✅ 20 s / 60 s (`VoiceClone.kt:77`) | ✅ 20 s (`BookReaderStore.kt:279`) |
| SHA-256 | ✅ per file during stream + size check (`KokoroTts.kt:97,119,125-126`) | ✅ (`ZonosTts.kt:115`) | ✅ whole-file after joining pieces (`VoiceClone.kt:101-107`) | n/a |
| Size caps | ✅ fixed size table, mismatch ⇒ delete `.part` (`KokoroTts.kt:72-79,126`) | ✅ (`ZonosTts.kt:52-55,115`) | ✅ (`VoiceClone.kt:49-51`) | ✅ 15 MB TXT cap (`BookReaderStore.kt:342`) |
| Zip/tar traversal | n/a — plain files, no archives | n/a | n/a | EPUB/DOCX zips parsed **in memory only** (entries via `getInputStream`, nothing extracted to disk → no zip-slip): `BookReaderStore.kt:532-544` (DOCX `word/document.xml`), `:546-593` (EPUB); PDF via disk-backed PDFBox (`:363-396`) |
| Atomicity | ✅ `.part` + `renameTo` (`KokoroTts.kt:96,127`) | ✅ `.part`, Range-resume (`ZonosTts.kt:91,94-96`) | ✅ `.part` + rename (`VoiceClone.kt:108`) | ✅ copy to cache temp, deleted after import (`BookReaderStore.kt:299,350`) |
| Cancellation | ✅ `cancel()` polled per chunk (`KokoroTts.kt:116`) | ✅ (`ZonosTts.kt` download loop) | ✅ (`VoiceClone.kt:104`) | n/a |

**Findings:** (1) neither manual redirect loop validates the `Location` scheme (`KokoroTts.kt:106`, `ZonosTts.kt:93`) — with global cleartext allowed (`AndroidManifest.xml:40`) a redirect could in principle downgrade; SHA-256/size verification afterwards still catches corruption, but not a malicious same-content swap. (2) `VoiceClone` relies on default redirect following with no explicit scheme check. (3) Open Reader's inline download passes an always-`false` cancel callback (`BookReaderActivity.kt:1616`), so the ~330 MB Kokoro download there cannot be cancelled (the other two entry points can: `TextToSpeechActivity.kt:387-416`, `MakeVoiceActivity.kt:277-316`).

### 4.3 Process isolation, exported components, PendingIntents, RECORD_AUDIO

| Item | Status | Evidence |
|---|---|---|
| Engine off the IME process | **PASS** | All TTS work runs in `:tts` (manifest `:132-161`), `:chat` (`ChatSpeaker`), `:music` (`Announcer`); the IME process only uses voice-typing models. |
| Exported surface | **PASS except ModelProvider** | All TTS activities/service `exported="false"` (`AndroidManifest.xml:132-161`); `ModelProvider` exported but code-gated (`:297-303`, `ModelProvider.kt:28-44`). |
| PendingIntents | **PASS** | All immutable: `FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE` (`ReaderPlaybackService.kt:173`); content intent → `BookReaderActivity` (`:177`); action intents PREV/TOGGLE/NEXT (`:179-192`); no mutable or implicit-intent surprises. |
| Service callbacks | **PASS** | MediaSession controls reach the activity via static `@Volatile` closures wired in a `DisposableEffect` (`ReaderPlaybackService.kt:237-240`, `BookReaderActivity.kt:877-923`) — in-process only, not IPC. |
| RECORD_AUDIO denial | **PASS — graceful** | Permission checked before recording (`MakeVoiceActivity.kt:193`), requested with code `MIC` (`:194`); denial shows "The mic is needed to record. You can pick a file instead." (`:228-231`) and the file-pick path remains available (`:168-173`); no crash, no retry loop. `AudioRecord` constructed under `@Suppress("MissingPermission")` only after the grant (`:204-205`). |
| Network scope | **PASS** | `INTERNET` used only for model downloads and the reader URL import; synthesis itself is 127.0.0.1 (Zonos) or pure JNI (Kokoro). Zonos engine binds loopback only (`ZonosTts.kt:18-20,149-167`). |
| DJ priority/isolation | **PASS** | DJ speech pinned to `THREAD_PRIORITY_LOWEST` (`Extras311d.kt:391-392`), serialised by `ttsLock` (`:384`), idle-unloaded after 10 min (`:373-382`), guarded against stem-splitting (`:544`). |

### 4.4 Native JNI & thread-safety specifics

- Kokoro use-after-free class of bug is addressed by holding the slot lock across load+generate (`KokoroTts.kt:187-193`; test-426 comment at `BookReaderActivity.kt:453` call site) and per-slot `release()` (`KokoroTts.kt:206-212`).
- Zonos `stop()` is `@Synchronized` and destroys the child process (`ZonosTts.kt:193-197`); `start()` re-parses the port from engine stdout (`:170-181`). `TextToSpeechActivity.onDestroy` calls `ZonosTts.stop()` when finishing (`:670-675`); Chat releases engines on idle (`ChatSpeaker.kt:120-126`).
- **Residual race (low):** `KokoroTts.engine()`/`engineAt()` return the raw `OfflineTts` and callers may call `generate` on it while another thread releases/reloads the same slot only if they bypass `generateAt` — `ChatSpeaker.kt:264` and `TextToSpeechActivity.kt:464` do use `engine(...)` + `generateWithCallback` **outside** the slot lock, protected instead by their own session/cancel state (`ChatSpeaker.kt:265`, `TextToSpeechActivity.kt:465`). The two-slot design plus single-user flows make this acceptable, but it is the thinnest lock boundary in the codebase.
- **Residual (low):** `extra-lexicon.txt` is rewritten from whatever process loads an engine (`KokoroTts.kt:160`); identical content + diff-check write (`Pronounce.kt:34-44`) makes torn writes unlikely but not formally impossible across processes.

---

## 5. Licences

- **Source:** all 10 `tts/` files carry `// SPDX-License-Identifier: GPL-3.0-only` on line 1 (verified).
- **Kokoro bundle:** Kokoro-82M v1.0 is Apache-2.0 (hexgrad) per the header comment (`KokoroTts.kt:16`) and the download list **ships the model's LICENSE file** (`KokoroTts.kt:78`). sherpa-onnx runtime Apache-2.0 (`app/build.gradle:128-129`).
- **Zonos bundle:** weights Apache-2.0, C++ runtime MIT — documented in a comment (`ZonosTts.kt:17`) but **no LICENSE file is downloaded** (`ZonosTts.kt:52-55` lists only `backbone-ptq.gguf` + `zac-keep2.gguf`). Against the standing licence rule this is the main gap: the licence text should ship with the model files (as Kokoro does).
- **Clone engines:** `zac-encoder-q8.gguf` / `ssl-teacher-q8.gguf` from the repo's own `servers/ggml` build at a pinned commit (`VoiceClone.kt:42,49-52`) — same repo licence posture; no separate licence artefact shipped.
- **Built-in voices:** `assets/zonos-voices/*.json` contain Zonos reference codes (numeric tensors), not audio samples — no asset-licence concern.
- **Dependencies touching TTS:** sherpa-onnx v2.0.1 (Apache-2.0, JitPack `com.github.k2-fsa.sherpa-onnx`, `app/build.gradle:129`), onnxruntime-android 1.28.0 classes jar (`:133`), Jsoup (`:154`), PDFBox-Android (`:156`), commonmark (`:159-160`) — all permissive/Apache, consistent with the GPL-3.0-only app.

---

## 6. Test coverage vs gaps

**Existing tests (82 LOC total):**

- `app/src/test/java/helium314/keyboard/PronounceTest.kt` (32 LOC): asserts `Pronounce.say(101)`, `ordinal(21)`, `say(1234)` (`:28-30`); prints sample sentences (`:13-27`); loads an external lexicon if present, else falls back to a hard-coded word set (`:9-11`) — so it is deterministic but shallow.
- `app/src/test/java/helium314/keyboard/VoiceCloneTest.kt` (50 LOC): `resample` pitch/length check (`:14-20`), `tidy` silence-trim + peak-normalise (`:22-27`), and an npy round-trip that runs the x86 engine build **only if present on the dev machine**, else validates the npy header format (`:30-49`).

**What is covered:** number/ordinal spelling, windowed-sinc resample, silence trimming/normalisation, npy container format.

**Gaps (no test exists for any of these):**

1. `Pronounce.cleanup/fixWords/soundOut` and the money/time/date/phone regexes (`Pronounce.kt:49-56,110-151,161-171,209-241`) — the largest pure-logic surface, only indirectly exercised.
2. `Pronounce.writeExtraLexicon` content-diff behaviour (`Pronounce.kt:34-44`) — the cross-process shared-file contract.
3. Download verification paths: SHA mismatch, size mismatch, redirect handling (`KokoroTts.kt:100-127`, `ZonosTts.kt:87-115`, `VoiceClone.kt:101-108`) — all mockable with a local `HttpServer`.
4. `VoiceClones.save/list/rename/delete` JSON store (`VoiceClone.kt:115-140`) — pure `JSONObject`, trivially testable; also the `userMade` filtering contract with `ModelProvider`.
5. Kokoro slot locking / release-reload cycling (`KokoroTts.kt:153-212`) and Zonos `start/stop` idempotence — needs Robolectric/mocks; the highest-risk concurrency code has zero automated coverage.
6. `BookReaderStore` parsers and the 15 MB cap (`BookReaderStore.kt:288-352,363-593`).
7. `ModelProvider` traversal guard (`ModelProvider.kt:68-80`) and caller gating.
8. `ChatSpeaker.forSpeech` markdown/emoji stripping (`ChatSpeaker.kt:59-73`).

Note: numerous in-source comments cite "test N" build numbers (e.g. `BookReaderActivity.kt:453`, `ChatSpeaker.kt` underrun comments) — those are manual S24 device tests, not automated unit tests.

---

## 7. Recommendations (no code changed in this audit)

1. Ship a LICENSE file with the Zonos download (mirror `KokoroTts.kt:78`).
2. Validate redirect `Location` scheme is `https` in both manual redirect loops (`KokoroTts.kt:106`, `ZonosTts.kt:93`) and in the clone download.
3. Either drop the spoken-line text from `Extras311d.kt:558` or shorten it to a prefix/length, matching the `tts/` logging convention.
4. Add `android:readPermission` or a signature-level permission to `ModelProvider` (`AndroidManifest.xml:297-303`) as defence in depth.
5. Give Open Reader's download a real cancel path (`BookReaderActivity.kt:1616`).
6. Add the missing unit tests from §6, prioritising download verification (3) and the voice JSON store (4) — both are cheap, deterministic, and guard the privacy claims.