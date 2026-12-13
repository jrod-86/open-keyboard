# Open Read — Architecture & Security/Privacy Map

Audit job 8a (read-only, no source edits). Branch `chore/audit-open-read`, base `28ca7f9`.
Companion doc: `docs/quality/tts-map.md` covers the same code from the TTS-engine angle;
this map focuses on the reader app itself and cross-references rather than repeats.

Open Read is the offline "NaturalReader-style" book reader: import EPUB/PDF/DOCX/RTF/HTML/TXT,
render paragraphs in a teleprompter UI, and read aloud with Kokoro-82M TTS in the background.

---

## 1. File inventory

### 1.1 Core Open Read files (3)

| File | LOC | SPDX | Purpose (1 line) |
|---|---|---|---|
| `app/src/main/java/helium314/keyboard/tts/BookReaderActivity.kt` | 2,592 | GPL-3.0-only (line 1) | Entire Open Read UI + read-aloud engine: library screen, reader screen, import dialogs, voice picker, and the `ReaderSpeaker` synthesis/playback pipeline. |
| `app/src/main/java/helium314/keyboard/tts/BookReaderStore.kt` | 615 | GPL-3.0-only (line 1) | Storage + parsing: SAF import, EPUB/PDF/DOCX/RTF/TXT → paragraph extraction, library index, progress and bookmark persistence. |
| `app/src/main/java/helium314/keyboard/tts/ReaderPlaybackService.kt` | 265 | GPL-3.0-only (line 1) | Foreground MediaSession service: lockscreen/media controls, wake lock, `OpenReader` notification for background playback. |

### 1.2 Shared TTS dependencies used by Open Read (2)

| File | LOC | SPDX | Purpose (1 line) |
|---|---|---|---|
| `app/src/main/java/helium314/keyboard/tts/KokoroTts.kt` | 213 | GPL-3.0-only (line 1) | Kokoro engine wrapper: 27-voice table, model download (SHA-256 verified), 2-slot sherpa-onnx engine cache with per-slot locks. |
| `app/src/main/java/helium314/keyboard/tts/Pronounce.kt` | 242 | GPL-3.0-only (line 1) | Number/word pronunciation preprocessor (`prepare`) applied to reader text before synthesis; extra-lexicon writer. |

### 1.3 Entry points & registration (3)

| File | Lines | Purpose |
|---|---|---|
| `app/src/main/java/helium314/keyboard/latin/HomeShortcuts.kt` | 27, 37–44 | Home-screen pin target: `"open reader"` → `BookReaderActivity` + `app_reader` plugin, pinned via `ShortcutManager` → `ShortcutActivity`. |
| `app/src/main/java/helium314/keyboard/latin/KeyboardMenu.kt` | 549–578 | Keyboard menu tile "Open Read" (554): passes `getSelectedText(0)` as `EXTRA_TEXT` to `BookReaderActivity` (562–566, `FLAG_ACTIVITY_NEW_TASK`, wrapped in `runCatching`). |
| `app/src/main/java/helium314/keyboard/latin/Plugins.kt` | 46 | Plugin registry entry `Plugin("app_reader", "📖 Open Read", ...)`. |

### 1.4 Manifest declarations

