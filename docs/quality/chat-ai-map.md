# Chat & Offline AI Tools — Architecture, Security & Privacy Map

> Audit map (read-only). Branch: `chore/audit-chat-ai`. Date: 2026-12-13.
> Scope: `:chat` Chat buddy + `WriterService`, `WritingTools.kt`, `SmartCompose.kt`, `TranslatePanel.kt`,
> `MadladTranslator.kt`, `ScanTextActivity.kt`, `PaddleOcr.kt`, `AiWriter*`, `ModelProvider/Manager`,
> `helium314.keyboard.convert.*`, manifest declarations, and unit tests.
> Every finding below cites exact `file:line`. Paths are relative to the repo root. Line counts are
> authoritative (`(Get-Content f).Count`), verified after earlier stale measurements were corrected.

---

## 1. File inventory (line counts + purpose)

| File | LOC | Purpose (1 line) |
|---|---|---|
| `app/src/main/AndroidManifest.xml` | 449 | Declares all app components incl. the AI surface: WriterService, ChatActivity, AiWriterActivity, ScanTextActivity, ConverterActivity, ModelProvider. |
| `app/src/main/java/helium314/keyboard/latin/WriterService.kt` | 202 | `:chat` process Service + `WriterClient` helper: Messenger IPC that runs offline-LLM generation in the chat process and streams text pieces back. |
| `app/src/main/java/helium314/keyboard/latin/ChatActivity.kt` | 896 | Full-screen chat buddy UI in `:chat`; local Qwen chat turns, voice talk-mode, per-chat history. |
| `app/src/main/java/helium314/keyboard/latin/ChatPersonalities.kt` | 203 | Chat persona presets, `SavedChat` model, `ChatStore` JSON persistence to internal `filesDir/chat/chats`, chat title derivation. |
| `app/src/main/java/helium314/keyboard/latin/WritingTools.kt` | 691 | Offline LLM core: model catalogue/download/verification, local or remote (via `WriterClient`) generation, rewrite/continue/summarise actions, idle model freeing. |
| `app/src/main/java/helium314/keyboard/latin/SmartCompose.kt` | 205 | Inline "continue typing" suggestion chip; privacy gating (incognito, password-ish fields); asks idle LLM for ≤16 tokens. |
| `app/src/main/java/helium314/keyboard/latin/TranslatePanel.kt` | 340 | Offline translation panel (Foxlet/Bergamot + MADLAD fallback) with recent-language prefs, undo pill, voice-translate entry. |
| `app/src/main/java/helium314/keyboard/latin/MadladTranslator.kt` | 196 | MADLAD-400 3B GGUF translator (Khmer): download + SHA-256 verify, JNI load via `OfflineTranslator`, 90 s idle unload. |
| `app/src/main/java/helium314/keyboard/latin/ScanTextActivity.kt` | 561 | Camera-scan text: ACTION_IMAGE_CAPTURE → Tesseract/PaddleOCR, text preview → clipboard. |
| `app/src/main/java/helium314/keyboard/latin/PaddleOcr.kt` | 195 | PaddleOCR PP-OCRv4 ONNX models: download-with-hash, ONNX Runtime det/rec inference, tensor/bitmap cleanup. |
| `app/src/main/java/helium314/keyboard/latin/AiWriter.kt` | 334 | AI-writer plugin: voice ask regex, mic option, write() → `WritingTools.generate`, result handling + undo. |
| `app/src/main/java/helium314/keyboard/latin/AiWriterActivity.kt` | 166 | Lightweight request UI for the writer plugin (mic capture → generate → insert); runs in **main IME process**. |
| `app/src/main/java/helium314/keyboard/latin/ModelManager.kt` | 143 | Model list/downloaded-state management; `chat` folder excluded from generic sweep; delete guards; trust badge. |
| `app/src/main/java/helium314/keyboard/latin/ModelProvider.kt` | 92 | Exported read-only ContentProvider exposing downloaded model files to enabled plugins (UID-gated). |
| `app/src/main/java/helium314/keyboard/convert/Converter.kt` | 213 | Conversion engine: input copy/size caps, temp workspace, MediaStore.Downloads output. |
| `app/src/main/java/helium314/keyboard/convert/DocModel.kt` | 110 | Document model (Doc/Block/Run/Kind) + format enum `Fmt` (PDF…ODP, images) with aliases and target mapping. |
| `app/src/main/java/helium314/keyboard/convert/Readers.kt` | 1051 | In-memory unzip + per-format readers: DOCX/ODT/PPTX/XLSX/ODS/CSV/RTF/TXT/HTML/EPUB/PDF. |
| `app/src/main/java/helium314/keyboard/convert/Writers.kt` | 822 | Per-format writers (PDF/image/DOCX/ODT/HTML/MD/text/RTF/EPUB/xlsx/ods/csv) with escaping. |
| `app/src/main/java/helium314/keyboard/convert/ConverterActivity.kt` | 455 | Exported SEND/SEND_MULTIPLE converter UI in `:convert`: pick shared file → convert → open/share. |
| `app/build.gradle.kts` | — | Dependency manifest (see §7). compileSdk/targetSdk 37, minSdk 28 (:10,:15,:14). |

