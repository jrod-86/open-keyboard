# Prep — App 6 (Stickers, GIFs & Image Maker): Test Plan & Hardening Drafts

Light, read-only prep for Job 6b (unit tests) and Job 6c (hardening). Branch `jrod-86/O-Board`.
All `file:line` cites verified against this tree. Test classpath already has JUnit 4.13.2,
Mockito 5.23.0, Robolectric 4.16.1 (`app/build.gradle.kts:179-185`); **no MockWebServer** —
prefer extracting pure helpers over adding a dependency. Existing test: `StickerSharePolicyTest`
(6 tests, pure logic). New tests go in a new `app/src/test/java/helium314/keyboard/media/MediaUnitTest.kt`
(plus `MediaPrefsTest`-style Robolectric cases in the same file or a sibling).

## Job 6b — Safety-net unit tests (`MediaUnitTest.kt`)

### Testable surfaces

| Surface | Cite | How to test |
|---|---|---|
| `SafePrompt.check` | `SafePrompt.kt:30-36` | Pure function; no changes needed. |
| `ImageShapes.size(wr, hr)` | `ImageShapes.kt:40-45` | Pure function; already public. |
| `StickerPacks.importZips` | `Media.kt:365-406` | Robolectric (`ApplicationProvider.getApplicationContext`), build zips in-memory with `ZipOutputStream`. GIF/WebP entries bypass `BitmapFactory` (`Media.kt:410-413`) — prefer them; PNG decode works under Robolectric 4.16 native graphics but GIF/WebP is safer. |
| `WhatsAppStickerProvider` path guards | `WhatsAppStickerProvider.kt:89,96,146` | Extract the `..` check into an `internal fun safePathSegment(seg: String?): Boolean` (companion) used by `query()` + `openAssetFile()`; test the helper directly, no Robolectric/Uri needed. |
| `WhatsAppStickerBridge.chunkCount` | `WhatsAppStickerProvider.kt:181-182` | Pure function, already public. |
| `Klipy.download` redirect/size logic | `Media.kt:73-91` | Extract `internal fun resolveRedirect(current: String, location: String): String` (= `URL(URL(current), location).toString()`) and `internal fun readBounded(input: InputStream, maxBytes: Int): ByteArray`; test both directly. Full `download()` stays untested (no MockWebServer; not worth the dep). |
| `MediaPrefs.gifsReady` | `Media.kt:35` | Robolectric SharedPreferences (optional bonus). |

### Minimal visibility changes (only if needed)
- `StickerPacks.safeName` `Media.kt:321` `private` → `internal` (test sanitisation directly).
- `WhatsAppStickerProvider` companion: add `internal fun safePathSegment(...)`; `PACK_VERSION`
  `WhatsAppStickerProvider.kt:169` `private` → `internal` (for the version-round-trip test below).
- `Klipy`: new `internal` helpers as above (additive, no signature changes).
- Nothing else: `SafePrompt.check`, `ImageShapes.size`, `chunkCount`, `importZips` are already public.

### Concrete test cases (17)

SafePrompt (5):
1. `check("a cozy cottage in the woods")` → null (clean prompt passes).
2. `check("NUDE")` and `check("Topless beach")` → non-null reason (case-insensitive, whole word).
3. `check("an Essex landscape")` and `check("a sexton sweeping")` → null (substring ≠ word: "sex" inside "sexton" must not block).
4. `check("nud3")` and `check("s3x party")` → non-null (leetspeak swaps `3→e`, `3→e`,`5→s`; `Media.kt` swaps map is `SafePrompt.kt:20`).
5. `check("n u d e")`, `check("n.u.d.e")` → non-null (single-letter squash regex, `SafePrompt.kt:32-33`); `check("self harm")` → non-null (multi-word blocklist entry).

ImageShapes (4):
6. `size(1, 1)` → `512 to 512` (exact 512² area preservation).
7. `size(9, 16)` → tall: w=384, h=704; `size(16, 9)` → `704 to 384` (verify arithmetic at impl time; both sides multiples of 64).
8. For every `PRESETS` entry: both sides `% 64 == 0` and within `256..1024`.
9. Extreme ratios clamp: `size(1, 100)` → `256 to 1024`; `size(100, 1)` → `1024 to 256` (coerceIn at `ImageShapes.kt:43`).

StickerPacks / importZips — Robolectric (5):
10. Zip with 3 GIF entries → returns 3; files `000.gif`..`002.gif` exist in pack dir; `.store_id` written when `storeId != null` (`Media.kt:367`).
11. Zip-slip/flattening: entries `"../../evil.gif"`, `"a/b/nested.gif"` → all outputs stay inside the pack dir (names regenerated `%03d`, `Media.kt:388-389`); no file escapes.
12. Allowlist + junk: `.bmp`, `.txt`, `__MACOSX/._x.gif` entries → skipped (`Media.kt:379`); return count excludes them.
13. 200-entry cap: zip with 250 GIF entries → returns 200 (`Media.kt:387`).
14. Animated-WebP passthrough: bytes with `"VP8X"` at offset 12 and flag bit `bytes[20] & 0x02` saved verbatim as `.webp` with no bitmap decode (`Media.kt:411`); same-base-name dedupe keeps last entry, one file (`Media.kt:381`).

