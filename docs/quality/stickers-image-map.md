# Stickers, GIFs & Local Image Maker — Architectural & Security/Privacy Map (audit-stickers-image)

- **Date:** 2026-12-13 • **Branch:** `chore/audit-stickers-image` • **Base:** `52e9275`
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code changed, no build run.
- **Scope:** `app/src/main/java/helium314/keyboard/media/` (24 files, ~6,446 LOC), its manifest declarations, `app/src/main/res/xml/media_paths.xml`, the IME entry points in `latin/KeyboardMenu.kt` and `latin/suggestions/SuggestionStripView.kt`, native libraries, bundled assets, and the one existing test (`StickerSharePolicyTest`).

---

## 0. Executive summary

The feature has two halves with very different trust models:

- **Local & offline (strong):** image generation (stable-diffusion.cpp via JNI), MobileSAM/u2netp segmentation, the picture gallery, the prompt queue, and the NSFW checks all run on-device, in separate processes (`:imagemaker`, `:tools`), with internal-only storage. Every *model* download is HTTPS, pinned to a commit hash, SHA-256 verified, size-checked, and zip-slip safe.
- **Online & opt-in (weakest link):** KLIPY GIF/sticker search is off by default, but its download path follows redirects **without a scheme check** while the manifest allows cleartext globally, has **no size limit**, and the sticker-store catalog/zip downloads have **no checksum or size verification at all** — the one download path in the app that verifies nothing (the voice-map's finding #1 pattern, repeated here).

Ranked gaps / observations:

1. **Sticker-store pack ZIPs are never verified.** `StickerStore.catalog()` parses an unsigned `catalog.json` from the `stickers` branch (`StickerStoreActivity.kt:96-105`) and `install()` streams each zip through `Klipy.download` into `StickerPacks.importZips` (`StickerStoreActivity.kt:161-170`). No SHA-256, no expected-size check, no timeout beyond `Klipy.download`'s. Every model download in the app *does* verify (`ImageGen.kt:152-158`, `Sam.kt:101`, `WritingTools.kt:328-340`).
2. **Redirect targets are not scheme-checked, and cleartext is allowed globally.** `Klipy.download` follows up to 5 redirect hops reading any `Location` value (`Media.kt:80-86`); `AndroidManifest.xml:40` sets `usesCleartextTraffic="true"`. Initial URLs are all HTTPS (`Media.kt:49`, `StickerStoreActivity.kt:94`, `Sam.kt:83`, `ImageGen.kt:34-86`), so a downgrade only happens if a server/redirect does it.
3. **No download has a size limit.** `Klipy.download` reads `readBytes()` to EOF (`Media.kt:73-92`); `Sam.download` and `ImageGen.downloadPart` stream without a max-bytes cap (`Sam.kt:88-112`, `ImageGen.kt:130-160`) — the expected-size check happens *after* the whole file arrives.
4. **`WhatsAppStickerProvider.query()` lacks the `..` guard that `openAssetFile()` has.** `query()` uses `uri.lastPathSegment` directly as a path segment (`WhatsAppStickerProvider.kt:89,96`) while `openAssetFile()` rejects `..` (`WhatsAppStickerProvider.kt:146`). Exposure is limited (exported provider with `readPermission="com.whatsapp.sticker.READ"`, `AndroidManifest.xml:418`), but the asymmetry is real.
5. **WhatsApp chunk reuse is dead code.** The reuse check compares against `PACK_VERSION = "3"` (`WhatsAppStickerProvider.kt:169,193-197`) but staged `meta.json` is written with `"version": "2"` (`WhatsAppStickerProvider.kt:250`) — chunks are re-downloaded every time, never reused.
6. **KLIPY API key is stored in plaintext SharedPreferences** (`Media.kt:26,32`) and the key field writes on every keystroke (`GifSetupActivity.kt:128-134`). Low sensitivity (a public API key), but worth noting.
7. **Resource churn in the sticker maker:** a new ONNX `OrtSession` is created per photo from a fresh 4.5 MB asset read (`StickerMakerActivity.kt:294`); the store's `iconCache` is an unbounded plain `HashMap` mutated from coroutines (`StickerStoreActivity.kt:181-188`).
8. **Camera/permission denial is silently ignored** — no runtime permission is requested (none declared); a denied/failed capture is only surfaced as "No camera app found" on launch failure (`StickerMakerActivity.kt:214-215`), non-OK results are dropped (`StickerMakerActivity.kt:222-230`).
9. **Test coverage is one file, six tests, all on a 15-line pure-logic object.** `StickerSharePolicyTest` is the only test for ~6,446 LOC; no androidTest coverage exists for media/sticker/image.

What is solid: KLIPY is genuinely opt-in and gated twice (`Media.kt:29` default false; `MediaPanel.kt:266-281` offline explainer); only fixed category queries are ever sent to KLIPY (`MediaPanel.kt:52-57`) — typed text never leaves for search (the store's search box filters locally, `StickerStoreActivity.kt` StoreScreen); the only `PendingIntent` in the feature is `FLAG_IMMUTABLE` with an explicit component (`ImageJob.kt:315-316`); the FileProvider surface is six named subdirectories only (`media_paths.xml:5-10`); every file in `media/` carries the GPL-3.0-only SPDX header; shared storage is touched only on explicit "Save" into `Pictures/O-Board` (`ImageMakerActivity.kt:1200-1211`).

---

## 1. File inventory

### 1.1 Files under `app/src/main/java/helium314/keyboard/media/` (LOC measured on this tree)

| File | LOC | Purpose (1 line) |
|---|---|---|
| `ImageMakerActivity.kt` | 1224 | `:imagemaker` "Local Image" screen: prompt UI, model download, generation queue/gallery/export, LLM prompt enhancement. |
| `StickerMakerActivity.kt` | 584 | `:tools` sticker maker: camera/gallery pick, u2netp cutout, MobileSAM tap-to-pick, erase/restore brushes, caption, save to pack. |
| `StickerStoreActivity.kt` | 518 | Compose sticker store: downloads catalog from `stickers` branch, installs packs, Pro billing prompts, WhatsApp export flow. |
| `Media.kt` | 477 | `MediaPrefs` (KLIPY opt-in/key), `Klipy` API client, `MediaSender` (IME→chat handoff), `StickerPacks` (local pack store + zip import), `MediaRecents`. |
| `MediaPanel.kt` | 432 | Gboard-style keyboard overlay with Recent/Stickers/GIFs tabs, KLIPY category chips, local-pack grid. |
| `ImageJob.kt` | 375 | Off-screen generation driver (64 MiB-stack thread), `ImageJobService` foreground service, progress notification + PendingIntent. |
| `JourneyMap.kt` | 354 | Animated "journey" progress view used by the Local Image screen. |
| `QueueSheet.kt` | 286 | "Write N ideas then expand each" flow using WritingTools, feeds `ImageQueue`. |
| `WhatsAppStickerProvider.kt` | 265 | Exported ContentProvider serving WhatsApp-spec sticker packs + `WhatsAppStickerBridge` staging logic. |
| `ImageGen.kt` | 265 | Model catalogue (pinned URLs/SHAs/sizes), download-with-resume + SHA-256, stable-diffusion.cpp JNI bindings, GPU/OpenCL probing. |
| `StickerProBilling.kt` | 217 | Google Play Billing wrapper for the `open_hub_pro` subscription (yearly/monthly) unlocking Pro packs. |
| `MagicViews.kt` | 199 | Animated sparkle/wand views; clock started/stopped on window attach/detach. |
| `ImageThemes.kt` | 192 | dYZ" colour theme definitions (20 themes) and per-screen theme persistence in `image_maker` prefs. |
| `PictureViewer.kt` | 191 | Full-screen zoomable picture dialog with swipe paging and an action bar. |
| `GifSetupActivity.kt` | 171 | Compose setup screen: enable KLIPY, paste API key, manage local packs (photos/zip import, links to maker/store). |
| `Sam.kt` | 114 | MobileSAM ONNX download (SHA-256 verified) + encoder/decoder inference for tap-to-pick. |
| `UiKit.kt` | 106 | Shared View styling helpers (cards, chips, buttons, text) for the sticker maker. |
| `Ideas.kt` | 63 | Random family-friendly picture-idea generator with 200-item recent-history dedupe. |
| `Gallery.kt` | 57 | Internal-only picture gallery with user-selectable retention limit (1–250 or unlimited). |
| `SafePicture.kt` | 48 | On-device NSFW check of finished pictures (AdamCodd vit-base ONNX, threshold 0.4). |
| `ImageShapes.kt` | 48 | Picture aspect-ratio presets persisted in `image_maker` prefs; size rounding to multiples of 64. |
| `ImageQueue.kt` | 45 | Prompt queue persisted in `image_maker` SharedPreferences ("overnight run"). |
| `SafePrompt.kt` | 37 | English-only prompt blocklist (leetspeak-aware) checked before generation and queueing. |
| `StickerSharePolicy.kt` | 15 | Pure logic: which receiver apps get GIF instead of WebP when sharing stickers. |

Total: **24 files, 6,446 LOC.** Every file starts with `// SPDX-License-Identifier: GPL-3.0-only` (verified line 1 of each).

### 1.2 Manifest declarations (media-related)

| Line(s) | Declaration | Note |
|---|---|---|
| `AndroidManifest.xml:39` | `android:largeHeap="true"` | Application-wide; supports image work in-process. |
| `AndroidManifest.xml:40` | `android:usesCleartextTraffic="true"` | Global cleartext allowance — relevant to finding #2. |
| `AndroidManifest.xml:50` | `<uses-native-library libOpenCL.so required="false">` | Adreno OpenCL optional native lib. |
| `AndroidManifest.xml:97-100` | `StickerStoreActivity` | `exported="false"`, platform theme, **main IME process** (no `android:process`). |
| `AndroidManifest.xml:101-107` | `ImageJobService` | `process=":imagemaker"`, `foregroundServiceType="specialUse"` + subtype property, `exported="false"`. |
| `AndroidManifest.xml:109-112` | `GifSetupActivity` | `exported="false"`, **main IME process**. |
| `AndroidManifest.xml:120-130` | `ImageMakerActivity` | `process=":imagemaker"`, taskAffinity `…imagemaker`, `singleTask`, `exported="false"`. |
| `AndroidManifest.xml:162-168` | `StickerMakerActivity` | `process=":tools"`, taskAffinity `…stickermaker`, `excludeFromRecents`, `exported="false"`. |
| `AndroidManifest.xml:288-293` | `ScanTextActivity` | Shares `:tools` with the sticker maker (context only). |
| `AndroidManifest.xml:304-308` | `FileProvider` | authority `${applicationId}.media`, `exported="false"`, `grantUriPermissions="true"`, meta-data `@xml/media_paths`. |
| `AndroidManifest.xml:413-418` | `WhatsAppStickerProvider` | authority `${applicationId}.whatsapp_stickers`, `exported="true"`, `readPermission="com.whatsapp.sticker.READ"`. |
| `AndroidManifest.xml:421-423` | `<queries>` | WhatsApp / WhatsApp Business package visibility (for the export flow). |

Notable **absences**: no `CAMERA` permission, no `READ_MEDIA_IMAGES` — camera goes through `ACTION_IMAGE_CAPTURE` with a FileProvider output URI (`StickerMakerActivity.kt:207-216`) and photos through SAF (`GetMultipleContents`/`OpenDocument`/`ACTION_GET_CONTENT`). Permissions used: `INTERNET` (:17), `POST_NOTIFICATIONS` (:20), `FOREGROUND_SERVICE`/`_SPECIAL_USE` (:12-13).

### 1.3 `app/src/main/res/xml/media_paths.xml` (11 lines)

| Line | Entry | Exposure |
|---|---|---|
| 5 | `<cache-path name="media" path="media/">` | `cacheDir/media` — send/handoff files, export PNGs, camera photo. |
| 6 | `<files-path name="packs" path="sticker-packs/">` | `filesDir/sticker-packs` — local sticker packs. |
| 7 | `<cache-path name="voice" path="voice/">` | Voice feature (out of scope, shares the provider). |
| 8 | `<cache-path name="logs" path="logs/">` | Logs. |
| 9 | `<cache-path name="tts" path="tts/">` | TTS output. |
| 10 | `<external-files-path name="converted" path="Download/Converted/">` | Converter finished files (test 233). |

The provider is `exported="false"` with `grantUriPermissions="true"` — exposure only happens through per-grant flags on intents (read at `Media.kt:261-270`, write for camera at `StickerMakerActivity.kt:211-215`, read for export at `ImageMakerActivity.kt:987-991`).

---

## 2. Entry points, processes, threads, JNI, storage

### 2.1 Entry points into the feature

| Entry point | Cite | Target |
|---|---|---|
| IME toolbar tile "Stickers" | `KeyboardMenu.kt:522` | `MediaPanel.toggle(context, false)` — main IME process. |
| IME toolbar tile "GIFs" | `KeyboardMenu.kt:523` | `MediaPanel.toggle(context, true)`. |
| Suggestion-strip toolbar keys | `SuggestionStripView.kt:469` | `MediaPanel.toggle(context, tag == ToolbarKey.GIF)`. |
| Media panel → store | `MediaPanel.kt:186` | `startActivity(StickerStoreActivity)` (`FLAG_ACTIVITY_NEW_TASK`). |
| Media panel → setup | `MediaPanel.kt:266-281` | `GifSetupActivity` when `!MediaPrefs.gifsReady`. |
| GifSetup → maker / store | `GifSetupActivity.kt:136-160` | `StickerMakerActivity`, `StickerStoreActivity`. |
| ImageMaker → sticker maker | `ImageMakerActivity.kt:1213-1217` | `startActivity(StickerMakerActivity.EXTRA_IMAGE = f.path)` — **absolute file path crosses `:imagemaker` → `:tools`**. |
| Notification tap | `ImageJob.kt:315-316` | `ImageMakerActivity` via immutable PendingIntent. |

### 2.2 Process layout

| Process | Components | Rationale |
|---|---|---|
| Main IME | `MediaPanel`, `Media.kt` objects, `StickerStoreActivity`, `GifSetupActivity`, `StickerProBilling` | Store/setup are lightweight; KLIPY fetches run on `MediaPanel`'s 3-thread pool (`MediaPanel.kt:39`) and `MediaSender`'s 2-thread pool (`Media.kt:101`). |
| `:imagemaker` | `ImageMakerActivity`, `ImageJobService` | Keeps stable-diffusion.cpp + WritingTools LLM out of the IME (standing rule). `ImageJobService` holds a 12-hour partial wake lock (`ImageJob.kt:346-347`). |
| `:tools` | `StickerMakerActivity` (shares with `ScanTextActivity`, `AndroidManifest.xml:293`) | Keeps ONNX/MobileSAM out of the IME. |

Cross-process handoffs are both file-based in shared app dirs: (1) `ImageMakerActivity.send()` renames its temp PNG to `MediaSender.pendingFile` = `cacheDir/media/image_maker_send.png` (`ImageMakerActivity.kt:1192-1197`, `Media.kt:107`) and the IME commits it via `InputConnectionCompat` with a read-grant FileProvider URI (`Media.kt:258-270`), with 10-minute staleness cleanup (`Media.kt:109-118`); (2) the absolute-path `EXTRA_IMAGE` handoff above.

### 2.3 Threads / coroutines

| Thread / mechanism | Cite | Purpose |
|---|---|---|
| `bigThread` — `Thread(null, …, 64 MiB stack)`, `THREAD_PRIORITY_BACKGROUND` | `ImageJob.kt:36-40` | All generation work; also GPU probe (`ImageJob.kt:94`). |
| `Executors.newFixedThreadPool(3)` | `MediaPanel.kt:39` | KLIPY fetches for the panel. |
| `Executors.newFixedThreadPool(2)` | `Media.kt:101` | GIF/pack-sticker downloads for sending. |
| `thread(name = "sticker-maker")` | `StickerMakerActivity.kt:236` | Bitmap load + u2netp cutout. |
| `thread(name = "sticker-sam")` | `StickerMakerActivity.kt:449` | MobileSAM download + embed. |
| `thread(name = "sticker-pick")` | `StickerMakerActivity.kt:479` | SAM mask inference per tap. |
| `thread(name = "image-maker-enhance")` + `runBlocking { WritingTools.withEngine … }` | `ImageMakerActivity.kt:596-635` | LLM prompt enhancement. |
| `thread(name = "image-queue-writer")` + `runBlocking` | `QueueSheet.kt:224` | Batch idea writing. |
| `thread(name = "image-maker-gallery")` | `ImageMakerActivity.kt:936` | Thumbnail decoding. |
| `thread(name = "image-maker-download")` | `ImageMakerActivity.kt:1174` | Model download with progress. |
| Unnamed `thread { ImageGen.close() }` in `onDestroy` | `ImageMakerActivity.kt:1219-1223` | Native free on finish. |
| Compose `Dispatchers.IO` | `StickerStoreActivity.kt:184-192` + StoreScreen | Catalog fetch, icon decode, pack install. |
| `Handler(Looper.getMainLooper())` | `MediaPanel.kt:40`, `ImageJob.kt:43-60` | UI marshalling. |
| `@Synchronized` / `@Volatile` guards | `ImageQueue.kt:20-45`, `ImageJob.kt:15-31`, `ImageGen.kt:92,167,215`, `SafePicture.kt:22`, `WritingTools.kt:316` (`tryLock` busy guard) | State safety. |

### 2.4 Native / JNI

| Native piece | Cite | Notes |
|---|---|---|
| stable-diffusion.cpp engine | `libsdjni.so` / `libsdjni_gpu.so` externs at `ImageGen.kt:250-254,262-264`; loaded in `loadLib()` `ImageGen.kt:170-183` | **arm64-v8a only** in `app/src/main/jniLibs/` (no armeabi-v7a build). |
| Adreno OpenCL | `ImageGen.kt:174` reads `/proc/cpuinfo` for ` i8mm`; `ImageGen.kt:188-196` accepts GPU only if reported GPU string contains "Adreno"; backend string at `ImageGen.kt:198-212` | Kernel cache dir via `GGML_OPENCL_KERNEL_CACHE_DIR` (`ImageGen.kt:167-168`); optional `<uses-native-library>` (`AndroidManifest.xml:50`); crash fallback persisted via `gpu_probing`/`gpu_unusable` (`ImageJob.kt:84-91,93-107`). |
| ONNX Runtime | Prebuilt jar reusing sherpa-onnx JNI (`app/build.gradle.kts:131-133`, `jniLibs/*/libonnxruntime4j_jni.so`) | Sessions: MobileSAM encoder/decoder (`Sam.kt:24-25`), u2netp (`StickerMakerActivity.kt:294` area), NSFW detector (`SafePicture.kt:19-20`). |
| Crash detection | `ImageJob.kt:109-119` | `ApplicationExitInfo` filtered to `:imagemaker`. |

### 2.5 Storage paths

| Path | Contents | Cite |
|---|---|---|
| `filesDir/image_maker/` | GGUF/safetensors/onnx models; `tidy()` deletes unrecognised files | `ImageGen.kt:105,108-115` |
| `filesDir/image_maker_gallery/` | Finished pictures (`%013d.png` + `.txt` words) | `Gallery.kt:23,42-51` |
| `filesDir/sticker-packs/` | Local packs (`safeName()` sanitised, `MAX_SIZE=512`) | `Media.kt:273-280,321` |
| `filesDir/whatsapp_packs/<id>/` | Staged WhatsApp chunks (webp + tray.png + meta.json) | `WhatsAppStickerProvider.kt:60,236-252` |
| `filesDir/sticker_sam/` | MobileSAM ONNX files | `StickerMakerActivity.kt:451`, `Sam.kt:24-25` |
| `cacheDir/media/` | Send handoff, export PNGs, camera photo, made pictures; trimmed to newest 40 | `Media.kt:107,241-244`; `ImageMakerActivity.kt:985,1189`; `StickerMakerActivity.kt:210` |
| Shared storage `Pictures/O-Board` | **Only** on explicit MediaStore "Save" (API ≥ 29 `RELATIVE_PATH`) | `ImageMakerActivity.kt:1200-1211` |
| SharedPreferences | `stickers_gifs` (KLIPY key/opt-in/recents), `image_maker` (queue, themes, shapes, GPU prefs), `sticker_pro_billing`, `sticker_use` | `Media.kt:26,438-476`; `ImageQueue.kt:18`; `ImageJob.kt:84-91`; `ImageThemes.kt:50-51`; `StickerProBilling.kt:32-47`; `Media.kt:280` |

---

## 3. Security & privacy checklist

### 3.1 Downloads & packs (priority 1)

**Sticker store (`stickers` branch):**
- HTTPS: yes — `BASE = "https://raw.githubusercontent.com/jrod-86/open-keyboard/stickers/"` (`StickerStoreActivity.kt:94`); zips/icons resolved under it via `Klipy.download` (`StickerStoreActivity.kt:161-170,187`).
- **SHA-256: none.** `catalog.json` carries no checksums (verified via `git show origin/stickers:catalog.json`) and the app verifies nothing (`StickerStoreActivity.kt:96-105`). Catalog fields `source`/`telegram`/`preview`/`version` are parsed-then-ignored; `extraZipUrls`/`extraWhatsappUrls` are declared in `StorePack` (`StickerStoreActivity.kt:75-92`) but never populated by `catalog()`.
- Size limits: `sizeKb` is display-only; no download cap (`Media.kt:73-92` `readBytes()`).
- Timeouts: inherited from `Klipy.download` — connect 10 s / read 20 s (`Media.kt:77-78`).
- Zip-slip: **mitigated** — `importZips` regenerates entry names as `%03d` and never uses entry names as paths; extension allowlist png/webp/gif/jpg/jpeg; skips `__MACOSX`; cap of 200 entries per pack (`Media.kt:365-402`, cap at `:387`). Pack names sanitised by `safeName()` (`Media.kt:321`).
- Redirect scheme: unchecked (`Media.kt:80-86`, finding #2).

**Image models (`ImageGen.kt`):**
- HTTPS + commit-pinned URLs for all 5 model sets incl. SAFETY (`ImageGen.kt:34-86`).
- SHA-256 verified per part, whole-file, mismatch deletes and throws (`ImageGen.kt:152-158`).
- Exact-size checks (`ImageGen.kt:118`), resume via `Range` with 200/206 handling (`ImageGen.kt:136-138`), timeouts 15 s/30 s (`ImageGen.kt:134`).
- Gap: default redirect following with no scheme check on `Location`; no total-bytes cap (finding #2/#3).

**MobileSAM (`Sam.kt`):**
- HTTPS at fixed commit (`Sam.kt:83`), SHA-256 of the zip verified while streaming, mismatch deletes (`Sam.kt:84,94-101`), exact post-download size re-check (`Sam.kt:106-110`, `downloaded()` at `:86`).
- Zip-slip safe: `File(e.name).name` basename flattening + allowlist of the two expected filenames (`Sam.kt:102-108`, name at `:105`).
- Timeouts 10 s/30 s (`Sam.kt:93`). No size cap (finding #3).

**u2netp:** bundled as APK asset, 4,574,861 bytes (`app/src/main/assets/u2netp.onnx`) — no download, no checksum needed; contrast with MobileSAM.

**WhatsApp staging (`WhatsAppStickerBridge`):** downloads `whatsappUrl` + extras via `Klipy.download` (`WhatsAppStickerProvider.kt:202-213`); zip entries flattened by `substringAfterLast('/')` and written as `File(dir, fname)` (`WhatsAppStickerProvider.kt:242`) — a Windows-style `..\` name would still be basename'd by the substring only if `/` present; low risk given WhatsApp-authored zips, but the `..` check exists only in `openAssetFile` (`:146`), not here. Requires ≥ 3 entries (`:214-215`). Reuse check dead due to version mismatch (`:197` vs `:250`, finding #5).

### 3.2 KLIPY GIF search (priority 2)

- **Opt-in gating: yes, twice.** `gifsEnabled` defaults false (`Media.kt:29`); `gifsReady()` requires enabled + non-empty key (`Media.kt:35`); the panel shows an offline explainer + "Set up" button when not ready (`MediaPanel.kt:266-281`).
- **API key storage:** plaintext in SharedPreferences `stickers_gifs` (`Media.kt:26,32`), written on every keystroke (`GifSetupActivity.kt:128-134`). Not encrypted; key sent as query param to `https://api.klipy.com/api/v1/` (`Media.kt:48-49,56`).
- **HTTPS:** yes (`Media.kt:49`); partner-key link `https://partner.klipy.com/` (`GifSetupActivity.kt:126`).
- **Query privacy:** only 17 fixed category queries are ever sent (`MediaPanel.kt:52-57` — Trending + haha/love/yes/no/thank you/hi/bye/wow/sad/omg/party/dance/hug/facepalm/sorry/good night); the store's search box filters locally and never queries KLIPY; a random UUID `customer_id` is persisted per install (`Media.kt:38-44`) and sent with every request (`Media.kt:56`). Privacy copy matches the code: "the categories you tap are sent to KLIPY with a random ID. Nothing else you type is sent." (`GifSetupActivity.kt:110-116`). Recents stay local (`Media.kt:438-476`, `MediaRecents` MAX=48).
- Gif downloads cached 12 MB `LruCache` keyed by URL (`MediaPanel.kt:41`, `MediaPanel.kt:417-429`).

### 3.3 Process isolation & FileProvider (priority 3)

- Isolation per §2.2; heavy work (diffusion, LLM, ONNX) is out of the IME process, satisfying the standing rule.
- FileProvider (`AndroidManifest.xml:304-308`) is **not exported**; grants are per-intent: read grant on commit (`Media.kt:261-270`), write grant for camera capture (`StickerMakerActivity.kt:211-215`), read grant on export (`ImageMakerActivity.kt:987-991`). Paths limited to the six entries in `media_paths.xml` (§1.3) — no raw `filesDir`/`files` root exposure.
- Exported components: `WhatsAppStickerProvider` (`AndroidManifest.xml:414-418`) is the only exported piece; guarded by `readPermission="com.whatsapp.sticker.READ"` (signature-ish permission owned by WhatsApp). All media Activities/Service are `exported="false"`.
- PendingIntent: the single one is `ImageJob.kt:315-316` — explicit component (`ImageMakerActivity`), `FLAG_IMMUTABLE | FLAG_UPDATE_CURRENT`, `NEW_TASK | SINGLE_TOP`. No mutability or implicit-intent hijack risk.
- Camera-denial handling: no `CAMERA` permission declared, so no runtime prompt; capture failure is only "No camera app found" on `ActivityNotFoundException` (`StickerMakerActivity.kt:214-215`); a non-OK result (user denial, app crash) is silently ignored (`StickerMakerActivity.kt:222-230`) — acceptable UX but silent (finding #8).
- `ImageJobService` wake lock 12 h with `STOP_FOREGROUND_DETACH` (`ImageJob.kt:346-351`); notification gated on `POST_NOTIFICATIONS` at API 33 (`ImageJob.kt:294-302`).

### 3.4 Resource/thread safety, huge files, duplication (priority 4)

- **Per-photo OrtSession:** `assets.open("u2netp.onnx").use { it.readBytes() }` + new session on every cutout (`StickerMakerActivity.kt:294` area) — ~4.5 MB read + session create per photo; the SAM session is at least reused within the Activity (`StickerMakerActivity.kt:445-470`, closed in `onDestroy`).
- **Unbounded `iconCache`:** plain `mutableMapOf<String, Bitmap>()` (`StickerStoreActivity.kt:181`) written from `Dispatchers.IO` icon loads (`StickerStoreActivity.kt:184-192`) — not thread-safe, never evicted, cleared only with the Activity.
- **Huge files:** `readBytes()` on GIF zips/files with no cap (`Media.kt:73-92`); full model parts streamed with resume (`ImageGen.kt:130-160`); 64 MiB generation stack (`ImageJob.kt:36-40`); gallery thumbnails downsampled via `inJustDecodeBounds`+`inSampleSize` (`Gallery.kt:25-36`, `MediaPanel.kt:188-249` ≤128/≤256 px, `StickerMakerActivity.kt:260-283` ≤1600 px); undo history bounded to 12 (`StickerMakerActivity.kt:368`); media cache trimmed to 40 files (`Media.kt:244`).
- **Shared mutable state without synchronisation:** `MediaPanel` showing/generation/lastQuery/packSource are plain vars (`MediaPanel.kt:47-51`) — single-threaded UI access in practice; `ImageGen.generate()` is `synchronized` (`ImageGen.kt:215`).
- **Duplicated code:** `dp()` helper reimplemented 4× (`ImageMakerActivity.kt:491`, `QueueSheet.kt:44`, `UiKit.kt:70`, plus sticker-maker equivalent near `StickerMakerActivity.kt:195`); prompt-cleanup duplicated as `cleanEnhanced` (`ImageMakerActivity.kt:636`) vs `cleanUp` (`QueueSheet.kt:278`); `enhanceFor` is properly shared (`ImageMakerActivity.kt:117`, used by `QueueSheet.kt:860`); ImageDecoder sampling boilerplate repeated 3× in `MediaPanel.kt:188-249`; FileProvider/Toast/MediaStore boilerplate repeated in `ImageMakerActivity.kt` (`:987`, `:1189`, `:1200-1211`).

### 3.5 Licence headers, model licences, tests (priority 5)

- **Source headers:** all 24 files + `media_paths.xml:2` carry `SPDX-License-Identifier: GPL-3.0-only` (verified line 1/2 of each) — compliant with the strict GPL rule.
- **Model/engine licences (documented in code):** stable-diffusion.cpp MIT (`ImageGen.kt:14-19`); SDXS-512 OpenRAIL++-M; Z-Image Turbo Apache-2.0 + Qwen3-4B-Instruct (`ImageGen.kt:44-56`); FLUX.2-klein 4B **Apache-2.0** (`ImageGen.kt:60-72`); DreamShaper 8 LCM CreativeML OpenRAIL-M (`ImageGen.kt:74-79`); SDXL-Lightning OpenRAIL++-M (`ImageGen.kt:82-86`); NSFW detector AdamCodd Apache-2.0 (`SafePicture.kt:11-16`); MobileSAM + Meta decoder Apache-2.0 (`Sam.kt:18-21`); u2netp Apache-2.0 (`StickerMakerActivity.kt:53-58`); store packs CC0 (`origin/stickers:catalog.json` `"license": "CC0"`). Each model's `about` string is shown to the user before download (`ImageMakerActivity.kt:1157-1168`).
- **Doc cross-check:** `docs/master-index/02-code-map.md:69` (stable-diffusion.cpp MIT), `:72` (u2netp/MobileSAM Apache-2.0), `:77` (packs CC0) are consistent; `:70` bundles five models under "OpenRAIL++ / Apache-2.0 / MIT" which matches the per-model licences above, though it is coarser than `ImageGen.kt`'s per-model statements. No correction needed; `ImageGen.kt` is the more precise source.
- **Billing dependency:** `com.android.billingclient:billing-ktx:7.1.1` (`app/build.gradle.kts:165`) — Google Play services dependency, appropriate for the store; subscription `open_hub_pro` with cached unlock flag in `sticker_pro_billing` prefs (`StickerProBilling.kt:32-47`, `isUnlockedCached` trusts the flag without re-verifying with Play until a query completes — offline-trust note).

### 3.6 Test coverage vs gaps

**Existing:** `app/src/test/java/helium314/keyboard/media/StickerSharePolicyTest.kt` — 6 unit tests, all on `StickerSharePolicy.prefersGif` (`StickerSharePolicy.kt:14-15`): Telegram-WebP-but-wants-GIF, unchanged GIF receivers, WhatsApp/Signal/Phone keep WebP, GIF-only receivers, unsupported receivers, exact package matching. This is the **only** test in `media/`; there are **no** androidTest/instrumentation tests for media/sticker/image.

**Untested (highest-value gaps first):**
1. `Klipy.download` redirect/timeout/error handling (`Media.kt:73-92`) — pure-Java mockable; the redirect loop has no test.
2. `StickerPacks.importZips` zip handling — 200-entry cap, extension allowlist, `__MACOSX` skip, animated-WebP detection (`Media.kt:365-420`, `VP8X` check at `:405-420` area).
3. `Sam.downloaded`/`ImageGen.downloaded` exact-size logic (`Sam.kt:86`, `ImageGen.kt:118`).
4. `SafePrompt.check` — leetspeak swaps and the single-letter squash regex (`SafePrompt.kt:20-36`); pure logic, trivially testable, currently English-only with no localisation (documented limitation, not a bug).
5. `WhatsAppStickerBridge` chunking/`MAX_PER_PACK` logic (`WhatsAppStickerProvider.kt:180,222-244`) — would have caught the version-mismatch dead reuse (finding #5).
6. `MediaPrefs.gifsReady()` gating (`Media.kt:29-35`).
7. `ImageShapes.size()` rounding/coercion (`ImageShapes.kt:40-45`).

---

## 4. Recommendations (not applied — audit only)

1. Add SHA-256 + expected-size verification for store pack zips (catalog already has `size`; add a `sha` field) — mirrors `ImageGen.kt:152-158`.
2. Scheme-check redirect targets in `Klipy.download` (`Media.kt:80-86`) and consider tightening `usesCleartextTraffic` (`AndroidManifest.xml:40`) or a per-domain network config.
3. Apply the `..` guard from `openAssetFile` (`WhatsAppStickerProvider.kt:146`) to `query()` (`:89,96`).
4. Fix the `PACK_VERSION`/meta `"version"` mismatch (`WhatsAppStickerProvider.kt:197` vs `:250`) so staged chunks are reused.
5. Add a byte cap to `Klipy.download` (GIF/zips) and to model streams.
6. Reuse one u2netp `OrtSession` across photos (`StickerMakerActivity.kt:294`) and bound/synchronise `iconCache` (`StickerStoreActivity.kt:181`).
7. Add unit tests for items 1-4 of §3.6; the version-mismatch and zip-handling bugs show these are the areas where tests pay off.

---

*Audit by goose (AAIF), read-only. Base `52e9275` on `chore/audit-stickers-image`. No source, test, or Gradle files were modified; no build was run.*