---

## 2. Entry points, processes, IPC, threads, JNI

### 2.1 Process map (from `AndroidManifest.xml`)

| Component | Process | Exported | Manifest lines |
|---|---|---|---|
| `LatinIME` (main IME) | main | true, `BIND_INPUT_METHOD` | :53–:55 |
| `ChatActivity` | `:chat` | false | :178–:186 (process :183, exported :186) |
| `WriterService` | `:chat` | false, **no `android:permission`** | :195–:197 |
| `AiWriterActivity` | **main** (no `process` attr) | false | :171–:177 |
| `StickerMakerActivity` | `:tools` | false | :162–:170 |
| `ScanTextActivity` | `:tools` | false | :288–:294 (process :293) |
| `ConverterActivity` | `:convert` | **true**, filters SEND + SEND_MULTIPLE only | :255–:267 (process :261, exported :263, filters :265–:266) |
| `ModelProvider` | main | **true**, action `io.github.jrod86.openkeyboard.MODELS` | :297–:301 (exported :299, action :301) |
| `FileProvider` | main | false | :304–:306 |
| `ClipboardContentProvider` | main | false | :392–:396 |
| `MusicService` | (music) | true | :233–:241 |

Application attributes: `largeHeap="true"` :39, `usesCleartextTraffic="true"` :40, `allowBackup="true"` :42, `directBootAware` :44.
No `CAMERA` permission anywhere in the manifest (camera goes via `ACTION_IMAGE_CAPTURE`, see §4.4).

### 2.2 Entry points

- **SmartCompose** is triggered from the IME itself: `LatinIME.java:1092` (`onUpdateSelection`, method at :1066) calls `SmartCompose.INSTANCE.onTextChanged(this)`; the suggestion chip is shown in `setSuggestedWords` at `LatinIME.java:1490` and `:1618`. Voice pause/resume hooks: `VoiceInputController.kt:173/:177/:436`. Busy readouts: `LagWatch.kt:40`, `SpeedMeter.kt:72`.
- **TranslatePanel** tiles: `KeyboardMenu.kt:525` (Translate), `:527` (voice translate); suggestion-strip entry `SuggestionStripView.kt:509`; voice path `VoiceInputController.kt:486` → `TranslatePanel.translateBlocking` (`TranslatePanel.kt:99`).
- **AiWriter**: plugin action gated by `Plugins.isOn("writing")` (`AiWriter.kt:218`); voice ask regex `AiWriter.kt:292`, gates `:301`.
- **ConverterActivity**: intent-filter entry only (`SEND`/`SEND_MULTIPLE`, manifest :265–:266); shared URIs read at `ConverterActivity.kt:103–104`.

### 2.3 IPC: WriterService ↔ WriterClient (Messenger, not AIDL)

There is no `aidl/` directory; IPC is `Messenger` + `Bundle` over a plain `ServiceConnection`:

