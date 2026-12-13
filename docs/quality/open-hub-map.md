# Open Hub — Architectural & Security/Privacy Map (audit-open-hub, Job 1a)

- **Date:** 2026-12-13 · **Branch:** `chore/audit-open-hub` · **Base:** `main` @ `28ca7f9` (test 429)
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code was changed, no build run.
- **Scope:** plugins, plugin store, MCP client/server, `ModelProvider`, `CommandPlugins`, `installer-plugin/`, `plugin-starter/`, manifest declarations, and Open Hub tests.

---

## 1. File inventory (every Open Hub file, LOC, purpose)

### 1.1 App core — `app/src/main/java/helium314/keyboard/latin/`

| File | LOC | Purpose |
|---|---|---|
| `Plugins.kt` | 210 | Plugin registry: built-in plugin list (25-37), app-drawer apps (43-52), on/off prefs (66-104), discovers other apps' `ACTION_PROCESS_TEXT` actions (119-144), carries selected text to/from an app via `PluginActionActivity` (147-210). |
| `McpServers.kt` | 248 | MCP **client**: stores user-added remote MCP servers (23-40), refreshes their tools into `/` commands on a background thread (51-82), parses typed args into tool calls (113-139), sends `tools/call` over Streamable-HTTP JSON-RPC (151-246). |
| `KeyboardMcpServer.kt` | 200 | Local MCP **server** on `127.0.0.1:8765` (29-30) exposing `write`/`rewrite`/`list_models` to on-phone AI apps; hand-rolled HTTP, Bearer-key auth (91-131). |
| `CommandPlugins.kt` | 114 | Discovers external apps exposing `/` commands via content providers (`io.github.jrod86.openkeyboard.COMMANDS`, 30), refresh throttled to 1/min (44-79), runs commands with a 3 s join timeout (81-88, 99-111). |
| `ModelManager.kt` | 143 | Inventory of every downloaded AI model (25-85), delete (103-116), records which plugin apps opened a model (89-98), trust badge heuristic (125-140). |
| `ModelProvider.kt` | 92 | Exported `ContentProvider` sharing models **read-only** to switched-on plugin apps; caller check via `Binder.getCallingUid()` (28-46), path-traversal-guarded `openFile` (68-80). |
| `PluginStore.kt` | 83 | Fetches `plugin-store.json` from GitHub (18), 8 s timeouts + offline cache in internal files (26-42), launches F-Droid / APK Installer / browser (62-82). |
| `SpeedMeter.kt` | 74 | Open-speed/freezes/memory stats shown on the Open Hub screen (used by `PluginsScreen.kt:73,193`). |
| `SlashCommands.kt` | 265 | `/` command registry & matching — the integration point where MCP (100-108) and app commands (109-112) answers surface in the suggestion bar. Not Open Hub itself, but part of the data path. |
| `App.kt` | 89 | `Application.onCreate` starts `KeyboardMcpServer` in the main IME process only (42-44). |

### 1.2 Settings UI

| File | LOC | Purpose |
|---|---|---|
| `app/src/main/java/helium314/keyboard/settings/screens/PluginsScreen.kt` | 416 | The "Open Hub" screen (68): plugin switches (47-66), MCP server add/remove UI (104-181), `KeyboardMcpCard` with key display/copy (384-416), SpeedMeter (189-229), Model Manager (236-312), Plugin Store (319-377). |

### 1.3 Manifest — `app/src/main/AndroidManifest.xml` (449 LOC), Open Hub–relevant entries

| Lines | Entry | Notes |
|---|---|---|
| 11-34 | permissions | incl. `INTERNET` (17); nothing Open Hub–specific beyond that. |
| 41 | `android:usesCleartextTraffic="true"` | app-wide cleartext allowed (see §4.2). |
| 114-118 | `PluginActionActivity` | `exported="false"`, transparent theme. |
| 296-303 | `ModelProvider` | `exported="true"`, authority `${applicationId}.models` (= `io.github.jrod86.openkeyboard.models`), intent action `…MODELS`; **no `android:permission`**. |
| 421-435 | `<queries>` | sees `COMMANDS` providers (425-427), `PROCESS_TEXT` activities (428-431), `org.fdroid.fdroid` (433), `io.github.jrod86.okinstaller` (435). |