WhatsApp helpers (3):
15. `safePathSegment`: `".."`, `"../x"`, `"a..b"` → false; `"pack_1"`, `"sticker.webp"` → true (matches `openAssetFile` semantics at `:146`).
16. `chunkCount`: `0→1, 1→1, 25→1, 26→2, 50→2, 51→3` (`coerceAtLeast(1)`).
17. `resolveRedirect`: relative `"img/x.gif"` against `https://a.b/c/d/` → `https://a.b/c/img/x.gif`; absolute URL passed through; `readBounded`: stream over cap throws/limits, under cap returns all bytes.
    (Optional 18th, Robolectric: staged `meta.json` `version` equals `PACK_VERSION` — only after Job 6c item 3.)

## Job 6c — Security & correctness hardening

1. **`Klipy.download` — `Media.kt:73-91`.** (a) HTTPS-only redirect check: after reading `Location`
   (`Media.kt:82-84`), reject targets whose scheme isn't `https` (all initial URLs are already HTTPS:
   `Media.kt:49`, `StickerStoreActivity.kt:94`), or at minimum refuse downgrade below the initial scheme.
   (b) Size cap: replace unbounded `conn.inputStream.use { it.readBytes() }` (`Media.kt:90`) with a
   bounded copy (e.g. 50 MB) + optional `Content-Length` pre-check. Callers affected: `Klipy.gifs`,
   `MediaSender.sendGif`/`sendPackSticker`/`prefetchAlts`, `StickerStore.catalog`/`install`,
   `RemoteIcon`, `WhatsAppStickerBridge.stageChunk` — all small today; 50 MB is safe. Model downloads
   (`ImageGen.kt`, `Sam.kt`) use their own streams, unaffected.
2. **`WhatsAppStickerProvider.query()` path guard — `:89-90` and `:96-97`.** Both use
   `uri.lastPathSegment` directly in `File(packsRoot(ctx), id)` while `openAssetFile()` already rejects
   `..` (`:146`). Add the same guard (shared `safePathSegment` helper). Exposure is limited
   (exported but `readPermission="com.whatsapp.sticker.READ"`, `AndroidManifest.xml:418`) — asymmetry fix.
3. **PACK_VERSION mismatch — `:169` vs `:250`.** Reuse check compares `meta.json "version"` against
   `PACK_VERSION = "3"` (`:196-197`) but staging writes `"version": "2"` (`:250`) → chunks re-download
   every time (dead reuse, audit finding #5). Fix: write `.put("version", PACK_VERSION)` at `:250`.
   Downside check: `version` is also surfaced to WhatsApp as `image_data_version` (`:131`). Existing
   staged packs ("2") re-stage once, then persist as "3" and reuse works. WhatsApp spec treats
   `image_data_version` as an opaque int (official sample uses 1), so "3" should be fine but is
   **untested on a real WhatsApp install — phone-test flag**. Zero-risk alternative: set
   `PACK_VERSION = "2"` instead (keeps `image_data_version` "2", reuses existing staged packs instantly).
4. **`iconCache` — `StickerStoreActivity.kt:181-188`.** Plain `mutableMapOf` read on main thread
   (`:185`) and written from `Dispatchers.IO` (`:188`), unbounded, never evicted. Fix: thread-safe
   bounded cache — `android.util.LruCache<String, Bitmap>(maxBytes)` (already thread-safe; add
   `sizeOf`) or `Collections.synchronizedMap` + small cap (~32-64 URLs; catalog icons are ≤56.dp).
   Only caller is `RemoteIcon` (`:453`).
5. **`StickerPacks.importZips` zip-slip & size cap — `Media.kt:365-406`.** Zip-slip: already safe —
   entry names are never used as paths; outputs are regenerated `%03d` inside the pack dir
   (`Media.kt:388-389`); `__MACOSX` skipped; ext allowlist. **No decompressed-size cap**: each entry is
   `zip.readBytes()` with no limit (`:376,381`) and the 200 cap (`:387`) only bounds count, not bytes —
   a zip-bomb entry could OOM the IME process. Add a per-entry byte cap (e.g. 20 MB) and/or total cap
   during import. Related but out of scope: `WhatsAppStickerBridge.stageChunk` writes zip entry names via
   `substringAfterLast('/')` (`WhatsAppStickerProvider.kt:242` area) — basename flattening, low risk
   (WhatsApp-authored zips), but a `..` there is unchecked; consider the same guard.

### Edge cases / follow-ups
- Robolectric PNG decode caveat: prefer GIF/WebP fixtures; if PNG tests are added, verify under
  Robolectric 4.16 native graphics before relying on them.
- `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`) remains global; the HTTPS-only redirect check
  is the targeted mitigation (audit rec #2).
- Store catalog zips still have no SHA-256/size verification (audit rec #1) — separate follow-up job.
- No Gradle run in this prep; implementer must run
  `.\gradlew.bat :app:testDebugUnitTest --tests "helium314.keyboard.media.MediaUnitTest"` then the gates.