- Server side (`WriterService.kt`): `onBind` returns `Messenger(handler).binder` (:79); `Handler(Looper.getMainLooper())` (:36); message codes ASK(1)/CANCEL(2)/FREE(3)/PIECE(10)/DONE(11) (:93–:97). ASK → `WritingTools.askIfIdle` (:50) or `generateFor` (:51); generation on `CoroutineScope(SupervisorJob() + Dispatchers.Default)` (:33), jobs tracked in `ConcurrentHashMap<Int, Job>` (:34); result pieces throttled to >100 ms (:53) and replied as PIECE messages (:55); failures `Log.w("writing failed")` (:62); DONE (:66); CANCEL (:69); FREE (:70). `onTrimMemory ≥ RUNNING_LOW` → `freeIfIdle` (:81–:83); `onDestroy` cancels all jobs (:87).
- Client side (`WriterClient` object, `WriterService.kt:104+`): replies delivered on a main-thread Handler (:112); `onBindingDied` → `lost("the writing helper stopped")` (:127); connect guarded by `withTimeoutOrNull(15_000)` (:151); `ask()` sends `Bundle` with system/prompt/max/ifIdle/quickOnly/modelId/pieces (:175–:178); auto-unbind scheduled `postDelayed(unbindLater, 3 * 60_000L)` (:193) with `unbindLater` (:154); `free()` (:198–:200).
- Privacy: prompt text travels as Bundle strings in-process-UID IPC; **only errors and metadata are logged** (e.g. `WriterService.kt:62`).

### 2.4 Threads / coroutines / timeouts

| Concern | Location |
|---|---|
| Generation scope (Default, SupervisorJob) | `WriterService.kt:33` |
| Generation timeout 180 s (remote path) | `WritingTools.kt:198` |
| Bind timeout 15 s | `WriterService.kt:151` |
| Idle model free | `WritingTools.kt:635–642` (`Log.i "writing model freed"`) |
| MADLAD 90 s idle unload (scheduled executor) | `MadladTranslator.kt:148` |
| Foxlet fixed pool of 2 threads + 60 s idle model retention | `TranslatePanel.kt:56–59` (`Foxlet.create` :56, `Threading.Fixed(2)` :58, `ModelRetention.Idle(60.seconds)` :59) |
| Converter IO | `ConverterActivity.kt:150` and `:162` (`withContext(Dispatchers.IO)`) |
| Chat warm-on-resume | `ChatActivity.kt:210`, `:667`; `WritingTools.warmChat` :235 |

### 2.5 Native / JNI surface

- `com.arm.aichat` (`libs/llama-android.aar`, `app/build.gradle.kts:139`): llama.cpp JNI used by `WritingTools` and `OfflineTranslator.load(ctx, path, 4)` at `MadladTranslator.kt:134`.
- Foxlet/Bergamot (`libs/foxlet-0.5.0.aar`, `app/build.gradle.kts:136`): offline MT in `:chat`/main via `TranslatePanel.kt:56`.
- ONNX Runtime (`libs/onnxruntime-android-1.28.0-classes.jar`, `app/build.gradle.kts:133`; natives `libonnxruntime4j_jni*.so` in `app/src/main/jniLibs/arm64-v8a`): PaddleOCR in `PaddleOcr.kt`.
- Tesseract4Android (`app/build.gradle.kts:142`): `TessBaseAPI` at `ScanTextActivity.kt:385`, recycled :413.
- sherpa-onnx (`app/build.gradle.kts:129`, `libsdjni.so`): voice only — outside this audit's scope.
- `app/src/main/jni` is upstream Helium LatinIME C++ (dictionary/suggest) — **not** part of the AI stack.

---

## 3. Security & Privacy Checklist (every item, exact citations)

### 3.1 Typed / chat / OCR text privacy