`app/src/main/AndroidManifest.xml`:
- Permissions used by the feature: `WAKE_LOCK` (11), `FOREGROUND_SERVICE` (12), `FOREGROUND_SERVICE_SPECIAL_USE` (13), `INTERNET` (17), `POST_NOTIFICATIONS` (20), `READ_EXTERNAL_STORAGE maxSdk32` (26), `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (27).
- Application-wide attributes affecting Open Read: `largeHeap="true"` (39), `usesCleartextTraffic="true"` (40), `allowBackup="true"` (42), `defaultToDeviceProtectedStorage="true"` (43), `directBootAware="true"` (44).
- `BookReaderActivity` (149–157): label "Open Read", `taskAffinity io.github.jrod86.openkeyboard.reader`, **`process=":tts"` (154)**, `launchMode singleTask`, **`exported="false"` (157)**.
- `ReaderPlaybackService` (158–161): **`process=":tts"` (159)**, `foregroundServiceType="mediaPlayback"` (160), **`exported="false"` (161)**.
- `<queries>` block (421–448) contains no reader-specific entries (no TTS engine queries needed — Kokoro is bundled).

### 1.5 Resources

- `app/src/main/res/drawable/ic_menu_reader.xml` — keyboard-menu tile icon.
- `app/src/main/res/drawable-nodpi/open_read_logo.png` — logo referenced at `BookReaderActivity.kt:1877`.

### 1.6 Adjacent but NOT Open Read (kept separate to avoid false positives)

- `app/src/main/java/helium314/keyboard/convert/Readers.kt` (1,051) — document *converter* readers (EPUB/DOCX→Markdown etc.); separate feature, but a useful contrast: it caps total unzipped size at 600 MB (`Readers.kt:34–52`), which Open Read does not.
- `app/src/main/java/helium314/keyboard/music/Audiobooks.kt` (715) — Open Waves music app's audiobooks tab; its own Compose UI, no shared code with Open Read.
- `app/src/main/java/helium314/keyboard/tts/TextToSpeechActivity.kt` (685) — sibling app sharing the `:tts` process; Open Read only imports its `KOKORO` engine-name constant (`BookReaderActivity.kt:1613` → `TextToSpeechActivity.kt:61`).

---

## 2. Entry points, process model & threads

### 2.1 Entry points
1. **Home-screen shortcut** (`HomeShortcuts.kt:27`): pins an intent to `BookReaderActivity` with no extra → library screen.
2. **Keyboard menu** (`KeyboardMenu.kt:554–566`): sends selected text via `EXTRA_TEXT = "text"` (`BookReaderActivity.kt:132`); on launch the text is read from `onNewIntent`/`incomingText` and converted to a book via `fromPastedText` on `Dispatchers.IO` (`BookReaderActivity.kt:782–788`).
3. **Foreground notification / media session**: `ReaderPlaybackService` content `PendingIntent` returns to `BookReaderActivity` (`ReaderPlaybackService.kt:174–177`, `SINGLE_TOP|CLEAR_TOP`).

### 2.2 Process model — PASS (Jarrod's heavy-work rule)
Both Open Read components run in the **`:tts` process**, not the main IME process:
- `BookReaderActivity` → `process=":tts"` (`AndroidManifest.xml:154`).
- `ReaderPlaybackService` → `process=":tts"` (`AndroidManifest.xml:159`).
Same process as the TTS demo app (`TextToSpeechActivity`, manifest:137) and Make Voice (`manifest:146`); main IME is `LatinIME` process (`manifest:53`).

### 2.3 Threads inside `ReaderSpeaker` (BookReaderActivity.kt:242–712)
| Thread | Where | Role |
|---|---|---|
| `open-reader-kokoro-0/1` (fixed pool, 2 threads, `THREAD_PRIORITY_MORE_FAVORABLE`) | 409–415 | 2-slot Kokoro synthesis workers. |
| `open-reader-dispatch` (producer) | 418–486 | Splits text into 10–28-word chunks (`splitSentenceChunks`, 289–303), preloads `KokoroTts.knownWords` (421), submits to slot `seq % 2` with `maxThreads=2` (453); thermal throttle while ≥2 chunks queued and `THERMAL_STATUS_SEVERE` (434–438). |
| `open-reader-play` (consumer, `THREAD_PRIORITY_AUDIO`) | 488–489 | Writes PCM floats to `AudioTrack` (MODE_STREAM, mono 24 kHz, buffer `maxOf(minBuf, rate*4)`, 493–506); edge smoothing/fades at 644–673; `speechBounds` silence threshold 0.012 (676–683); blocking writes in 4,096-byte chunks (685–711). |
| `open-reader-sync` | 514–553 | Polls `playbackHeadPosition` every 25 ms for the teleprompter/highlight. |
| Bounded queue | 401 | `ArrayBlockingQueue(12)` between dispatch and play — backpressure bound. |
Race safety: `gen: AtomicInteger` (261); every callback checks generation; `stop()` bumps gen, abandons audio focus, interrupts threads, `shutdownNow()` the pool (271–286).

Audio focus: `AudioFocusRequest` with `AUDIOFOCUS_GAIN` + `acceptsDelayedFocusGain`, handling LOSS_TRANSIENT (pause), LOSS_TRANSIENT_CAN_DUCK (duck), LOSS (stop) (`BookReaderActivity.kt:362–397`).

---

## 3. Untrusted book-file handling

### 3.1 Zip-slip — PASS (by construction)
EPUB and DOCX entries are never extracted to disk: `BookReaderStore` opens `java.util.zip.ZipFile` and reads entries only via `z.getEntry(path).getInputStream` (`BookReaderStore.kt:546–551` `readStr`, used for `container.xml` and OPF at 553–559, and for `word/document.xml` at 532–544). No `ZipEntry.name` is ever used as a filesystem path, so classic zip-slip (`../../`) cannot escape.

### 3.2 Zip-bomb / entry size caps — GAP
- No per-entry decompressed-size cap in `readStr` (`BookReaderStore.kt:546–551`) — a highly-compressed entry decompresses fully into a `String` in RAM.
- No overall import size cap when copying the SAF stream to cache (`BookReaderStore.kt:299–303` copies the whole stream).
- The only size guard is the TXT cap of 15 MB (`BookReaderStore.kt:342`: `if (fileSize > 15L*1024*1024) throw`) and a binary-content check (`looksBinary`, 344).
- Contrast: the document converter caps total unzipped bytes at 600 MB (`convert/Readers.kt:34–52`).
Severity: medium. A malicious EPUB with a 10 GB-of-zeros entry can drive allocation in `:tts` (mitigated but not bounded by `largeHeap`, manifest:39). Analytical finding, not crash-proven on device.

### 3.3 XXE — PASS (library-behaviour claim)
- DOCX `word/document.xml` parsed with Jsoup `Parser.xmlParser()` (`BookReaderStore.kt:537`).
- EPUB OPF parsed with Jsoup `Parser.xmlParser()` (`BookReaderStore.kt:559`).
Jsoup's XML parser does not resolve external entities (no `DTD`/`EXTERNAL_GENERAL_ENTITY` expansion), so classic XXE/file-disclosure does not apply. This is a library-behaviour claim (jsoup 1.21.2, MIT — `app/build.gradle.kts:153–154`), not a test-proven one.
- `container.xml` is parsed by **regex**, not an XML parser (`BookReaderStore.kt:553`) — no XXE exposure, but brittle (relies on full-path match).

### 3.4 HTML parsing & WebView — PASS (no WebView)
- No WebView anywhere in Open Read; UI is pure Jetpack Compose. No JS execution, no `file://` access from reader content.
- HTML is parsed with Jsoup (`Parser.html` via `htmlToParagraphs`, `BookReaderStore.kt:595`); `extractJsoupParagraphs` strips `script/style/nav/head/noscript/svg` and selects `p/h1-6/li/blockquote` with `wholeText` fallback (597–614). Chapter headings from `h1–h3`/`title` (586–588).
- EPUB fallback path: if OPF parsing yields nothing, all `.xhtml/.html/.htm` entries are scanned in sorted order (574–578). Manifest `itemref` ids decoded with `URLDecoder` (563–573).

