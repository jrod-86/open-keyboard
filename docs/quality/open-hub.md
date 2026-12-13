# Quality Report — App 1: Open Hub (Plugins, Store & Local MCP)

- **Status:** Complete (all 4 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `71cb03d` (Job 1b tests), `80f9fef` (Job 1d MCP hardening), `55b3224` (Job 1e dedup + SPDX), `c58545b` (Job 1c SHA-256 + caps)
- **Unit tests added:** **+65 tests** (`OpenHubUnitTest` 38, `KeyboardMcpServerHardeningTest` 10, `ExternalAnswerCacheTest` 8, `PluginStoreHardeningTest` 9) — 0 failures.

## What Was Weak (from `docs/quality/open-hub-map.md`)
1. **Zero unit tests** across `PluginStore`, `McpServers`, `CommandPlugins`, `KeyboardMcpServer`, and `InstallActivity`.
2. **Security — unwired SHA-256 & unbounded downloads:** `InstallActivity` already supported verifying a `sha256` intent extra, but `PluginStore` never parsed or forwarded it; store JSON (HTTP + cache) and APK downloads/picks had no size caps; last-resort `ACTION_VIEW` fallback did not check for `https://`.
3. **Security & DoS — `KeyboardMcpServer`:** Bearer key comparison used `!=` (timing leak); a 2-thread non-daemon worker pool allowed two slow 180 s LLM generations to starve `ping`/`list_models` completely.
4. **Duplication & missing SPDX headers:** `McpServers` and `CommandPlugins` duplicated the exact same concurrent answer-cache/in-flight-dedup machinery; `InstallActivity.kt` and `plugin-starter/.../HelloCommands.kt` lacked `SPDX-License-Identifier: GPL-3.0-only`.

## Security Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Timing leak on MCP Bearer key (`!=`) | Constant-time `bearerMatches()` via `MessageDigest.isEqual` (UTF-8 bytes, null-safe, scheme-checked) | `KeyboardMcpServer.kt:63-68, :143` |
| 2-thread pool starvation on slow LLM calls | Upgraded to 7 **daemon** threads + `Semaphore(2)` with bounded `tryAcquire(1s)` & `release()` in `finally` on every path; 3rd concurrent generation returns clean `isError = true` busy response | `KeyboardMcpServer.kt:45-57, :214-237` |
| Unwired SHA-256 in plugin store | Parsed/validated 64-hex `Item.sha256` (backwards-compatible when absent) and passed `putExtra("sha256", ...)` to `InstallActivity` | `PluginStore.kt:24, :74-77, :93` |
| Unbounded store JSON & APK size | Added 1 MB `readBoundedText` cap on HTTP + cache reads in `PluginStore`; added 250 MB `MAX_APK_BYTES` cap on both pick (`copyCapped`) and download in `InstallActivity` with partial-file cleanup on error/overflow | `PluginStore.kt:23, :39-66`, `InstallActivity.kt:88-153, :233` |
| Unchecked fallback URL scheme | Guarded last-resort `ACTION_VIEW` fallback to `https://` only (`fallbackUrl`), leaving F-Droid `market://` intact | `PluginStore.kt:106` |
| Duplicated ask/cache & missing SPDX | Extracted shared `ExternalAnswerCache` used by both `McpServers` (cap 30) and `CommandPlugins` (cap 50); added `SPDX-License-Identifier: GPL-3.0-only` to `InstallActivity.kt` and `HelloCommands.kt` | `ExternalAnswerCache.kt`, `McpServers.kt`, `CommandPlugins.kt`, `InstallActivity.kt:1`, `HelloCommands.kt:1` |

## What Is Left (Low-Risk / Follow-Ups)
- **Store catalog JSON (`origin/apk:plugin-store.json`):** Add real `"sha256"` hashes to published plugin entries when ready — `PluginStore` now forwards them automatically and stays backwards-compatible for entries without one.
- **Scheme-guard `openSource()` and `InstallActivity` redirect `Location`:** Noted by local Critic as minor pre-existing follow-ups.
- **App-wide `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`):** Deferred to an app-wide network security config audit once all 9 apps are hardened.

## Lessons for Jarrod
1. **Wire both ends of a security check:** `InstallActivity` already had SHA-256 verification built in, but `PluginStore` never sent the extra — a classic "half-wired" gap that unit tests catch immediately.
2. **Never share a tiny thread pool between fast health checks and 3-minute AI calls:** Separating the HTTP worker pool (7 daemon threads) from a bounded `Semaphore(2)` for heavy LLM work keeps local servers responsive without dropping requests.
3. **Cap every stream that comes from the network or disk:** `readText()` / `copyTo()` are convenient in prototypes, but a 10-line chunked `readBounded` helper prevents OOMs and cache-fill DoS everywhere.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted private helper `generateWithSlot(ctx, failMsg, generate)` in `app/src/main/java/helium314/keyboard/latin/KeyboardMcpServer.kt`, removing the duplicated 10-line semaphore-acquire / model-check / 180 s timeout / `finally { release() }` block from the `"write"` and `"rewrite"` tool branches. Zero behaviour change; all 48 unit tests (`KeyboardMcpServerHardeningTest` 10/10 + `OpenHubUnitTest` 38/38) passed identically before and after.
- **Lessons for Jarrod:**
  1. **One place to maintain:** `write` and `rewrite` were copy-paste twins; any future change to the busy message, slot count, or timeout now happens in one helper instead of two places that could drift apart.
  2. **Hardening stayed intact:** Moving the semaphore and `finally` release verbatim into `generateWithSlot` kept every Round 4 safety guard (no hangs, no permit leaks) without duplicating them.
  3. **Tests before and after prove no drift:** Running the same 48 untouched server tests before and after a tidy-up is the simplest proof that behaviour did not change.