| Check | Verdict | Evidence |
|---|---|---|
| Saved chats stored where? | Internal app storage only | `ChatPersonalities.kt:153` `dir() = File(ctx.filesDir, "chat/chats")`; per-chat JSON write `:162` (`File(dir, "${c.id}.json").writeText`), read `:168`; migration from old `chat/conversation.json` :176/:184–:192. |
| Saved-chat size caps | Yes | `ChatPersonalities.kt:161` keeps only `takeLast(300)` messages per chat. |
| Chat content in logs? | No — only metadata | `ChatActivity.kt:311` (`Log.w("chat turn failed")`), `:317` (`Log.i("refused harmless chat, asking again")`), `:328` (`Log.i("answered ${answer.length} chars in ... ms")`) — lengths/timings only. |
| Chat prefs scope | `getSharedPreferences("chat")` `ChatActivity.kt:92`; voice prefs `voice_<id>` :766/:789; last-chat pointer :491–:492/:504; history cap 12 messages :83. |
| Writer prompt content in logs? | No | `WritingTools.kt:545` (`Log.w("writing help failed")`), `WriterService.kt:62`, idle-free log is metadata-only (`WritingTools.kt:635–642`). Undo history keeps text in memory only (`WritingTools.kt:313`, `AiWriter.kt:244/:312/:330`). |
| Translation text in logs? | No | `TranslatePanel.kt:298` (`Log.w("translation failed")`), `:107` voice path; `MadladTranslator.kt:142` logs char counts/timings only. |
| OCR text in logs? | No | `ScanTextActivity` logs only status/exception metadata; OCR result goes to clipboard via `useText()` `ScanTextActivity.kt:464/:467`. |
| SmartCompose incognito gating | **Yes** | `SmartCompose.kt:84` — `if (sv.mIncognitoModeEnabled \|\| !sv.mInputAttributes.mShouldShowSuggestions) return false`. |
| SmartCompose password-ish field gating | **Yes** | `SmartCompose.kt:81–96`: `allowed()` requires plugin on + model ready (:82), blocks Chat's own box (`privateImeOptions` startsWith `CHAT_OPTION`, :87), requires `TYPE_CLASS_TEXT` (:90), rejects 9 variations PASSWORD/VISIBLE_PASSWORD/WEB_PASSWORD/EMAIL_ADDRESS/WEB_EMAIL_ADDRESS/URI/FILTER/PERSON_NAME/POSTAL_ADDRESS (:91–96). |
| SmartCompose context window | Yes | `getTextBeforeCursor(400)` `SmartCompose.kt:104`; sends `before.takeLast(300)`, maxTokens 16 via `askIfIdle` :124. |
| WritingTools self-gating | **None** — gating lives at SmartCompose entry | `WritingTools.kt` has no incognito/password check; user-initiated paths (rewrite :496, AiWriter :175–:176) always send text. Context slice: 8000 chars before/after cursor `WritingTools.kt:515–516`; translate slice 20000 chars `TranslatePanel.kt:266–267/:308–309/:326`. |
| TranslatePanel incognito gating | **None** (user-initiated tile) | No incognito check in `TranslatePanel.kt`; entry points `KeyboardMenu.kt:525/:527` are explicit user actions. |
| Recent-language prefs | `TranslatePanel.kt:44` (key), max 4 entries :256 — language codes only, no content. |
| Converter recent-outputs pref | Metadata only | `ConverterActivity.kt:440–455` stores last 30 outputs' name/uri/mime/size (prefs `"converter"` :407); no file content. |
| `allowBackup="true"` | Notable | Manifest :42 — chat JSON in `filesDir` is included in cloud backup/transfer. |

### 3.2 Process isolation & IPC

| Check | Verdict | Evidence |
|---|---|---|
| `:chat` separation (chat + LLM) | Yes | ChatActivity `:chat` (manifest :183) and WriterService `:chat` (:196); generation never runs in the IME process. Local-path guard `check(!remote)` `WritingTools.kt:317` ensures in-process load only happens when already local. |
| `:tools` separation (scan/stickers) | Yes | ScanTextActivity :293; StickerMakerActivity :162–:170. |
| `:convert` separation | Yes | ConverterActivity :261. |
| WriterService protection | **Weak-ish but OK** | `exported="false"` (:197) means only same-UID apps/components can bind; but **no `android:permission` attribute** — protection relies solely on exported=false + same UID. No AIDL surface; Messenger+Bundle only (:79, :175–:178). |
| AiWriterActivity process | **Main IME process** | Manifest :171–:177 has no `android:process` — the Activity UI lives in the IME process, but generation is delegated to `:chat` via `WritingTools.remote` (`WritingTools.kt:161` remote = process name has no `':'`). |
| Exported components in scope | ConverterActivity (SEND/SEND_MULTIPLE only, :263–:266), ModelProvider (:299–:301), MusicService (:233, out of scope). |
| ModelProvider access control | **Yes** | Caller UID check `ModelProvider.kt:30` (`Binder.getCallingUid()`), must be an enabled command/action plugin :35–:36; non-reader mode → `SecurityException("Models are read only")` :69; unknown caller → SecurityException :70; canonical-path traversal guard `startsWith(root.path + File.separator)` :74–:76; `MODE_READ_ONLY` open :79; refusals logged with package names. |
| PendingIntents in audited scope | **None** | Whole-tree grep: no PendingIntent in `latin/` or `convert/`; the only ones are `media/ImageJob.kt:315–316`, `music/Extras311c.kt:116–118/:142–146`, `music/FileFixer.kt:22`, `music/MoodScan.kt:187–188`, `music/MusicActivity.kt:429–433`, `music/MusicService.kt:152–154`, `music/PopularityScan.kt:151–152`, `tts/ReaderPlaybackService.kt:173–180` — all out of scope, all FLAG_IMMUTABLE. |
| Camera grant hygiene | Yes | FileProvider `$packageName.media` URI `ScanTextActivity.kt:173` + `FLAG_GRANT_WRITE_URI_PERMISSION` :176; FileProvider itself exported=false (manifest :304–:306). |
| Open/share grants | Yes | `FLAG_GRANT_READ_URI_PERMISSION` on MediaStore URIs, `ConverterActivity.kt:410/:418`. |