### 1.4 `installer-plugin/` (standalone Gradle project, not in `settings.gradle`)

| File | LOC | Purpose |
|---|---|---|
| `app/src/main/java/io/github/jrod86/okinstaller/InstallActivity.kt` | 227 | APK Installer: pick/download an APK, show label + permissions, install via `PackageInstaller` (169-192); optional SHA-256 check (96, 122, 128-131); `InstallResult` receiver (209-225). |
| `app/src/main/AndroidManifest.xml` | 33 | `REQUEST_INSTALL_PACKAGES` + `INTERNET` (3, 5); exported `InstallActivity` singleTask with LAUNCHER, `VIEW content://…apk`, and custom `INSTALL` + `https` filters (12-30); `InstallResult` exported=false (31); `SOURCE_URL` meta-data (9-10). |
| `app/build.gradle.kts` | 16 | minSdk 28, targetSdk 36, no dependencies. |

### 1.5 `plugin-starter/` (standalone Gradle project, example plugin)

| File | LOC | Purpose |
|---|---|---|
| `app/src/main/java/com/example/okplugin/HelloCommands.kt` | 46 | Example `/hello` + `/models` command provider; shows how to query `ModelProvider` (28-41). |
| `app/src/main/AndroidManifest.xml` | 24 | No INTERNET (2); exported provider with `COMMANDS` filter (15-22); `queries` for `MODELS` (5-7); `SOURCE_URL` (11-13). |
| `app/build.gradle.kts` | 16 | minSdk 24, targetSdk 36, no dependencies. |

### 1.6 Docs & store data

- `PLUGINS.md` (181) — plugin-author contract: 3 s answer rule, privacy promises ("only what is typed after its own command"), trust badge, store JSON schema, MCP server docs.
- `plugin-store.json` — **not in this repo**; lives on the `apk` branch (`PluginStore.kt:18`).

### 1.7 Tests

**Zero Open Hub tests.** `findstr` over `app/src/test/java/**/*.kt` for `Plugins|Mcp|ModelProvider|PluginStore|CommandPlugins|open_keyboard_plugin` → no matches. Existing tests cover input logic, layouts, music, voice clone, etc., but nothing in the plugin/MCP/model-sharing path.

---

## 2. Architecture map

### 2.1 Processes
- All Open Hub code runs in the **main IME process** (`helium314.keyboard.latin`): `KeyboardMcpServer` is started from `App.kt:44`, and `App.kt:42` early-returns for `:tts/:chat/:tools/:music/:convert/:imagemaker`, so the MCP server exists only in the IME process.
- `ModelProvider` is served by the IME process (declared without `android:process`, manifest 297-303); plugin apps reach it cross-process via ContentProvider.
- External plugin apps run in their own processes; `installer-plugin` and `plugin-starter` are separate APKs.

### 2.2 Entry points & threads

| Entry point | Thread | Evidence |
|---|---|---|
| `KeyboardMcpServer` accept loop | daemon thread `keyboard-mcp` + fixed pool of **2** workers | `KeyboardMcpServer.kt:35,64-68` |
| `McpServers.refresh` (tools/list per server) | thread `mcp-refresh`, results posted to main | `McpServers.kt:58,74` |
| `McpServers.ask` (tools/call) | thread `mcp-call`, answer posted to main | `McpServers.kt:155,169` |
| `CommandPlugins.refresh` | thread `command-plugins` | `CommandPlugins.kt:50` |
| `CommandPlugins.answer` / `callWithTimeout` | thread `command-plugin-run` → inner thread `command-plugin-call` joined for 3 s | `CommandPlugins.kt:83-86,104-105` |
| `PluginStore.load` | Compose `Dispatchers.IO` | `PluginsScreen.kt:327` |
| `ModelManager.list` | Compose `Dispatchers.IO` (244) **and** ModelProvider Binder thread (52-66) | `PluginsScreen.kt:244`, `ModelProvider.kt:52-66` |
| `ModelProvider.call/openFile` | Binder threads | `ModelProvider.kt:52,68` |
| `InstallActivity` download/hash/install | plain `thread { }` | `InstallActivity.kt:89,99,178` |