### 3.5 PDF memory limits — PASS with caveat
- PDFBox loaded with `MemoryUsageSetting.setupTempFileOnly()` (`BookReaderStore.kt:368`) — page buffers spill to disk.
- PDFBox resource loader initialised once (`BookReaderStore.kt:364–367`).
- Caveat: extracted text is accumulated for the whole book into `allParas` in RAM page-by-page (`BookReaderStore.kt:380–391`) — a 50 MB PDF can still produce a large text corpus in memory (bounded in practice by book length, unbounded in code).

### 3.6 Image limits
- Cover thumbnails rendered via `PdfRenderer` with bitmap size coerced to 80–280 px, ARGB_8888, JPEG q85 (`BookReaderStore.kt:254–272`).
- Book thumbnails decoded with `BitmapFactory.decodeFile` **without `inSampleSize`** (`BookReaderActivity.kt:1793–1798`) and in the media notification (`ReaderPlaybackService.kt:216–221`); bounded because covers are produced capped (3.6), but a pasted-text book has no cover path issue. Minor.

### 3.7 RTF / text handling
- RTF stripped by regex word/control-word filtering (`BookReaderStore.kt:421–434`).
- Text decoded fully into RAM with BOM detection (UTF-8/UTF-16LE/UTF-16BE) and windows-1252 fallback when replacement chars appear (`BookReaderStore.kt:399–411`).
- Dehyphenation/cleanup (`textToParagraphs`, 442–507) and paragraph split at 380 chars (`splitLongParagraphs`, 510–530).

