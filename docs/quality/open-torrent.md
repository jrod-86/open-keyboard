# Quality Report — App 10: Open Torrent (BitTorrent Search & Downloader)

- **Status:** Hardened (R12-3 fixes applied on branch `fix/r12-3-open-torrent-hardening`; see "R12-3 Fix Status" below)
- **Audit job:** R12-1, read-only on branch `chore/r12-1-open-torrent-audit` (worktree `O-Board-r12-1-open-torrent-audit`). No `.kt`/`.java`/`.xml`/`.gradle` edits, no Gradle runs, no commits of code on this branch.
- **Companion map:** `docs/quality/open-torrent-map.md` (full file inventory, manifest table, process/thread model, data-flow, and the 12 findings with quoted proof).
- **Unit tests added:** none (read-only audit). Gap: zero tests exist under `app/src/test/java/helium314/keyboard/torrent/` — R12-3 should create the first test package.

## What Was Weak

1. **Guard enforcement gap (HIGH):** `vpnOnly` / `wifiOnly` pause ONLY the libtorrent session (`TorrentEngine.kt:425-464`). Direct downloads started via `addLink` (237-290) and `downloadDirectFile` (805-901) never consult guard state, so they keep flowing over VPN/Wi-Fi (or metered mobile) while the session is paused.
2. **`sha1FromHex` has no validation (MEDIUM):** `TorrentEngine.kt:109-116` does `clean.substring(i*2, i*2+2).toInt(16)` with no length/charset check — short input throws `StringIndexOutOfBoundsException`, non-hex throws `NumberFormatException`.
3. **Non-atomic JSON persistence (MEDIUM):** all five write sites use `file.writeText(json)` (`TorrentEngine.kt:570, 581, 599, 696, 713`); a kill mid-write truncates the file and every loader's `runCatching` silently drops the whole queue/history.
4. **Unbounded reads (MEDIUM):** no size caps on `downloadBytes` `it.readBytes()` (`TorrentEngine.kt:915`), IA metadata `readText()` (776), the direct-download stream loop (860-885), `httpGet` `it.readText()` (`TorrentSearchEngine.kt:901`), and activity content/file intent reads (`OpenTorrentActivity.kt:156, 247`). Timeouts and status checks are present everywhere (PASS).
5. **Sensitive data in logs (MEDIUM):** full URLs including `apikey` logged at `TorrentEngine.kt:241, 286` and `TorrentSearchEngine.kt:903`; torrent names at `TorrentEngine.kt:152`.
6. **Widget receiver runs in the main process (LOW):** `OpenTorrentIconWidget` has no `android:process` (`AndroidManifest.xml:511-513`) while Activity/Service/BootReceiver are correctly in `:torrent`.
7. **`shutdown()` leaves stale state (LOW):** `TorrentEngine.kt:402-409` does not clear `directItems`, `errorsByHash`, `titleHints`, `pendingSequential`.
8. **Direct-item key collisions (LOW):** `hash = "direct_${urlStr.hashCode().toUInt().toString(16)}"` (`TorrentEngine.kt:807`) — 32-bit `String.hashCode` can collide, silently merging two distinct downloads.
9. **Custom source not validated (LOW):** free-form `url` with no scheme check (`TorrentPrefs.kt:15-21, 153-185`); API key stored plaintext (160, 180).
10. **`downloadDir()` mkdirs unchecked (LOW):** `TorrentPrefs.kt:150` ignores the boolean.
11. **Unsynchronized cache refresh (LOW):** `openStaxCache`/`fossCache` are `@Volatile` without a lock (`TorrentSearchEngine.kt:665, 765`) — benign double-fetch race.
12. **Hygiene nits (LOW/Info):** dead `val url` (`TorrentSearchEngine.kt:781`); DOAB `http` links accepted from API (`TorrentSearchEngine.kt:629`, blocked by NSC downstream); plain non-`@Volatile` `started`/`sessionPausedByGuard` (`TorrentEngine.kt:99-100`); unused `WAKE_LOCK` permission (`AndroidManifest.xml:11`).

## Security & Reliability Findings (prioritized)

