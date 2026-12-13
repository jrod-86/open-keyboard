# Quality Report — App 6: Stickers, GIFs & Image Maker

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `03f4d6c` (Job 6b tests), `dee94d1` (Job 6c hardening)
- **Unit tests added:** **+31 tests** (`MediaUnitTest` 17, `MediaHardeningTest` 13, `StickerPacksHardeningTest` 1; 37/37 media tests total) — 0 failures.

## What Was Weak (from `docs/quality/stickers-image-map.md`)
1. **Shallow unit test coverage** for `SafePrompt`, `ImageShapes`, `StickerPacks.importZips`, `Klipy.download`, and `WhatsAppStickerProvider`.
2. **Security — path traversal gap in `WhatsAppStickerProvider.query()`:** `openAssetFile()` checked `..`, but `query()` passed `uri.lastPathSegment` straight into `File(packsRoot(ctx), id)` without validation.
3. **Security — unbounded downloads & zip unpack in `Media.kt`:** `Klipy.download` did not validate `https://` on initial URL or redirect hops and read full responses with `readBytes()`; `StickerPacks.importZips` had two unbounded `zip.readBytes()` sites (`inlineAlt` and `stickers`).
4. **Memory & dead reuse bugs:** `StickerStoreActivity.iconCache` was an unbounded `mutableMapOf<String, Bitmap>()`; `WhatsAppStickerBridge.PACK_VERSION` was `"3"` while `meta.json` wrote literal `"2"`, making staged-chunk reuse dead code.

## Security & Reliability Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| `Klipy.download` unchecked redirects & unbounded read | Enforced `https://` initial URL + `resolveHttpsRedirect(current, location)` on every hop + `MAX_DOWNLOAD_BYTES = 200 MiB` (`contentLengthLong` pre-check + `readBounded`, covering all 7 large store packs up to 101.9 MB `tuxedo-cat-animated.zip` with 2× headroom) | `Media.kt:48-137` |
| Unbounded `zip.readBytes()` in `StickerPacks.importZips` | Replaced BOTH `readBytes()` sites (`inlineAlt` and `stickers`) with `readBounded(zip, MAX_STICKER_ENTRY_BYTES = 20 MiB)` and added `MAX_STICKER_PACK_BYTES = 250 MiB` total unpack cap | `Media.kt:321-323, :390-420` |
| Missing path-segment guard in `WhatsAppStickerProvider.query()` & dead `PACK_VERSION` | Added `safePathSegment()` (rejects blank, `..`, `/`, `\`) applied to both `query()` sites and both `openAssetFile()` segments; unified `PACK_VERSION = "2"` with `meta.json` so staged chunks reuse cleanly | `WhatsAppStickerProvider.kt:89, :96, :146, :167-173, :254` |
| Unbounded `iconCache` memory growth | Replaced `mutableMapOf<String, Bitmap>()` with thread-safe `android.util.LruCache<String, Bitmap>(64)` | `StickerStoreActivity.kt:181-190` |

## What Is Left (Low-Risk / Follow-Ups)
- **Sticker pack ZIP SHA-256 checksums:** `origin/stickers:catalog.json` does not yet include SHA-256 hashes for packs; once added, `StickerStoreActivity` can verify them before unpacking.

## Lessons for Jarrod
1. **Measure real assets before picking a size cap:** Local Critic's Gate 2 check caught that a 50 MB download cap would have broken 7 of your existing sticker packs (`tuxedo-cat-animated.zip` is 101.9 MB!) — measuring against `origin/stickers` first let us set safe 200 MiB / 250 MiB caps with zero breakage.
2. **Validate path segments in EVERY `ContentProvider` method, not just `openAssetFile`:** Any exported provider (like WhatsApp's sticker provider) can be queried by other apps; sharing one `safePathSegment()` helper across `query()` and `openAssetFile()` closes both doors.
3. **Never use an unbounded `mutableMapOf<String, Bitmap>` for remote thumbnails:** Swapping to `LruCache<String, Bitmap>(64)` is a 3-line change that is both bounded and thread-safe.