---

## 4. Storage & privacy

### 4.1 Where everything lives — internal, app-private
`BookReaderStore.dir()` = `File(ctx.filesDir, "reader")` (`BookReaderStore.kt:78`):
- `library.json` — book index incl. per-book progress (`BookReaderStore.kt:79`, rewritten wholesale by `updateProgress`, 239–244).
- `book_<id>.json` — chapter/paragraph content (`BookReaderStore.kt:80`, written in `addBook`, 207–213).
- `thumb_<id>.jpg` — cover (`BookReaderStore.kt:81`).
- `bm_<id>.json` — bookmarks, snippet capped at 80 chars (`BookReaderStore.kt:82, 116`).
Preferences: `SharedPreferences "open_reader"` (`BookReaderActivity.kt:133, 719`) — speed/font/theme/voice/highlight/background-play settings (729–754).
Imported SAF streams go to `cacheDir/reader_import_<ts>.tmp`, deleted in `finally` (`BookReaderStore.kt:299–303, 349–351`).
Kokoro model files: `filesDir/tts-models/kokoro-v1` (`KokoroTts.kt:83`).

No external storage writes; SAF (`ActivityResultContracts.OpenDocument`) grants per-URI access without a storage permission (`BookReaderActivity.kt:925`); `READ_EXTERNAL_STORAGE` (manifest:26) is legacy-only for other features, `maxSdkVersion=32`.

Privacy caveats:
- `allowBackup="true"` (manifest:42) — books/library back up to cloud backup by default.
- `defaultToDeviceProtectedStorage="true"` (manifest:43) + `directBootAware="true"` (44) — books readable pre-unlock; good for the foreground service, but means files exist on a locked device.
- Book IDs are `currentTimeMillis + random` (`BookReaderStore.kt:200`) — not user-facing identifiers.

### 4.2 Logging of book text — PASS (metadata only)
- `BookReaderStore.kt:392` — `Log.w` with PDF **title + page count** only.
- `BookReaderActivity.kt:461–463` — `Log.w` chunk RTF diagnostics for the **first 4 chunks** (word counts/lengths, not full sentences).
- `BookReaderActivity.kt:564` — mid-playback wait log (timing metrics).
No paragraph text, no book titles beyond PDF title metadata, no progress values are logged. (Verified by grep of `Log.` calls in the three core files.)

### 4.3 Network — strictly on-demand
- **URL import** (`BookReaderStore.importUrl`, 275–284): user-triggered only (Add-book → URL dialog, `BookReaderActivity.kt:1096–1138`). `Jsoup.connect` with Chrome UA (278), 20 s timeout (279). Scheme handling: a scheme-less URL is forced to `https://` (276), but an explicit `http://` is accepted — combined with app-wide `usesCleartextTraffic="true"` (manifest:40) that permits plaintext import. `docs/quality/tts-map.md` flags the redirect-downgrade concern; same applies here.
- **Kokoro model download** (`KokoroTts.download`, 90–130): commit-pinned Hugging Face HTTPS URL (68), ≤6 manual redirect hops **without scheme validation on redirect targets** (101–106), 20 s connect / 60 s read timeouts (104), `.part` file + SHA-256 verification + atomic rename (96, 125–127). Model files listed with sizes/SHA-256 at 72–79 (model.int8.onnx 114,202,993 B).
- No analytics, no telemetry, no background sync anywhere in Open Read code.