| # | Finding | Severity | Fix (for R12-3) | File:Line |
|---|---|---|---|---|
| 1 | Guards pause only the libtorrent session; direct downloads bypass them | **HIGH** | Extract a `guardAllowsNow(ctx): Boolean` from `evaluateGuards` and enforce it in `addLink` and `downloadDirectFile` (queue/park direct transfers while the guard is engaged, matching session behaviour) | `TorrentEngine.kt:425-464` vs `:237-290, :805-901` |
| 2 | `sha1FromHex` no length/charset validation | **MEDIUM** | Require `clean.length == 40 && Regex("[0-9a-fA-F]{40}")`, fall back to a zero hash or skip with a user-visible error | `TorrentEngine.kt:109-116` |
| 3 | Non-atomic JSON writes can truncate queue/history/dismissed stores | **MEDIUM** | Write-then-rename: write to `file.tmp`, flush, `renameTo` (rename-over is atomic on Android), on each of the 5 sites | `TorrentEngine.kt:570, 581, 599, 696, 713` |
| 4 | Unbounded network/IPC reads (memory risk, not correctness) | **MEDIUM** | Add explicit caps (e.g. 64 MiB metadata/download, 10 MiB RSS/Torznab, 4 MiB `.torrent` bytes) via a shared bounded-copy helper | `TorrentEngine.kt:776, 860-885, 915`; `TorrentSearchEngine.kt:901`; `OpenTorrentActivity.kt:156, 247` |
| 5 | API key and full URLs in logs | **MEDIUM** | Strip query strings before logging (`url.substringBefore('?')`) and truncate long names | `TorrentEngine.kt:241, 286, 152`; `TorrentSearchEngine.kt:903` |
| 6 | Widget receiver in main process | LOW | Add `android:process=":torrent"` to the widget receiver (keeps the `:torrent` footprint isolated) | `AndroidManifest.xml:511-513` |
| 7 | `shutdown()` incomplete state reset | LOW | Clear `directItems`, `errorsByHash`, `titleHints`, `pendingSequential` in `shutdown()` | `TorrentEngine.kt:402-409` |
| 8 | `String.hashCode` direct-item key can collide | LOW | Use SHA-256 of the URL (first 16 hex chars) for the `direct_` key | `TorrentEngine.kt:807` |
| 9 | Custom source URL scheme unvalidated; plaintext apiKey | LOW | Validate `https://` (or `http://` + NSC note) on save; document plaintext-apiKey decision | `TorrentPrefs.kt:15-21, 153-185, 160, 180` |
| 10 | `downloadDir()` mkdirs result ignored | LOW | Check `mkdirs() || dir.exists()` and surface failure | `TorrentPrefs.kt:150` |
| 11 | Unsynchronized `@Volatile` caches | LOW | Guard refreshes with a mutex or accept documented benign race | `TorrentSearchEngine.kt:665, 765` |
| 12 | Hygiene nits | LOW/Info | Remove dead var; note DOAB http links; make `started` flags `@Volatile`; drop unused `WAKE_LOCK` | `TorrentSearchEngine.kt:781, 629`; `TorrentEngine.kt:99-100`; `AndroidManifest.xml:11` |

## R12-3 Fix Status (applied on `fix/r12-3-open-torrent-hardening`)

| # | Finding | Status | Fix applied |
|---|---|---|---|
| 1 | Guard gap on direct downloads | FIXED | `computeGuardBlockReason` / `currentGuardBlockReason` factored out of `evaluateGuards`; enforced in `addLink`, `downloadBytes`, `resolveInternetArchiveBestFile`, `downloadDirectFile` and every outbound fetch — fails cleanly with the paused reason |
| 2 | `sha1FromHex` validation | FIXED | `parseValidSha1Hex` (trim, length 40, hex charset) returns null instead of throwing; `sha1FromHex` returns nullable; all 4 callers use `?.let` |
| 3 | Atomic persistence | FIXED | `atomicWriteText` (sibling `.tmp` + flush + `fd.sync()` + rename with delete-rename fallback) replaces all 5 `writeText` sites |
| 4 | Unbounded reads | FIXED | `readBoundedBytes` (8 KiB chunks) caps: `.torrent` 8 MiB, IA metadata 16 MiB, direct download 4 GiB (partial file deleted on overflow), RSS/Torznab feeds 10 MiB, both activity intent reads 8 MiB |
| 5 | Log hygiene | FIXED | `sanitizeUrlForLog` strips `?query` and `#fragment` before logging URLs in engine and search |
| 6 | Widget process | FIXED | `android:process=":torrent"` added to the `OpenTorrentIconWidget` receiver |
| 7 | `shutdown()` state reset | FIXED | Clears `directItems`, `errorsByHash`, `titleHints`, `pendingSequential`; resets `started`/`sessionPausedByGuard`; nulls the session |
| 8 | Direct-item key collision | FIXED | `directItemHash` uses SHA-256 (first 16 hex chars) instead of 32-bit `String.hashCode` |
| 9 | Custom source URL validation | FIXED | `TorrentPrefs.isAllowedCustomSourceUrl` allow-lists `https://`, `http://127.0.0.1`, `http://localhost`; enforced in `decodeSources` and `searchCustomTorznabOrRss` |
| 10 | `downloadDir()` mkdirs unchecked | DEFERRED | Out of scope for this round (LOW) |
| 11 | Unsynchronized caches | DEFERRED | Benign double-fetch race accepted (LOW) |
| 12 | Hygiene nits | PARTIAL | `started`/`sessionPausedByGuard` now `@Volatile`; dead `val url`, WAKE_LOCK permission and gradle licence comment left as-is |