### 2.3 Data flows (what leaves the phone)
1. **MCP client:** typed args after an `/mcp` command → `arguments()` → JSON-RPC `tools/call` POST to the server URL (`McpServers.kt:113-139,157,204-218`). `tools/list` happens on refresh with no user text (`McpServers.kt:62`).
2. **Command plugins:** args after the command → `Bundle("args")` → provider `call("run")` (`CommandPlugins.kt:105`).
3. **Text actions:** selected text (or whole composed text) → `PluginActionActivity` → `ACTION_PROCESS_TEXT` extra (`Plugins.kt:150-168,192-194`).
4. **Plugin store:** GET of `plugin-store.json` over HTTPS; APK URLs handed to the installer (`PluginStore.kt:29-42,62-73`).
5. **Keyboard MCP server:** AI apps POST requests to `127.0.0.1:8765/mcp`; `write`/`rewrite` feed text to the on-phone writing model (`KeyboardMcpServer.kt:176-199`). Nothing is sent outbound by this server.
6. **Model sharing:** plugin apps read model files through `ModelProvider` (fd-based, read-only) (`ModelProvider.kt:68-80`).

### 2.4 Permissions used by Open Hub paths
- App: `INTERNET` (manifest 17) for MCP client + store; `WRITE_SETTINGS`/others unrelated.
- installer-plugin: `REQUEST_INSTALL_PACKAGES` (manifest 3), `INTERNET` (5).
- plugin-starter: none (manifest 2 comment) → trust badge shows "Works offline" (`ModelManager.kt:125-140`).

---

## 3. Security & privacy checklist

### 3.1 Typed text / password / clipboard exposure

| Question | Answer | Evidence |
|---|---|---|
| Can an MCP **client** server see typed text? | Only what the user types **after** an `/mcp` command, and only when they tap "Ask". `arguments()` builds args solely from that string. | `McpServers.kt:113-139` (args parsing), `151-170` (ask), `SlashCommands.kt:100-108` (Ask gating) |
| Can a command **plugin** see more? | No — only `extras["args"]` = text after its own command. Documented contract. | `CommandPlugins.kt:105`; `CommandPlugins.kt:28` comment; `PLUGINS.md` §Privacy |
| Can a text-action app see more? | Only the selection, or the **entire composed text of the field** when nothing is selected (`getExtractedText`). In a password field the app's own editor decides what `getExtractedText` returns; the keyboard sends whatever it gets. | `Plugins.kt:152-162` |
| Keyboard MCP server tools | `write`/`rewrite` take text **from** the calling AI app; `list_models` exposes only model names/sizes/used-by. No typed text, no clipboard, no passwords. User-made voices filtered out (`!it.userMade`). | `KeyboardMcpServer.kt:163-174,176-199` |
| Clipboard | No plugin/MCP path reads the clipboard. The MCP **key** is user-copied to the clipboard (and shown on screen) — any app with clipboard access can then read the key. | `PluginsScreen.kt:389-393,407-408` |
| Where tokens live | MCP server tokens stored in plain SharedPreferences JSON (`open_keyboard_mcp_servers`); keyboard MCP key in `open_keyboard_mcp_server` (MODE_PRIVATE). Both app-private, not backed up separately, but plaintext on disk (device unlocked / rooted readable). | `McpServers.kt:23,36-40`; `KeyboardMcpServer.kt:31,37,42-47` |

**Privacy verdict:** the design is genuinely minimal — plugins only ever receive explicitly-invoked text. Residual items: whole-field extraction for text actions (`Plugins.kt:154`), key visible on screen + clipboard (`PluginsScreen.kt:408`), plaintext token storage (`McpServers.kt:39`).