---

## 5. TTS integration (Kokoro / Zonos)

### 5.1 Engine & locking — PASS
- 2 synthesis slots: `slotLocks = Array(2){ Any() }`, per-slot `OfflineTts` caches (`KokoroTts.kt:139–142`).
- `engineAt` is `synchronized(slotLocks[s])` and loads/reuses the engine per slot (153–180, incl. extra-lexicon write via `Pronounce.writeExtraLexicon`).
- `generateAt` holds the slot lock across **load and generate** (187–193) — prevents the test-426 use-after-free class of races.
- Reader uses `slot = seq % 2` with `maxThreads = 2` (`BookReaderActivity.kt:453`), matching the 2-slot design; the dispatch queue (12) bounds in-flight work (`BookReaderActivity.kt:401`).
- `knownWords` is a `@Synchronized` cached `HashSet` (196–204), preloaded before dispatch (`BookReaderActivity.kt:421`).

### 5.2 Zonos — not used by Open Read
Open Read references Zonos only in a doc comment (`BookReaderActivity.kt:127`). All reader synthesis is Kokoro (`TextToSpeechActivity.KOKORO` constant, `BookReaderActivity.kt:1613`; voices from `KokoroTts.VOICES`, 212–233). Zonos lifecycle details live in `docs/quality/tts-map.md` / `voice-map.md`.

### 5.3 Engine lifecycle — GAP (engine never released by the reader)
`KokoroTts.release()` (206–212) is called only by `ModelManager.kt:111`, `Extras311d.kt:318/328/379`, and `ChatSpeaker.kt:123`. The reader's `ReaderSpeaker.stop()` (271–286) stops threads/audio but **never releases the ONNX sessions**, so both slot engines stay resident in `:tts` after Open Read closes. Acceptable (slots are shared with the TTS demo app) but worth knowing: memory stays allocated until the process is killed.

### 5.4 Download cancellation — GAP
Voice-sheet download button calls `KokoroTts.download(ctx, { false }) { p -> downloadProgress = p }` (`BookReaderActivity.kt:1611–1624`) — the cancel callback is hard-coded `{ false }`, so the ~114 MB model download is **not cancellable** once started.

---

## 6. Background playback service (ReaderPlaybackService)

- Foreground service, `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` on Q+ (`ReaderPlaybackService.kt:85–89`); channel `open_reader_playback`, IMPORTANCE_LOW (154–170).
- `onStartCommand` handles STOP/PREV/NEXT/TOGGLE, all **START_NOT_STICKY** (55–92) — no restart storm after process death; service `start()` is wrapped in `runCatching` (242–257) so a denied background start can't crash the reader.
- Wake lock: `PARTIAL_WAKE_LOCK "OpenReader::BackgroundPlayback"`, `setReferenceCounted(false)`, 6-hour timeout (138–147), acquired only while playing (90).
- **PendingIntent flags — PASS**: `piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE` (`ReaderPlaybackService.kt:173`), applied to the content intent (`getActivity` → `BookReaderActivity`, 174–177) and PREV/TOGGLE/NEXT service intents (179–192).
- Lock-screen exposure: notification content title = current paragraph's leading text (`setContentTitle(lastTitle)`, `VISIBILITY_PUBLIC`, 205–209) — **book text is visible on the lock screen** by design; album art via `BitmapFactory.decodeFile` (216–221).
- Service→Activity channel: static `@Volatile` callbacks `onStopRequested/onTogglePlayRequested/onPrevRequested/onNextRequested` (`ReaderPlaybackService.kt:237–240`) — works only because both live in the same `:tts` process (manifest:154,159); wired in `DisposableEffect` (`BookReaderActivity.kt:877–923`).
- `onBind` returns null (38); MediaSession callbacks forward to the same static hooks (43–53); `updateMediaSession` sets metadata (title/artist, album "Open Read") and playback state (104–136).
- Back behaviour: `ON_STOP` lifecycle observer pauses playback when `backgroundPlay` is off (`BookReaderActivity.kt:877–923`); `onDestroy` stops speaker + service (168–172).