- **Tests added:** `OpenTorrentHardeningTest.kt` — 10 Robolectric regression tests pinning findings 1-9 plus the widget process attribute; XXE safety pinned through `TorrentSearchEngine.parseRssOrTorznab` (already `internal`). Torrent test suites now total 37 (27 in `OpenTorrentUnitTest` + 10 new).

## What Passed (no action needed)

- **Cleartext policy:** app-wide OFF (`usesCleartextTraffic="false"` manifest:41 + NSC base-config); all 10 built-in catalogs HTTPS; `https -> http` redirect downgrades are blocked by the platform (NSC), so no code-level fix needed (unlike Open Read's pre-hardening `importUrl`).
- **Path traversal:** filename sanitization `replace(Regex("[^A-Za-z0-9 ._-]"), "")` strips `/` and `..` (`TorrentEngine.kt:818-823`).
- **PendingIntent flags:** `FLAG_IMMUTABLE` on every PendingIntent (`TorrentService.kt:141, 146, 151, 156`; `OpenTorrentIconWidget.kt:66-73`).
- **Exported flags:** Service `exported=false` (manifest:256), BootReceiver `exported=false` (manifest:259); Activity/alias exported intentionally with VIEW/magnet intent filters.
- **XXE:** `Jsoup.parse(xml, "", Parser.xmlParser())` (`TorrentSearchEngine.kt:837`) does not expand external entities by default — same defence Open Read pinned with tests; pin it here too.
- **Foreground service:** `dataSync` type, `START_NOT_STICKY`, idle auto-stop after ~30 s idle ticks (`TorrentService.kt:92-98`).
- **Licences:** all 6 Kotlin files carry `// SPDX-License-Identifier: GPL-3.0-only`; libtorrent4j (BSD-3-Clause core + MIT bindings) and jsoup (MIT) are GPL-3.0 compatible. Correct the `build.gradle.kts:157` comment wording ("MIT/BSD") for the licence ledger.

## R12-3 Hardening Plan (priority order)

1. **HIGH — guard enforcement on direct downloads:** factor `guardAllowsNow()` out of `evaluateGuards`; enforce in `addLink` and `downloadDirectFile` (park direct transfers while VPN/Wi-Fi guard is engaged). Add a unit test for guard state on the direct path.
2. **MEDIUM — `sha1FromHex` validation:** length-40 + hex regex check with a safe fallback; unit-test short/odd-length/non-hex inputs.
3. **MEDIUM — atomic persistence:** write-then-rename for `open_torrent_queue.json`, `open_torrent_direct_history.json`, `open_torrent_dismissed.json` (5 sites); add a corruption-recovery test (truncated JSON must not drop the store).
4. **MEDIUM — bounded reads:** shared capped-copy helper applied to all six unbounded sites (64 MiB downloads/metadata, 10 MiB feeds, 4 MiB `.torrent`).
5. **MEDIUM — log hygiene:** strip `?...` query strings before logging URLs; truncate torrent names.
6. **LOW batch:** widget `android:process=":torrent"`, `shutdown()` full state reset, SHA-256 direct key, custom-source scheme validation, mkdirs check, cache locking, hygiene nits (dead var, non-volatile flags, unused WAKE_LOCK, gradle licence comment wording).
7. **Tests:** create `app/src/test/java/helium314/keyboard/torrent/` (first test package for this app) pinning findings 1-5, mirroring Open Read's `BookReaderStoreHardeningTest` approach (Robolectric `@Config(sdk = [34])` where needed).

## Lessons for Jarrod

1. **Open Torrent's foundation is solid:** dedicated `:torrent` process, `FLAG_IMMUTABLE` everywhere, `exported=false` on service/boot receiver, app-wide cleartext OFF, path-traversal-safe filenames, timeouts + status checks on every HTTP call, and START_NOT_STICKY with idle auto-stop. The audit found one HIGH gap and four MEDIUM gaps — all fixable without UI churn.
2. **Guards must cover every transfer path:** pausing the libtorrent session is not enough while direct downloads run on plain `HttpURLConnection` — any user-visible "VPN-only/Wi-Fi-only" promise needs to be enforced at every egress path, not just the engine.
3. **Persist atomically from day one:** five direct `writeText` calls mean one unlucky process kill can silently lose the whole queue/history; write-then-rename is a ~10-line fix per site.
4. **Pin library invariants like Open Read did:** Jsoup's XML parser is XXE-safe by default today; a regression test keeps it that way across dependency upgrades.