### 3.3 Model downloads & untrusted files

| Check | Verdict | Evidence |
|---|---|---|
| All model URLs HTTPS | Yes | WritingTools QUICK :51 and BETTER :56 (huggingface.co); `MadladTranslator.kt:25–26` (huggingface.co); `ScanTextActivity` tessdata_best `BEST_URL` raw.githubusercontent.com :557; `PaddleOcr.kt:158–165` (DET/REC/DICT, huggingface.co). |
| SHA-256 verification | **Yes, everywhere** | `WritingTools.verified()` SHA-256 + exact size `:328–331`; called before load :203/:269. `MadladTranslator` :108–116, expected hash :27, size :28; re-verify before load :132. `PaddleOcr.download()` streams to `.part` while hashing `:180–181`, verifies hash **and** exact size :191, renameTo :192. tessdata `eng.part` + hash + size `ScanTextActivity.kt:239–251` (`BEST_SHA256` :558). |
| `.ok` completion markers | Yes | `WritingTools.kt:147` marker check; download via DownloadManager :130 with `setDestinationUri` :134; `MadladTranslator` enqueue :92 / destination :96. |
| Redirect scheme checks | **Missing** | No code re-validates the scheme after redirects: `DownloadManager` defaults (WritingTools :130, Madlad :92) and `HttpURLConnection` (`PaddleOcr.kt:182`) follow redirects without a scheme allowlist. Compounded by `usesCleartextTraffic="true"` (manifest :40). |
| zip-slip in convert/ readers | **N/A by design** | `Readers.kt:34–45` `unzip()` streams `ZipInputStream` into an in-memory `Map` — nothing is extracted to disk, so `../` traversal has no filesystem effect; entry names `trimStart('/')` :45; duplicates overwrite; `resolvePath()` handles `..` with `removeAt` guard :71–:76 (used by epub spine :996–:1013). |
| Zip size caps | Partial | 600 MB decompressed total cap `Readers.kt:44`; input capped 200 MB pre-check `Converter.kt:151` + streaming total cap :160 (`MAX_BYTES = 200L*1024*1024` :24). **No per-entry cap** (see finding F6). |
| XXE | Low risk | `Readers.kt:54` `xml()` uses `Jsoup.parse(..., Parser.xmlParser())` — Jsoup's XML parser does not fetch/expand external entities. |
| Network fetches inside readers/writers | None | All resources resolved from the in-memory unzipped map; HTML `data:` URIs decoded locally `Readers.kt:873`. |
| Untrusted-HTML sanitisation | Yes (escape on write) | `Writers.kt:36–41` `esc()` escapes `& < > "` and strips control chars; used by every output writer (docx links :324/:317, odt :426/:429/:453, html/markdown :525/:527, xlsx inlineStr :777). HTML reader skips script/style/iframe etc. `Readers.kt:866`. |
| Formula injection (sheets) | Mitigated | `Writers.kt:728` `isNumber` regex prevents formula strings into `<v>`; csv quoting :732. |
| Row/col/grid caps | Yes | XLSX rows 200 000 `Readers.kt:556`, cols 16 384 :562; ODS repeat caps 200/1000 :630, 50/1000 :634, grid>200 000 :635; RTF style regex `take(400_000)` :700; pdf pages 300 cap `Writers.kt:236`. |
| Output filename sanitisation | Yes | `Converter.kt:176` strips `[\\/:*?"<>|]` → space, `.take(100)`; MediaStore.Downloads `RELATIVE_PATH` :180–:183; IS_PENDING flow :183–:190; temp workspace cleared each run :53 + finally :68. |

### 3.4 Permissions & resource leaks