### 3.2 Network calls

| Call | URL / scheme | Timeouts | Verification | Evidence |
|---|---|---|---|---|
| MCP client `initialize`/`tools/list`/`tools/call` | user-entered URL; **enforced https** unless host is `localhost`/`127.0.0.1` | connect 8 s, read 30 s | TLS only; no pinning, no response signature (dynamic API — acceptable) | `McpServers.kt:206` (require), `210-211` (timeouts), `216` (Bearer) |
| Plugin store list | `https://raw.githubusercontent.com/…/plugin-store.json` | 8 s / 8 s | **No SHA-256 or signature check on the JSON** — trust = TLS + GitHub branch `apk` | `PluginStore.kt:18,31-33` |
| Store "Get" → installer | APK URL must start `https://` and end `.apk` before being passed on | — | URL-shape check only; no hash passed | `PluginStore.kt:63-66` |
| Store "Get" fallback | `ACTION_VIEW` on `item.download ?: item.source` — **no https enforcement on this path** (whatever the JSON says, opened by browser/F-Droid) | — | none | `PluginStore.kt:69-71` |
| APK Installer download | intent data must be `https` scheme; manual redirect loop ≤ 5 hops | 15 s / 30 s | **SHA-256 check exists but is dead code in practice**: the store never passes a `sha256` extra and `PluginStore.Item` has no sha256 field | `InstallActivity.kt:70,104-112,122,128-131`; `PluginStore.kt:19-23,65-66` |
| App-wide | `usesCleartextTraffic="true"` permits cleartext for **any** component; the Open Hub paths enforce https in code, but the manifest flag weakens that guarantee globally | — | — | manifest 41 |

Error handling: MCP client maps 401/403/≥400 and session expiry (`McpServers.kt:219-222,177-184`); store falls back to cache with a user-visible note (`PluginStore.kt:34-42`); installer reports server errors (`InstallActivity.kt:112,124`). All network I/O is off the main thread except the store load, which is on `Dispatchers.IO` (`PluginsScreen.kt:327`).

### 3.3 Storage & untrusted input

| Item | Finding | Evidence |
|---|---|---|
| Store JSON | Parsed with `org.json`; **no size limit** on `readText()`; missing fields default via `optString`; only `package`/`name` are required (`getString` throws → whole parse fails → offline fallback) | `PluginStore.kt:33,39,44-52` |
| Store cache | Internal `filesDir/plugin-store.json` (app-private) | `PluginStore.kt:26` |
| APK pick | Content URI copied to `cacheDir/picked.apk`; **unbounded copy** (no max size) | `InstallActivity.kt:87-94` |
| APK download | Streamed to `cacheDir/download.apk`; **no size cap**; only validation is `getPackageArchiveInfo` (Android parses the APK; a non-APK is rejected) | `InstallActivity.kt:100,113-121,135-137` |
| Zip handling | No zip extraction anywhere in Open Hub → no zip-slip surface. `ModelProvider` serves files directly from internal storage | `ModelProvider.kt:68-80` |
| ModelProvider path traversal | **Guarded:** canonicalized file must stay under the model root (`startsWith(root.path + File.separator)`); mode must be `"r"` | `ModelProvider.kt:69,74-77` |
| Model listing | `filesIn`/`sizeOf` walk directories unbounded (fine for model dirs; runs on Binder thread) | `ModelProvider.kt:50`, `ModelManager.kt:100` |
| Answer caches | MCP answers: capped 5 000 chars, cache cleared past 30 entries. Command-plugin answers: same, past 50. Prevents unbounded growth from remote servers | `McpServers.kt:166-167`; `CommandPlugins.kt:106-107` |
| MCP server request body | `Content-Length` required (411), ≤ 200 000 bytes (413), header lines ≤ 8 192 chars; negative/garbage length can't OOM (worker wraps `handle` in `runCatching`) | `KeyboardMcpServer.kt:87,114-117,67` |
| Storage location | All Open Hub storage is **internal** (`filesDir`/`cacheDir`/SharedPreferences). Models may also live in `getExternalFilesDir` (app-specific external, not world-readable) | `PluginStore.kt:26`; `InstallActivity.kt:90,100`; `ModelManager.kt:47-48` |