---

## 7. Exported components & permissions

| Component | Exported | Notes |
|---|---|---|
| `BookReaderActivity` (manifest:149–157) | **false** (157) | Launched via in-app intents / pinned shortcut; `EXTRA_TEXT` cannot be injected by other apps. |
| `ReaderPlaybackService` (manifest:158–161) | **false** (161) | Media controls arrive via MediaSession/notification, not external binds. |

Permissions actually required by Open Read: `FOREGROUND_SERVICE_MEDIA_PLAYBACK` (27), `WAKE_LOCK` (11), `POST_NOTIFICATIONS` (20, requested at runtime, `BookReaderActivity.kt:143–147`), `INTERNET` (17, on-demand only). No `READ/WRITE_EXTERNAL_STORAGE` needed for SAF import.

Denial handling:
- SAF picker cancelled (`uri == null`) → silently ignored (`BookReaderActivity.kt:926`).
- Import failure → `runCatching` + Toast (`BookReaderActivity.kt:929–936`).
- Notification permission denied → feature still works; only lockscreen/media controls degrade (runtime request 143–147).
- Keyboard-menu launch wrapped in `runCatching` (`KeyboardMenu.kt:562–566`).

---

## 8. Code-structure findings

### 8.1 Monolith
`BookReaderActivity.kt` is 2,592 lines: `OpenReaderApp` composable ≈975 lines (716–1691), `ReaderScreen` ≈460 lines (2132–2592), plus `ReaderSpeaker` (242–712), 10 themes (188–201), voice tables (212–233) and ~8 dialog/sheet composables (948–1554). Splitting candidates: the speaker engine, the library screen, the reader screen, and the dialogs.

### 8.2 Duplication
- Prev/next handling duplicated: service static callbacks (888–906) vs `ReaderScreen` onPrev/onNext (1042–1053) implement the same skip logic twice.
- Identical if/else branches: `if (playing) startReadingFrom(chapterIdx, idx) else startReadingFrom(chapterIdx, idx)` (`BookReaderActivity.kt:1037`).

### 8.3 Main-thread I/O — GAP
- `BookReaderStore.list(ctx)` called inside `remember` on the main thread (`BookReaderActivity.kt:721`).
- `openBook()` runs `loadChapters` + `bookmarks` synchronously on the main thread (770–779).
- `updateProgress` rewrites the entire `library.json` (`BookReaderStore.kt:239–244`) and is invoked from the main thread at 802, 893, 903, 960, 1000, 1036, 1045, 1051, 1237, 1485 — including per spoken paragraph during playback (817–825 schedules progress updates on `Dispatchers.IO`, but the direct calls listed are on main). Large libraries mean a full JSON rewrite per progress tick on the UI thread.
- `BookThumbnail` decodes without sampling (8.3 above, 1793–1798).

### 8.4 SPDX headers — PASS
All three core files plus `KokoroTts.kt` and `Pronounce.kt` carry the GPL-3.0-only SPDX header on line 1.

### 8.5 Dependencies & licences (app/build.gradle.kts:128–176)
- sherpa-onnx v2.0.1 — Apache-2.0 comment (128–129); onnxruntime classes jar (133); foxlet aar (136).
- jsoup 1.21.2 — MIT, commented (153–154).
- pdfbox-android 2.0.27.0 — Apache-2.0, commented "Open Reader (test 405)" (155–156).
- Compose BOM 2025.11.01 (169).
All compatible with the GPL-3.0 rule (Apache-2.0/MIT are GPL-compatible).

---

## 9. Existing unit tests

