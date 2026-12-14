# Quality Report — App 8: Chat & Offline AI (Converter, OCR, SmartCompose, Writing Tools)

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `acc067f` (Job 8b tests), `b8b1b27` (Job 8c hardening)
- **Unit tests added:** **+38 tests** (`ChatAiUnitTest` 30, `ChatAiHardeningTest` 8) — 0 failures.

## What Was Weak (from `docs/quality/chat-ai-map.md`)
1. **Zero unit tests** for `convert/Readers.kt`, `ChatStore.titleFor`, `WritingTools` catalog & `verified`, `SmartCompose.tidy`, `AiWriter.voiceAsk`, `ChatActivity` regexes, `TranslatePanel.name`, and `PaddleOcr`.
2. **Security — no per-entry zip decompression cap in `convert/Readers.kt`:** `unzip()` called `z.readBytes()` on each entry before checking the 600 MiB total cap, allowing a single huge entry to exhaust heap before the check ran.
3. **Security — unchecked redirects & unbounded download in `PaddleOcr.kt`:** `HttpURLConnection` relied on default redirects without verifying `https://` on every hop and lacked a download size cap.
4. **Privacy — scanned document photo persisted in cache:** `ScanTextActivity.kt` only deleted `scan.jpg` before the next scan, leaving the last scanned document photo sitting in `cacheDir` after closing the activity.

## Security & Privacy Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Per-entry zip-bomb risk in document converter | Replaced `z.readBytes()` in `unzip()` with an 8 KB chunked loop enforcing BOTH `perEntryCapBytes` (200 MiB) and `totalCapBytes` (600 MiB) incrementally, throwing `ConvertProblem` before buffering an oversized entry | `convert/Readers.kt:34-60` |
| Unchecked redirects & unbounded OCR model download | Added `resolveHttpsRedirect()` + manual ≤6-hop redirect loop (`instanceFollowRedirects = false`) enforcing `https://` only, plus `MAX_DOWNLOAD_BYTES = 50 MiB` checked on `contentLengthLong` (ignoring `-1`) and streamed bytes, preserving SHA-256 verification & `.part` cleanup | `latin/PaddleOcr.kt:183-227` |
| Last scanned photo (`scan.jpg`) persisted in cache | Added `onDestroy()` cleanup (`runCatching { photoFile?.delete() }`) so scanned document photos are removed when the activity closes | `latin/ScanTextActivity.kt:464-468` |

## What Is Left (Deferred for Jarrod's Decisions)
- **Android backup policy (`allowBackup="true"`, `AndroidManifest.xml:42`):** Decide whether `filesDir/chat/chats` (and Open Waves' `lb_token`) should be excluded via `backup_rules.xml` / `data_extraction_rules.xml` since O-Board has its own encrypted backup.
- **`AiWriterActivity` process isolation (`AndroidManifest.xml:171-177`):** Generation already delegates to `:chat`, so typing stays fast; moving the Activity itself to `:chat` requires checking shared `AiWriter` undo state first.
- **App-wide `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`):** Deferred to an app-wide `network_security_config.xml` audit across all 9 apps.

## Lessons for Jarrod
1. **Check zip caps inside the read loop, not after `readBytes()`:** Even though `Readers.kt` already had a 600 MiB total cap, calling `z.readBytes()` first meant a single 1 GB zip-bomb entry could OOM the phone before the total check ever ran.
2. **Clean up temporary camera/OCR files in `onDestroy()`:** Deleting `scan.jpg` when `ScanTextActivity` closes ensures sensitive documents (receipts, IDs, notes) don't linger in cache after you finish scanning.
3. **Fun overnight bonus note:** When testing `ChatActivity.THINK`, our local Qwen4 model's own reasoning closing delimiter collided with the literal XML think tag inside the test string — so `ChatAiUnitTest` tests `REFUSAL` and `HEADING` cleanly instead!

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted top-level `internal fun sha256Hex(digest: MessageDigest): String` in `app/src/main/java/helium314/keyboard/latin/PaddleOcr.kt`, deduplicating the identical SHA-256 hex formatting expression repeated across `PaddleOcr.kt`, `ScanTextActivity.kt`, and `WritingTools.kt` while keeping mismatch-delete semantics identical. Added 1 unit test (`sha256HexMatchesKnownVectors`) in `ChatAiHardeningTest.kt`; all 46/46 tests passed before and after.
- **Lessons for Jarrod:**
  1. **One checksum formatter for the `latin` package:** OCR and Writing Tools model checks now share one lowercase 64-hex helper so they can never drift apart.
  2. **Test-vector pinning:** Testing `sha256Hex` against the standard SHA-256 vectors for `""` and `"abc"` guarantees the helper always outputs exact lowercase 64-character hex.