### 3.4 Android components

| Component | Exported | Protection | Evidence |
|---|---|---|---|
| `ModelProvider` | **yes** (manifest 297-303) | No `android:permission`. Code-level gate: caller UID must map to a package that is a **switched-on** command plugin or text-action app (`callerLabel()`), else error bundle / `SecurityException`. `query/insert/delete/update` are inert (return null/0) → read-only. | `ModelProvider.kt:28-46,55,69-70,82-86` |
| `PluginActionActivity` | no (manifest 114-118) | internal only; receives component + text from `Plugins` | manifest 114-118; `Plugins.kt:164-167` |
| `LatinIME` service | yes | `BIND_INPUT_METHOD` system permission | manifest 54-58 |
| installer `InstallActivity` | **yes** (installer manifest 12-30) | Any app can send it `INSTALL` + https URL or `VIEW` content URI. Mitigations: https-only scheme check (70), user must tap Install, Android's installer confirmation dialog, `getPackageArchiveInfo` sanity check (136). Downside: **any** app can make it download **any** https URL (bandwidth/battery), not just store URLs. | installer manifest 12-30; `InstallActivity.kt:67-72,135-137,169-175` |
| installer `InstallResult` receiver | no (installer manifest 31) | system-only PackageInstaller callbacks | installer manifest 31 |
| plugin-starter `HelloCommands` | yes (starter manifest 15-22) | example app; no permission; keyboard only queries **exported** providers anyway | starter manifest 15-22; `CommandPlugins.kt:55` |
| `SystemBroadcastReceiver` | yes (manifest 380-389) | not Open Hub–specific (package-replaced/boot) | manifest 380-389 |

**PendingIntents:** the only one in Open Hub is the install callback — `FLAG_UPDATE_CURRENT or FLAG_MUTABLE` (`InstallActivity.kt:185-186`). Mutable is the common PackageInstaller pattern, but `FLAG_IMMUTABLE` would be sufficient/harderening; request code is the session id so no collisions. No `PendingIntent` in the keyboard app itself.

**Implicit vs explicit intents:** `PluginStore.get` uses explicit `setPackage` for the installer (65) and F-Droid (69); the fallback `ACTION_VIEW` on a URL (71), `ACTION_DELETE` (81), and `openSource` (77) are implicit but URL/package-scoped and wrapped in `runCatching`. `PluginActionActivity` forwards an **explicit** component intent (`Plugins.kt:192`). No broadcast-style implicit intents with sensitive extras.

**Notes / weaknesses:**
- `ModelProvider` has no manifest-level permission, so *any* installed app can probe the provider and learn model names/sizes only if it passes `callerLabel()`; a non-plugin gets an error bundle (55) — acceptable, but a signature-defined permission would be tighter.
- `callerLabel()` trusts the keyboard's own prefs; a plugin app that was switched on keeps access until switched off — by design.
- `ModelProvider.call()` triggers `CommandPlugins.refresh` when the provider list is empty (57) — a cold caller can wake the whole plugin scan; refresh is throttled (60 s) and threaded (`CommandPlugins.kt:46,50`).

### 3.5 Local MCP server (`KeyboardMcpServer`)