| Check | Verdict | Evidence |
|---|---|---|
| CAMERA permission | **Not needed — none declared** | `ScanTextActivity.kt:174` `Intent(MediaStore.ACTION_IMAGE_CAPTURE)` with FileProvider URI :173; denial handling `runCatching` → Toast "No camera app found" :177–:178; result validated `photoFile.length()>0` :191. |
| Scan photo lifecycle | **Leak (minor)** | Cache path `cacheDir/media/scan.jpg`, deleted before each capture :171–:172 — but **not deleted after use**; the last scan image persists in the cache dir. |
| OCR native/ONNX handles | Yes | `paddle?.use {}` `ScanTextActivity.kt:317`; `PaddleOcr.close()` det/rec/options :35; OnnxTensor `.use` :59–:60/:117–:118; bitmap recycles :49/:108–:109; crash marker files per build :298–:310; Tesseract `api.recycle()` :413, `image.recycle()` :414. |
| PDF/image writer handles | Yes | `bmp.recycle()` `Writers.kt:166`; image recycles :244/:267/:285; software bitmap allocator with target size :64–:70. |
| LLM idle cleanup | Yes | `WritingTools.freeIfIdle` :635–:642; WriterService trimMemory :81–:83, onDestroy cancel :87; MADLAD 90 s unload `MadladTranslator.kt:148`. |
| Service bind lifecycle | Yes | 15 s connect timeout `WriterService.kt:151`; 3-min auto-unbind :193; `onBindingDied` handled :127. |
| Converter temp workspace | Yes | deleteRecursively before :53 and in finally :68 (`Converter.kt`). |

### 3.5 Licence headers, dependencies, tests