`app/src/test/` contains **no dedicated Open Read tests**. Related coverage:
- `PronounceTest.kt` — covers `Pronounce.prepare/say/ordinal/writeExtraLexicon`, the only Open Read-adjacent code path with real assertions (28–30); depends on an external Kokoro lexicon via `System.getProperty("kokoro.lexicon")` with a fallback path (line 9).
- Other suites (`VoiceCloneTest`, `ChromaprintTest`, keyboard/media/tools tests, `robolectric.properties`) are unrelated to Open Read.
Untested critical paths: EPUB/DOCX/RTF parsing, zip handling, library persistence, the speaker generation race guard.

---

## 10. Findings summary

| # | Area | Verdict | Evidence |
|---|---|---|---|
| 1 | Zip-slip | PASS (entries never touch disk) | `BookReaderStore.kt:546–551, 532–544` |
| 2 | Zip-bomb / size caps | **GAP** (no per-entry or total cap; TXT-only 15 MB cap) | `BookReaderStore.kt:546–551, 299–303, 342` |
| 3 | XXE | PASS (Jsoup XML parser, library-behaviour claim) | `BookReaderStore.kt:537, 559` |
| 4 | WebView JS/file access | PASS (no WebView at all) | whole-file grep; Compose-only UI |
| 5 | PDF memory | PASS w/ caveat (`setupTempFileOnly`; text accumulates in RAM) | `BookReaderStore.kt:368, 380–391` |
| 6 | Image decode limits | PASS for covers (80–280 px); minor: no `inSampleSize` | `BookReaderStore.kt:254–272`; `BookReaderActivity.kt:1793–1798` |
| 7 | Storage location | PASS (internal `filesDir/reader`, CE storage) | `BookReaderStore.kt:78–82`; manifest:43 |
| 8 | Book-text logging | PASS (metadata/metrics only) | `BookReaderStore.kt:392`; `BookReaderActivity.kt:461–463, 564` |
| 9 | Process isolation | PASS (`:tts`) | manifest:154, 159 |
| 10 | Kokoro slot locking | PASS (lock across load+generate) | `KokoroTts.kt:139–142, 156, 187–193` |
| 11 | Zonos usage | N/A (comment only) | `BookReaderActivity.kt:127` |
| 12 | Engine release | **GAP** (reader never calls `KokoroTts.release()`) | `KokoroTts.kt:206–212`; callers list §5.3 |
| 13 | PendingIntent flags | PASS (`FLAG_IMMUTABLE` everywhere) | `ReaderPlaybackService.kt:173` |
| 14 | Wake lock | PASS-ish (partial, 6 h timeout, non-ref-counted) | `ReaderPlaybackService.kt:138–147` |
| 15 | Network | On-demand only; https forced for scheme-less URLs but explicit http accepted; app-wide cleartext allowed | `BookReaderStore.kt:275–284`; manifest:40 |
| 16 | Model download | HTTPS commit-pinned + SHA-256; redirects unvalidated; **not cancellable from UI** | `KokoroTts.kt:68, 101–106, 125–127`; `BookReaderActivity.kt:1611–1624` |
| 17 | Exported components | PASS (both `exported="false"`) | manifest:157, 161 |
| 18 | Permissions & denial | PASS (SAF, runtime POST_NOTIFICATIONS, Toast/runCatching) | `BookReaderActivity.kt:143–147, 925–936`; `KeyboardMenu.kt:562–566` |
| 19 | Lock-screen text exposure | By design (VISIBILITY_PUBLIC paragraph title) | `ReaderPlaybackService.kt:205–209` |
| 20 | Backup exposure | `allowBackup="true"` backs books up | manifest:42 |
| 21 | Code structure | **GAPS**: 2,592-line monolith, duplicated skip logic, main-thread library/progress I/O | §8 |
| 22 | SPDX headers | PASS (GPL-3.0-only, line 1 of all 5 files) | each core file line 1 |
| 23 | Unit tests | **GAP** (none for reader; PronounceTest adjacent) | §9 |

Suggested follow-ups (not done here — read-only job): per-entry + total import size caps in `BookReaderStore`; move `list`/`openBook`/`updateProgress` off the main thread (or debounce `library.json` rewrites); split `BookReaderActivity.kt`; cancellable model download; add JVM tests for the parsers.