| Check | Finding | Evidence |
|---|---|---|
| Bind address | **`127.0.0.1` loopback only** (`InetAddress.getLoopbackAddress()`), backlog 4 — never `0.0.0.0` | `KeyboardMcpServer.kt:61` |
| Auth | `Authorization: Bearer <key>`; key = 18 random bytes via `SecureRandom`, hex-encoded, created once, rotatable ("New key") | `KeyboardMcpServer.kt:42-47,110`; `PluginsScreen.kt:413` |
| Key comparison | **Plain `!=` string compare — not constant-time.** Minor timing side-channel; low risk on loopback but worth noting. | `KeyboardMcpServer.kt:110` |
| Key storage/display | MODE_PRIVATE SharedPreferences; shown in plaintext on the Open Hub screen and copyable to clipboard (usable by clipboard-reading apps) | `KeyboardMcpServer.kt:37,46`; `PluginsScreen.kt:388,407-412` |
| Key logging | not logged (only start/failure messages) | `KeyboardMcpServer.kt:62,67,70` |
| Request size limits | header lines ≤ 8 192 chars (87); `Content-Length` required else 411 (114); body ≤ 200 000 else 413 (115); socket timeout 15 s until body read, then removed (92,119) | as cited |
| Input validation | path must be `/mcp` (108); method whitelist GET→405 / DELETE→200 / POST only (111-113); JSON parse failure → 400 `-32700` (120-121); RPC method whitelist `initialize/ping/tools/list/tools/call` else `-32601` (133-161); tool name whitelist + arg checks (empty request, style enum) (176-199) | as cited |
| CORS / DNS rebinding | **No `Host`/`Origin` check and no CORS headers sent** → browsers block cross-origin *reads* (no `Access-Control-Allow-Origin`); an OPTIONS preflight carries no Authorization → 401 (110). A malicious website therefore cannot read responses without the key. No Host-header validation means a rebinding page that *learns* the key could use it — the key is the only secret, which is the intended design. | `KeyboardMcpServer.kt:105-113` (no ACAO header emitted) |
| Error handling | per-connection `runCatching` (67); tool-call failures returned as `isError` text, never a crash (176-199); `getOrElse` fallback (199) | as cited |
| Thread capacity | **fixed pool of 2 workers** (35); each `write`/`rewrite` blocks its worker up to **180 s** (`withTimeoutOrNull(180_000)`, 182, 191) → two concurrent generations stall all other requests until they finish. Structural weakness for an "AI hub". | `KeyboardMcpServer.kt:35,182,191` |
| Lifecycle | started only if enabled at `App.onCreate` (56, `App.kt:44`); `stop()` closes socket, accept loop exits (65-67, 73-76); port-in-use handled with user-visible message (62; `PluginsScreen.kt:409`) | as cited |

### 3.6 Existing tests

**0 tests cover Open Hub** (verified: no test file references `Plugins`, `McpServers`, `KeyboardMcpServer`, `CommandPlugins`, `PluginStore`, `ModelProvider`, `ModelManager`, or the `open_keyboard_plugin` pref key). The pure-logic parts that would be easy to unit-test first: `McpServers.arguments()` (113-139), `McpServers.commandName()` (84), `PluginStore.parse()` (44-52), `ModelManager.Entry.id` derivation (23), `SlashCommands.calc/convert` (already exercised indirectly).

---

## 4. Code-structure observations

1. **Duplicated ask/cache machinery.** `McpServers` (143-170) and `CommandPlugins` (95-111) each reimplement `answers`/`asking` maps, the 5 000-char cap, the "clear when > N" rule, and main-thread posting. A small shared helper would remove ~40 lines of near-identical code.
2. **Duplicated refresh throttling.** `McpServers.refresh` (51-54, 30 min) and `CommandPlugins.refresh` (44-47, 60 s) repeat the same `lastRefresh` guard pattern; both also call `Plugins.seedOutside` and post to `SlashCommands.setExternal`.
3. **Two hand-rolled MCP transports.** Client (`McpServers.kt:204-246`, HttpURLConnection + SSE parsing) and server (`KeyboardMcpServer.kt:91-131`, raw sockets) share protocol constants (`2025-06-18`) but duplicate JSON-RPC framing logic; the server's SSE-less "plain JSON answers" choice is documented (25) and simplifies things — keep, but note the divergence.
4. **Main-thread I/O (minor).**
   - `PluginsScreen.kt:35` calls `Plugins.appActions(ctx, fresh = true)` inside `remember {}` → `queryIntentActivities` + `loadLabel`/`loadIcon` (`Plugins.kt:130-140`) run on the settings main thread. Cached for 10 min afterwards (`Plugins.kt:119-127`), and the comment at 120-122 shows this was a known startup-cost issue.
   - `PluginsScreen.kt:131` loads a package icon on the composition thread.
   - `ModelProvider.call()` does directory walks (`filesIn`, 50) on a Binder thread — unbounded but small in practice.