| Check | Verdict | Evidence |
|---|---|---|
| SPDX headers on audited files | **All present** | GPL-3.0-only at line 1 of all 13 audited `latin/` files (WriterService, ChatActivity, ChatPersonalities, WritingTools, SmartCompose, TranslatePanel, MadladTranslator, ScanTextActivity, PaddleOcr, AiWriter, AiWriterActivity, ModelManager, ModelProvider) and the `convert/` files (Writers.kt:1, ConverterActivity.kt:1 verified). |
| Dependencies (Jarrod's GPL rule) | See §7 | All in-scope deps are open-source (Apache/MIT/BSD/GPL-compatible); local AARs ship llama.cpp (MIT) and Foxlet/Bergamot (MPL-2.0). |
| Unit tests for this surface | **None** | All 27 files in `app/src/test/` audited (list in §7): nothing covers chat/writer/convert/translate/OCR. |

---

## 4. Findings & gaps (ranked)

- **F1 — `usesCleartextTraffic="true"`** (`AndroidManifest.xml:40`). Weakens the "all AI traffic is HTTPS" claim: even though every hard-coded model URL is HTTPS (§3.3), a redirect or a future URL could fall back to cleartext app-wide. Consider scoping cleartext to a network-security-config or removing the flag.
- **F2 — No redirect-scheme validation** in `DownloadManager` (`WritingTools.kt:130`, `MadladTranslator.kt:92`) or `HttpURLConnection` (`PaddleOcr.kt:182`). Combined with F1, an intermediate redirect could downgrade the scheme; SHA-256/size verification (§3.3) still catches corrupted/substituted payloads afterwards.
- **F3 — WriterService has no `android:permission`** (`AndroidManifest.xml:195–197`). Protected only by `exported="false"` + same-UID binding; any same-UID component (i.e. the app itself, incl. WebView-free code paths) can bind and drive ASK/CANCEL/FREE. Low risk today, but a named signature-level permission would harden it.
- **F4 — AiWriterActivity runs in the main IME process** (`AndroidManifest.xml:171–177`, no `android:process`). The heavy work is delegated to `:chat` (via `WritingTools.remote`, :161), so typing latency is protected, but the Activity itself adds memory/leak surface to the IME process; consider moving it to `:chat`.
- **F5 — No incognito/password gating on user-initiated AI paths**: SmartCompose gates well (`SmartCompose.kt:84/:91–96`) but `TranslatePanel` and `AiWriter.write` (`AiWriter.kt:175–176`) have no equivalent check — by design (explicit user action), worth documenting as intentional. Also missing in SmartCompose: no `TYPE_TEXT_FLAG_NO_SUGGESTIONS` check and no generic `privateImeOptions` privacy flag beyond the Chat box.
- **F6 — No per-zip-entry decompression cap** in `Readers.kt:34–45` (only the 600 MB total cap :44). A zip bomb could allocate up to 600 MB in heap before aborting; `largeHeap="true"` (manifest :39) makes this survivable but it's still heap pressure in `:convert`.
- **F7 — Last scan photo persists in cache** (`ScanTextActivity.kt:171–172` delete-before only). Cleared by Android under storage pressure; consider deleting after `useText()` (`:464`).
- **F8 — Dead ACTION_VIEW branch**: `ConverterActivity.kt:105` handles `ACTION_VIEW` data, but the manifest declares no VIEW filter (:265–:266 only). Unreachable via intent filters; harmless but misleading.
- **F9 — Zero unit tests for this entire surface** (§3.5). `WritingTools.verified()` hashing, `Readers.kt` unzip caps, `ModelProvider` traversal guard, and `SmartCompose.allowed()` are all cheap Robolectric/JUnit targets.
- **F10 — `allowBackup="true"`** (manifest :42) includes saved chats (`filesDir/chat/chats`, `ChatPersonalities.kt:153`) in backups. Intentional or not, it's a privacy surface worth an explicit decision.

**No finding on**: prompt/translation/OCR content logging (none found — only metadata, §3.1); AIDL surface (none — Messenger only, §2.3); PendingIntents in scope (none, §3.2); zip-slip (N/A, in-memory unzip, §3.3); XXE (Jsoup posture, §3.3); CAMERA permission (not used, §3.4).

---

## 5. Dependency audit (`app/build.gradle.kts`)

Key in-scope dependencies (line refs):

- `sherpa-onnx v2.0.1` :129 (voice; `libsdjni.so`) — out of AI-tools scope.
- `libs/onnxruntime-android-1.28.0-classes.jar` :133 (MIT) — PaddleOCR inference.
- `libs/foxlet-0.5.0.aar` :136 (MPL-2.0, Mozilla Bergamot) — offline MT.
- `kotlinx-coroutines-android 1.10.2` :137 (Apache-2.0).
- `libs/llama-android.aar` :139 (`com.arm.aichat`; llama.cpp MIT) — LLM/translation JNI.
- `datastore-preferences 1.2.0` :140 (Apache-2.0); `tesseract4android 4.8.0` :142 (Apache-2.0).
- `jsoup 1.21.2` :154 (MIT); `pdfbox-android 2.0.27.0` :156 (Apache-2.0); `commonmark 0.24.0 + ext-gfm-tables` :159–:160 (BSD); `kotlinx-serialization-json 1.11.0` :163 (Apache-2.0).
- Test stack :179–:185: kotlin-test, JUnit 4.13.2, mockito-core 5.23.0, Robolectric 4.16.1.
- Build: compileSdk/targetSdk 37 (:10/:15), minSdk 28 (:14), versionName 4.3-beta1 (:17), abiFilters armeabi-v7a + arm64-v8a (:19–:20), ndkVersion 28.0.13004108 (:95), external native build :90.

None of these violate the GPL-3.0-only rule for the shipped app (GPL-compatible or permissive; local AARs are open source).

---

## 6. Test coverage status (`app/src/test/`)

27 test files, **none** covering this audit surface:

- Root: CharacterIteratorTest, InputTest, KeyboardParserTest, KeySpecParserTest, LayoutTest, PronounceTest, SaveGestureDataTest, Shadows, SpellCheckerTest, SubtypeTest, VoiceCloneTest, WordIteratorTest, XLinkTest.
- `latin/`: DictionaryTest, InputLogicTest, LocaleUtilsTest, ScriptUtilsTest, StringUtilsTest, SuggestTest.
- `media/StickerSharePolicyTest`; `music/`: ChromaprintTest, LoudnessTest, PlaylistImportTest, PopularityTest, StemsTest, TagWriterTest; `tools/BuildEmojiDictTest`.

Gap (F9): no tests for WriterService/WriterClient protocol, WritingTools model verification, ChatStore persistence, SmartCompose.allowed(), TranslatePanel/Madlad paths, PaddleOcr download/verify, convert/ readers (unzip caps, DOCX/ODT/HTML parsing), ModelProvider guard.

---

## 7. Method note

All line numbers verified against the working tree on `chore/audit-chat-ai` (2026-12-13); earlier stale counts for ScanTextActivity/WritingTools/ChatActivity were re-measured. Read-only audit: no source, test, or Gradle files modified; no `assembleDebug` run.