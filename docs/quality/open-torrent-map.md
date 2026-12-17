# Open Torrent — Architecture & Security/Privacy Map

Audit job R12-1 (read-only, no source edits). Branch `chore/r12-1-open-torrent-audit`, base `main`.
Companion doc: `docs/quality/open-torrent.md` carries the prioritized findings table and the R12-3
hardening plan; this map is the full evidence trail behind it.

Open Torrent is the offline-first BitTorrent app: search catalogs (Internet Archive, GitenDEX,
Standard Ebooks, Open Library, DOAB, OpenStax, arXiv, FossTorrents, LinuxTracker, AcademicTorrents
plus user-added Torznab/RSS sources), download `.torrent`/magnet via a native libtorrent4j session,
or stream "direct" files (IA best-file resolution) into `Download/OpenTorrent`. It runs in its own
`:torrent` process with a `dataSync` foreground service.

---

## 1. File inventory

### 1.1 Core Open Torrent files (6, 4,221 LOC total)

| File | LOC | SPDX | Purpose (1 line) |
|---|---|---|---|
| `app/src/main/java/helium314/keyboard/torrent/OpenTorrentActivity.kt` | 1,877 | GPL-3.0-only (line 1) | Entire Compose UI: search/browse tab, downloads tab, add-link dialog, settings sheet, magnet/content intent handling, file open/share chain. |
| `app/src/main/java/helium314/keyboard/torrent/TorrentEngine.kt` | 962 | GPL-3.0-only (line 1) | libtorrent4j session wrapper + direct-download engine: add/remove/pause, VPN/Wi-Fi guards, JSON queue persistence, IA best-file resolution, streaming downloads. |
| `app/src/main/java/helium314/keyboard/torrent/TorrentSearchEngine.kt` | 907 | GPL-3.0-only (line 1) | Catalog search & trending across 10 built-in HTTPS catalogs + custom Torznab/RSS sources; Jsoup XML parsing; shared `httpGet`. |
| `app/src/main/java/helium314/keyboard/torrent/TorrentService.kt` | 198 | GPL-3.0-only (line 1) | Foreground `dataSync` service (notification ticker, idle auto-stop) + `TorrentBootReceiver` for autostart on boot. |
| `app/src/main/java/helium314/keyboard/torrent/TorrentPrefs.kt` | 186 | GPL-3.0-only (line 1) | `SharedPreferences` settings model (`open_torrent_prefs`), custom-source JSON encode/decode, download-dir selection. |
| `app/src/main/java/helium314/keyboard/torrent/OpenTorrentIconWidget.kt` | 91 | GPL-3.0-only (line 1) | 1x1 home-screen widget provider + `OpenTorrentIcon.add` (enables the launcher alias, requests pin). |

### 1.2 Shared dependencies used by Open Torrent

| Dependency | Declared at | Licence | GPL-3.0 compatibility |
|---|---|---|---|
| `org.libtorrent4j:libtorrent4j:2.1.0-39` + `-android-arm64` + `-android-arm` natives | `app/build.gradle.kts:157-160` | libtorrent C++ core: **BSD-3-Clause**; libtorrent4j Java bindings: **MIT** | Compatible (both permissive). The comment at `build.gradle.kts:157` says "MIT/BSD" — accurate in substance; recommend correcting to "BSD-3-Clause (core) + MIT (bindings)" for the licence ledger. |
| `org.jsoup:jsoup:1.21.2` | `app/build.gradle.kts:154` | MIT | Compatible. Used by `TorrentSearchEngine.kt:837` (`Parser.xmlParser()`). |

### 1.3 Entry points & registration (3 main-process files)

| File | Lines | Purpose |
|---|---|---|
| `app/src/main/java/helium314/keyboard/latin/HomeShortcuts.kt` | 33, 45 | Home-screen pin: `"open torrent"` -> `OpenTorrentActivity` + `app_torrent` plugin; special-cased to call `OpenTorrentIcon.add(ctx)` (runs in MAIN process, only touches component-enabled state + widget pin). |
| `app/src/main/java/helium314/keyboard/latin/KeyboardMenu.kt` | 568-571 | Keyboard menu tile "Open Torrent": `startActivity(OpenTorrentActivity)` — crosses into `:torrent` process, no heavy work in IME. |
| `app/src/main/java/helium314/keyboard/latin/Plugins.kt` | 52 | Plugin registry entry `Plugin("app_torrent", "… Open Torrent", …)`. |