5. **Huge-ish UI file.** `PluginsScreen.kt` (416 LOC) holds 5 cards + the main screen in one file with deeply nested composables; the main `PluginsScreen` composable is ~150 lines (33-182). Splitting per card would help the next refactor.
6. **Missing error handling spots.**
   - `InstallActivity.download` has no max-bytes guard (113-121) — a huge/malicious URL can fill cache.
   - `PluginStore.load` reads the whole JSON with no size cap (33, 39).
   - `KeyboardMcpServer` key compare is not constant-time (110).
   - `CommandPlugins.callWithTimeout` (81-88): on join timeout the worker thread keeps running and later writes `answers[key]` — harmless but the 3 s contract is only enforced on the reader side.
7. **Licence compliance (GPL-3.0 rule).** All Open Hub files carry `SPDX-License-Identifier: GPL-3.0-only` (first line of each); `App.kt` is `Apache-2.0 AND GPL-3.0-only` (line 1). `installer-plugin`/`plugin-starter` have **no SPDX headers** (InstallActivity.kt:1 starts with `package`) and their `build.gradle.kts` declare no licence — they are original code in this repo, so GPL-3.0 applies by inheritance, but adding SPDX headers would make the rule auditable. No third-party deps in either plugin project (both `build.gradle.kts` = AGP only); the MCP work uses only `org.json`/`java.net` — no new dependencies, so no licence risk introduced.

---

## 5. Summary for the Architect (ranked weakness candidates)

| # | Weakness | Where | Severity hint |
|---|---|---|---|
| 1 | SHA-256 verification of store APKs is implemented but never wired (store passes no hash; `Item` has no field) | `InstallActivity.kt:122` vs `PluginStore.kt:19-23,65-66` | Medium — supply-chain integrity gap |
| 2 | Keyboard MCP server: 2-worker pool + 180 s blocking calls → 2 slow generations stall the hub | `KeyboardMcpServer.kt:35,182,191` | Medium — availability |
| 3 | `usesCleartextTraffic="true"` app-wide weakens the in-code https enforcement | manifest 41 | Low-Medium — hardening |
| 4 | Duplicated ask/cache + refresh-throttle logic across `McpServers`/`CommandPlugins` | `McpServers.kt:143-170`; `CommandPlugins.kt:95-111` | Low — refactor |
| 5 | Non-constant-time key compare; key visible on screen/clipboard | `KeyboardMcpServer.kt:110`; `PluginsScreen.kt:408` | Low |
| 6 | `ModelProvider` exported with no manifest permission (code-level gate only) | manifest 297-303; `ModelProvider.kt:28-46` | Low |
| 7 | Unbounded downloads/JSON reads (no size caps) | `InstallActivity.kt:113-121`; `PluginStore.kt:33,39` | Low |
| 8 | Zero unit tests for all Open Hub logic | `app/src/test/` | Medium — regression risk |
| 9 | Missing SPDX headers in `installer-plugin`/`plugin-starter` | those modules' sources | Low — licence auditability |
| 10 | Main-thread package-manager work in Open Hub screen | `PluginsScreen.kt:35,131` | Low |

**Strong points worth preserving:** loopback-only MCP server with Bearer key; read-only, traversal-guarded `ModelProvider`; https enforcement for MCP client and store APK URLs; 3 s plugin timeout; new-outside-plugins-start-off seeding (`Plugins.kt:83-98`); answer caps everywhere; offline fallback for the store.

---
*End of map. Next step per spec: Architect ranks weaknesses and plans small refactor jobs.*