### 1.4 Manifest declarations

`app/src/main/AndroidManifest.xml`:
- Permissions used by the feature: `WAKE_LOCK` (11 — declared but **not used** by TorrentService; dead permission), `FOREGROUND_SERVICE` (12), `FOREGROUND_SERVICE_SPECIAL_USE` (13), `INTERNET` (17), `ACCESS_NETWORK_STATE` (18), `RECEIVE_BOOT_COMPLETED` (19), `POST_NOTIFICATIONS` (21).
- Application-wide attributes affecting Open Torrent: `largeHeap="true"` (40), **`usesCleartextTraffic="false"` (41)**, `networkSecurityConfig="@xml/network_security_config"` (42), `allowBackup="false"` (44), `fullBackupContent` (45), `dataExtractionRules` (46), `defaultToDeviceProtectedStorage="true"` (47), `directBootAware="true"` (48).
- `OpenTorrentActivity` (197-214): label "Open Torrent", `taskAffinity io.github.jrod86.openkeyboard.torrent`, **`process=":torrent"` (204)**, `launchMode singleTask` (205), **`exported="true"` (207)** with `ACTION_VIEW` + `DEFAULT`/`BROWSABLE` + `data scheme="magnet"` (208-213).
- `OpenTorrentLauncher` activity-alias (216-227): `exported="true"` (222), `MAIN`/`LAUNCHER` (223-226), `enabled="true"` (221) — toggled by `OpenTorrentIcon.add`.
- `TorrentService` (253-256): **`process=":torrent"` (254)**, `foregroundServiceType="dataSync"` (255), **`exported="false"` (256)**.
- `TorrentBootReceiver` (257-263): **`process=":torrent"` (258)**, **`exported="false"` (259)**, `BOOT_COMPLETED` (261).
- `OpenTorrentIconWidget` receiver (511-520): **`exported="true"` (513)**, filters `APPWIDGET_UPDATE`/`MY_PACKAGE_REPLACED`/`BOOT_COMPLETED` (514-518), meta-data `@xml/open_torrent_icon_widget` (519). **No `android:process`** -> runs in the MAIN process (see finding #6).
- FileProvider `androidx.core.content.FileProvider`, authority `${applicationId}.media` (422-427): `exported="false"` (424), `grantUriPermissions="true"` (425), paths `@xml/media_paths`.

### 1.5 Resources

- `app/src/main/res/xml/network_security_config.xml` — base-config `cleartextTrafficPermitted="false"`; cleartext allowed **only** for `localhost` and `127.0.0.1` (Decision 1 exceptions for KeyboardMcpServer/ZonosTts). SPDX GPL-3.0-only.
- `app/src/main/res/xml/media_paths.xml` — `open_torrent_ext` (`external-files-path Download/OpenTorrent/`) and `open_torrent_pub` (`external-path Download/OpenTorrent/`) entries shared by all apps.
- `app/src/main/res/xml/open_torrent_icon_widget.xml` — widget appwidget-provider metadata.
- `app/src/main/res/mipmap-*/ic_open_torrent*` — launcher icons.

### 1.6 Adjacent but NOT Open Torrent (kept separate to avoid false positives)

- `helium314/keyboard/music/`, `search/`, `tts/` — sibling isolated-process apps (`:music`, `:search`, `:tts`); Open Torrent shares only the process-isolation pattern, no code.
- `media_paths.xml` entries for stickers/voice/tts/converter — other apps' FileProvider paths in the same provider.
- `KeyboardMcpServer` / Zonos localhost servers — the only reason the NSC keeps the localhost cleartext exceptions; unrelated to torrent traffic.

---

## 2. Entry points, process model & threads

### 2.1 Entry points
1. **Magnet VIEW intent** (manifest:207-213, exported): external apps hand `magnet:?xt=urn:btih:...` to `OpenTorrentActivity.handleIncomingIntent` (`OpenTorrentActivity.kt:137-152`), which switches to the downloads tab and calls `TorrentEngine.addLink` (143).
2. **Launcher alias** `OpenTorrentLauncher` (manifest:216-227) and home-widget `OpenTorrentIconWidget` (511-520).
3. **Keyboard menu / home shortcut** (main process) -> `startActivity` into `:torrent` (KeyboardMenu.kt:568-571, HomeShortcuts.kt:33,45).
4. **Boot autostart**: `TorrentBootReceiver` (manifest:257-263) -> if `TorrentPrefs.load(context).autostart` then `TorrentService.start` (`TorrentService.kt:191-198`).
5. **Content/file VIEW**: `handleIncomingIntent` also handles `content`/`file` schemes (`OpenTorrentActivity.kt:154-160`) — reads the whole stream with `readBytes()` then `addTorrentBytes` (note: manifest filter is magnet-only, so this path is reached via internal intents/file picker, not external share).
6. **Manual paste / search-result download**: `TorrentEngine.addLink` from the add-dialog (`OpenTorrentActivity.kt:491`) and from a search result card (388).

### 2.2 Process model — PASS (Jarrod's heavy-work rule), with one gap
- `OpenTorrentActivity` -> `process=":torrent"` (manifest:204); `TorrentService` -> `process=":torrent"` (254); `TorrentBootReceiver` -> `process=":torrent"` (258). The native libtorrent session therefore never loads in the main IME process.
- Main-process touchpoints are trivial: `KeyboardMenu`/`HomeShortcuts` only `startActivity`/enable a component.
- **Gap:** `OpenTorrentIconWidget` (manifest:511-513) has no `android:process`, so its `onReceive` (widget refresh + `goAsync` re-refresh, `OpenTorrentIconWidget.kt:51-91`) executes in the MAIN process. Work done there is light (widget update + delayed re-refresh), so severity is LOW, but it is an isolation inconsistency (finding #6).

### 2.3 Threads
| Thread | Where | Role |
|---|---|---|
| `TorrentEngine.scope` = `SupervisorJob + Dispatchers.IO` | `TorrentEngine.kt:90` | All engine work: session alerts handling, downloads, persistence, ticker. |
| libtorrent native threads | via `SessionImpl` created in `ensureStarted` (118-207) | BitTorrent protocol I/O; alert callbacks dispatched through the AlertListener (129-135). |
| 1 s engine ticker | `startTicker` (411-423) | Loads prefs, `evaluateGuards`, `refreshSnapshot` (StateFlow 103-107). |
| `TorrentService.scope` = `SupervisorJob + Dispatchers.Main.immediate` | `TorrentService.kt:49` | Command handling (`onStartCommand` 60-108) + 1,500 ms notification loop (92-98). |
| UI threads | `OpenTorrentActivity` Compose + `runOnUiThread` toasts (143-152) | Search fan-out per catalog wrapped in `withTimeoutOrNull(6500L)` on `Dispatchers.IO` (`TorrentSearchEngine.kt:57-138`). |

Shared state safety: `trackedHashes`/`directItems` = `ConcurrentHashMap` (94-95), `pendingSequential` = `ConcurrentHashMap.newKeySet` (96), `uiInForeground` = `@Volatile` (101). `started`/`sessionPausedByGuard` are plain `var`s (99-100) touched only from `ensureStarted`/ticker paths — acceptable but undocumented (finding #12).

---

## 3. Untrusted input handling

| Input | Source | Handling | Verdict |
|---|---|---|---|
| `magnet:` URI | External VIEW intent (`OpenTorrentActivity.kt:137-152`) | `extractMagnetHash` regex `btih:([0-9a-fA-F]{40})` (`TorrentEngine.kt:750-753`) -> `sha1FromHex` | Regex validates 40 hex chars at extraction; **`sha1FromHex` itself has no validation** (finding #2). |
| Pasted link text | Add dialog (`OpenTorrentActivity.kt:488-491`) | `addLink` branch on scheme: magnet / http(s) / `.torrent` suffix (`TorrentEngine.kt:237-290`) | Unknown schemes fall through silently; no explicit scheme allow-list rejection message. |
| `.torrent` bytes | File picker + content/file intents (`OpenTorrentActivity.kt:156, 247`) | `readBytes()` whole stream into memory, then `addTorrentBytes` | **Unbounded** (finding #4). |
| Search-result `downloadUrl` | Catalog JSON/HTML parsing (`TorrentSearchEngine.kt`) -> `addLink` (388) | Same `addLink` path | Built-in catalogs are all HTTPS; DOAB accepts `http` links from its API (`TorrentSearchEngine.kt:629`) which the NSC then blocks — informational. |
| Custom Torznab/RSS source URL + API key | User settings (`TorrentPrefs.kt:15-21`, saved JSON 153-185) | `searchCustomTorznabOrRss` appends `&apikey=` URL-encoded (`TorrentSearchEngine.kt:803-818`) | **No URL scheme validation** on save or use (finding #9); API key logged on failure (finding #5). |
| XML feed responses | `parseRssOrTorznab` (`TorrentSearchEngine.kt:831-886`) | `Jsoup.parse(xml, "", Parser.xmlParser())` (837) | Jsoup XML parser does not resolve external entities by default -> **XXE-safe PASS** (same invariant Open Read pinned with tests; Open Torrent has no regression test — see §9). |
| Internet Archive metadata JSON | `resolveInternetArchiveBestFile` (`TorrentEngine.kt:764-803`) | `https://archive.org/metadata/$id`, status-checked (772), priority pick EPUB>PDF>M4B>MP3>MP4>TXT, `URLEncoder` on path | HTTPS + status check PASS; body read unbounded (finding #4). |
| Direct-download filename | `downloadDirectFile` (`TorrentEngine.kt:805-901`) | `safeBase = titleHint.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().take(64).ifBlank { "book" }` (818-823); `File(saveDir, fileName)` (824) | **Path-traversal-safe PASS**: regex strip removes `/`, `\`, `..` sequences cannot survive; extension derived by `in`-check on lowercase urlPath (809-817). |

---

## 4. Storage & privacy

| Store | Path/keys | Write mode | Notes |
|---|---|---|---|
| Settings | SharedPreferences `open_torrent_prefs` (`TorrentPrefs.kt:64, 77`) | `edit{}.apply()` via `save()` (111-140) | `load()` clamps with `coerceIn` (79-109). Custom sources JSON incl. **plaintext apiKey** (160, 180). |
| Queue | `filesDir/open_torrent_queue.json` (`TorrentEngine.kt:545`) | `writeText` **non-atomic** (persistEntry 696, removePersistedEntry 713) | Crash mid-write corrupts; loads wrapped in `runCatching` -> silent data loss (finding #3). |
| Direct history | `filesDir/open_torrent_direct_history.json` (546) | `writeText` non-atomic, `@Synchronized` (586-601, write at 599) | Same corruption window (finding #3). |
| Dismissed files | `filesDir/open_torrent_dismissed.json` (547) | `writeText` non-atomic (mark 570, unmark 581) | Same (finding #3). |
| Cached `.torrent` bytes | `filesDir/torrent_files/<hash>.torrent` (311-313) | file write | Deleted on remove (714). |
| Downloads | `TorrentPrefs.downloadDir()` (142-151): public `Downloads/OpenTorrent` when SDK<R or `isExternalStorageManager()`, else `getExternalFilesDir/DOWNLOADS` or `filesDir/downloads`; `.apply { mkdirs() }` **return value unchecked** (150) | — | Finding #10. |
| Backup policy | `allowBackup="false"` (manifest:44) + `fullBackupContent` (45) + `dataExtractionRules` (46) | — | Prefs/downloads excluded by default — privacy PASS. |

**Log leakage (privacy):** `Log.w(TAG, "addLink: url=$link title=$titleHint")` (`TorrentEngine.kt:241`) and the failure re-log (286) print the **full URL including a custom-source `apikey` query param**; `Log.w(TAG, "Search fetch failed ($urlStr): …")` (`TorrentSearchEngine.kt:903`) does the same for Torznab fetches; torrent names logged (`TorrentEngine.kt:152`); `.torrent` download URL logged (917). Finding #5.

---

## 5. Engine integration (libtorrent4j)

- `ensureStarted` (`TorrentEngine.kt:118-207`) is `@Synchronized`; builds `SessionImpl` with `AlertListener` for `ADD_TORRENT`/`METADATA_RECEIVED`/`TORRENT_FINISHED`/`TORRENT_REMOVED`/`TORRENT_ERROR` (129-135); failure path logs + sets `started=false` (202-206).
- `buildSettingsPack` (219-234): `anonymousMode = hideIdentity` (user preference), **hardcoded DHT bootstrap nodes (226-229)**, user rate limits (`maxDownloadKbps`/`maxUploadKbps`, 0 = unlimited).
- `addLink` (237-290): magnet -> `sm.download` + `persistEntry` (249-261); http(s) -> IA id extraction (`extractInternetArchiveId` 755-758) -> `resolveInternetArchiveBestFile` -> `downloadDirectFile`, else `downloadBytes` + `addTorrentBytesInternal` (262-273); `.torrent` suffix path (274-282). **No VPN/Wi-Fi guard check anywhere in `addLink` or `downloadDirectFile`** — guards only pause/resume the libtorrent `Session` (finding #1).
- `evaluateGuards` (425-464): reads `ConnectivityManager` transport (VPN/Wi-Fi), sticky-battery state; precedence vpnOnly > wifiOnly > powerSaver; calls `session.pause()`/`resume()`.
- `shutdown` (402-409): `session=null`, `started=false`, `trackedHashes.clear()`, `sm.stop()` — **does not clear `directItems`, `errorsByHash`, `titleHints`, `pendingSequential`** (finding #7).
- `checkAutoShutdown` (532-542): when all downloads done -> stop service + shutdown; logs at 538.

---

## 6. Background service (`TorrentService.kt`)

- Channel `open_torrent_downloads`, `IMPORTANCE_LOW`, badge off (29, 121-133).
- `start()` uses `startForegroundService` on O+ inside `runCatching`; `startForeground(NOTIF_ID=4301, …, TYPE_DATA_SYNC)` on Q+; failure -> `stopSelf` (73-84). PASS.
- Commands: `PAUSE_ALL`/`RESUME_ALL`/`STOP` (60-108). `START_NOT_STICKY` (107) — deliberate, avoids surprise relaunch after kill. PASS.
- Idle auto-stop: 1,500 ms loop; when `activeCount==0 && totalDownloadBps==0 && !uiInForeground` for 20 ticks (~30 s) -> `stopForeground` + `stopSelf` (92-98), explicitly to stay under Android's 6 h `dataSync` limit. PASS.
- Notification PendingIntents: all carry `FLAG_IMMUTABLE` (141, 146, 151, 156) + `FLAG_UPDATE_CURRENT`. PASS.
- `TorrentBootReceiver` (191-198): exported=false; autostart opt-in via prefs. PASS.
- `WAKE_LOCK` permission declared (manifest:11) but never acquired by this service — dead permission (informational).

---

## 7. Exported components & permissions

| Component | Exported | Process | Verdict |
|---|---|---|---|
| `OpenTorrentActivity` (manifest:207) | true | `:torrent` | PASS — magnet VIEW only; `singleTask`; handles unknown URIs defensively (`handleIncomingIntent` returns on null data/scheme, 137-140). |
| `OpenTorrentLauncher` alias (222) | true | `:torrent` | PASS — MAIN/LAUNCHER only. |
| `TorrentService` (256) | **false** | `:torrent` | PASS. |
| `TorrentBootReceiver` (259) | **false** | `:torrent` | PASS. |
| `OpenTorrentIconWidget` (513) | true | **main** | AppWidget system broadcasts only; LOW risk but process gap (finding #6). |
| FileProvider `${applicationId}.media` (422-427) | false, `grantUriPermissions=true` | main | PASS — Open Torrent uses it only for the last-resort "open file" chooser (`OpenTorrentActivity.kt:1359-1367`) with `FLAG_GRANT_READ_URI_PERMISSION` (1365). Sharing chain: Samsung My Files deep-link (1336-1343) -> DocumentsUI (1345-1353) -> Downloads (1356-1357) -> FileProvider chooser (1359-1367). |

---

## 8. Code-structure findings

1. **`OpenTorrentActivity.kt` monolith (1,877 LOC):** UI, settings sheet, share chain and intent handling in one file. Matches the Open Read pattern; deferred like `BookReaderActivity` (2,592 LOC). Informational.
2. **`sha1FromHex` lacks validation** (`TorrentEngine.kt:109-116`): parses `clean.substring(i*2, i*2+2).toInt(16)` for i in 0..19 with no length/charset check -> `StringIndexOutOfBoundsException` on short input, `NumberFormatException` on non-hex. Magnet extraction regex shields the VIEW path, but any caller passing an odd string (e.g. future `xt=urn:tree:` or malformed prefs) hits it raw. **MEDIUM.**
3. **Non-atomic JSON persistence** (5 write sites: `TorrentEngine.kt:570, 581, 599, 696, 713`): all use `file.writeText(json)` directly. A process kill mid-write leaves truncated JSON; every loader is `runCatching { … }` so corruption silently drops the whole queue/history. **MEDIUM.**
4. **Unbounded network/IPC reads:** `downloadBytes` `it.readBytes()` (`TorrentEngine.kt:915`), IA metadata `readText()` (776), `downloadDirectFile` streams with **no size cap** (860-885), `httpGet` `it.readText()` (`TorrentSearchEngine.kt:901`), activity `readBytes()` for content/file intents (`OpenTorrentActivity.kt:156, 247`). **MEDIUM** (memory, not correctness).
5. **Sensitive data in logs:** full URLs with `apikey` at `TorrentEngine.kt:241, 286` and `TorrentSearchEngine.kt:903`; torrent names at `TorrentEngine.kt:152`. **MEDIUM** (privacy).
6. **Widget receiver in main process:** `OpenTorrentIconWidget` lacks `android:process` (`AndroidManifest.xml:511-513`). **LOW.**
7. **`shutdown()` incomplete state reset:** `TorrentEngine.kt:402-409` leaves `directItems`, `errorsByHash`, `titleHints`, `pendingSequential` populated after shutdown; a later `ensureStarted` would see stale direct items. **LOW.**
8. **Direct-item key collision risk:** `hash = "direct_${urlStr.hashCode().toUInt().toString(16)}"` (`TorrentEngine.kt:807`) — 32-bit `String.hashCode` can collide across different URLs, silently merging two distinct downloads in `directItems`. **LOW.**
9. **Custom source URL scheme unvalidated:** `TorrentPrefs.kt:15-21` stores free-form `url`; no scheme check on save (153-172) or load (174-185); `searchCustomTorznabOrRss` passes it to `httpGet` (TorrentSearchEngine.kt:798-829). NSC blocks cleartext anyway, but a `javascript:`/`file:`-style value would fail opaquely. API key stored plaintext in prefs. **LOW.**
10. **`downloadDir()` mkdirs unchecked:** `TorrentPrefs.kt:150` `.apply { mkdirs() }` ignores the boolean; a failed mkdir surfaces later as an obscure write error. **LOW.**
11. **Unsynchronized cache refresh:** `openStaxCache`/`fossCache` are `@Volatile` (TorrentSearchEngine.kt:665, 765) without a lock — benign double-fetch race under parallel catalog search. **LOW.**
12. **Hygiene nits:** dead `val url` (`TorrentSearchEngine.kt:781`); DOAB `http` links accepted from API (`TorrentSearchEngine.kt:629`, blocked by NSC downstream); plain (non-`@Volatile`) `started`/`sessionPausedByGuard` vars (`TorrentEngine.kt:99-100`); unused `WAKE_LOCK` permission (manifest:11). **LOW.**

---

## 9. Existing unit tests

**None.** There is no `app/src/test/java/helium314/keyboard/torrent/` directory (verified; test roots are `latin/`, `media/`, `music/`, `search/`, `settings/`, `tools/`, `tts/`, `voice/`). Every finding above is therefore unpinned by regression tests — contrast with Open Read's `BookReaderStoreTest`/`BookReaderStoreHardeningTest`. Highest-value first tests for R12-3: `sha1FromHex` validation, atomic-persistence corruption recovery, guard enforcement on the direct-download path, and a Jsoup-XXE invariant test mirroring Open Read's.

---

## 10. Findings summary

| # | Area | Verdict | Evidence |
|---|---|---|---|
| 1 | VPN/Wi-Fi guards | **FAIL — HIGH** | `evaluateGuards` pauses only the libtorrent session (`TorrentEngine.kt:425-464`); `addLink` (237-290) and `downloadDirectFile` (805-901) never consult guard state — direct downloads keep flowing over VPN/Wi-Fi while the session is paused. |
| 2 | `sha1FromHex` validation | **FAIL — MEDIUM** | `TorrentEngine.kt:109-116`: no length/charset check before `substring`/`toInt(16)`. |
| 3 | Atomic JSON persistence | **FAIL — MEDIUM** | `writeText` at `TorrentEngine.kt:570, 581, 599, 696, 713`; loaders `runCatching`-drop corrupted files. |
| 4 | Bounded reads & timeouts | **PARTIAL — MEDIUM** | Timeouts on every connection (PASS: `TorrentEngine.kt:767-768, 845-846, 908-909`… i.e. connect/read timeouts set; `TorrentSearchEngine.kt:888-896`), status checks everywhere (PASS: 772, 851, 911; `TorrentSearchEngine.kt:897`); but bodies unbounded: 776, 915, 860-885 (no cap), `TorrentSearchEngine.kt:901`, `OpenTorrentActivity.kt:156, 247`. |
| 5 | Log privacy | **FAIL — MEDIUM** | API key in URLs logged: `TorrentEngine.kt:241, 286`; `TorrentSearchEngine.kt:903`; names at `TorrentEngine.kt:152`. |
| 6 | Process isolation | **PARTIAL — LOW** | Activity/Service/BootReceiver in `:torrent` (manifest:204, 254, 258) PASS; widget receiver in main process (511-513, no `android:process`). |
| 7 | Shutdown completeness | **FAIL — LOW** | `TorrentEngine.kt:402-409` skips `directItems`/`errorsByHash`/`titleHints`/`pendingSequential`. |
| 8 | Direct-item keying | **WEAK — LOW** | `String.hashCode` collisions, `TorrentEngine.kt:807`. |
| 9 | Custom-source validation | **WEAK — LOW** | No URL scheme check (`TorrentPrefs.kt:15-21, 153-185`); plaintext apiKey (160, 180). |
| 10 | `downloadDir` mkdirs | **WEAK — LOW** | Return ignored, `TorrentPrefs.kt:150`. |
| 11 | Cache races | **WEAK — LOW** | `@Volatile` without sync, `TorrentSearchEngine.kt:665, 765`. |
| 12 | Hygiene nits | **INFO — LOW** | Dead var `TorrentSearchEngine.kt:781`; DOAB http links :629; non-volatile `started` flags `TorrentEngine.kt:99-100`; unused `WAKE_LOCK` manifest:11. |

### Cleartext / HTTPS policy (checklist item 1) — PASS with nuance
- App-wide cleartext OFF: `usesCleartextTraffic="false"` (manifest:41) + NSC base-config `cleartextTrafficPermitted="false"`; only localhost/127.0.0.1 exempt.
- All 10 built-in catalogs use `https://` (TorrentSearchEngine.kt catalog table 246-789).
- All four `HttpURLConnection` sites follow redirects (`TorrentEngine.kt:769, 847, 908`; `TorrentSearchEngine.kt:893`). An `https -> http` redirect downgrade is therefore **blocked by the platform** (NSC rejects the cleartext hop) rather than silently accepted — acceptable; unlike Open Read's pre-hardening `importUrl`, there is no code-level downgrade acceptance to fix. Optional R12-3 nicety: log/flag blocked redirect downgrades for diagnostics.
- Non-HTTP schemes: `addLink` only branches on magnet/http/https/`.torrent`; anything else falls through without a user-facing rejection message (informational).

### XXE (checklist item 3) — PASS
`Jsoup.parse(xml, "", Parser.xmlParser())` (`TorrentSearchEngine.kt:837`) does not resolve external entities by default; no regression test pins it (see §9).

### SPDX / licence (checklist item 5) — PASS
All 6 Kotlin files carry `// SPDX-License-Identifier: GPL-3.0-only` on line 1. libtorrent4j (BSD-3-Clause core + MIT bindings) and jsoup (MIT) are GPL-3.0 compatible; correct the `build.gradle.kts:157` comment wording for the ledger.

### Suggested R12-3 follow-ups (priority order)
1. Enforce `vpnOnly`/`wifiOnly` on the direct-download path (finding #1).
2. Validate `sha1FromHex` input (finding #2).
3. Atomic write-then-rename for the three JSON stores (finding #3).
4. Bounded reads with explicit caps for all six unbounded sites (finding #4).
5. Strip query strings / truncate before logging URLs (finding #5).
6. Low-risk batch: widget `android:process`, shutdown state reset, SHA-256-based direct key, custom-source scheme validation, mkdirs check, cache locks, hygiene nits.
7. Add the first `app/src/test/.../torrent/` test package pinning findings 1-5 (section 9).