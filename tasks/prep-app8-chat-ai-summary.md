# App 8 (Chat & Offline AI) — Light Prep Summary: Job 8b test plan & Job 8c hardening drafts

Read-only investigation. Sources: `docs/quality/chat-ai-map.md` (audit `chore/audit-chat-ai`), plus direct
reads of `WritingTools.kt`, `MadladTranslator.kt`, `PaddleOcr.kt`, `convert/Readers.kt`, `WriterService.kt`,
`ChatPersonalities.kt`, `ChatActivity.kt`, `SmartCompose.kt`, `ScanTextActivity.kt`, `AiWriter.kt`,
`ModelProvider.kt`, `AndroidManifest.xml`, `app/src/main/res/xml/`. No source modified, no Gradle run.

---

## Section 1 — Job 8b: Safety-net unit tests

### Pure-JVM testable surfaces (no Robolectric needed)

| Surface | File:line | Visibility today | Test approach |
|---|---|---|---|
| `unzip(bytes)` | `convert/Readers.kt:34` | **internal** | Build zips in-test with `ZipOutputStream` |
| `resolvePath(base, target)` | `convert/Readers.kt:71` | **internal** | Pure string logic |
| `xml()`, `Element.ln`, `a()`, `kids()` | `Readers.kt:54–67` | **internal** | Jsoup on small XML strings (Jsoup is a JVM dep) |
| `SmartCompose.tidy(before, out)` | `SmartCompose.kt:144` | **public** | Pure strings |
| `ChatStore.titleFor(msgs)` | `ChatPersonalities.kt` (public fun in object) | **public** | Pure lists |
| `WritingTools.Model` catalog (QUICK/BETTER) | `WritingTools.kt:51–60` | **public vals** | Assert https URLs, 64-hex sha256, size > 0 |
| `WritingTools.verified(file, m)` | `WritingTools.kt:328` | private → **internal** | Temp `File` + synthetic `Model` with matching sha256 |
| `TranslatePanel.name(tag)` | `TranslatePanel.kt:75` | **public** | Locale display names |
| Chat reply regexes `REFUSAL/THINK/HEADING/SENTENCE_END` | `ChatActivity.kt:70,:85–87` | private in companion → **internal** | Pure regex matching |
| `AiWriter.voiceAsk` regex | `AiWriter.kt:292` | private → **internal** | Pure regex matching |
| `WriterService` protocol codes | `WriterService.kt:93–97` | **public consts** | Sanity assert (cheap) |

Robolectric-only (deferred to a second batch if wanted): `ChatStore.save/load/all/migrate` (needs `filesDir`),
`SmartCompose.allowed()` (needs `LatinIME`), `ModelProvider` UID guard (`Binder.getCallingUid`).

### Minimal visibility changes

1. `WritingTools.verified` private → internal (`WritingTools.kt:328`).
2. `ChatActivity` companion regexes `REFUSAL`, `THINK`, `HEADING`, `SENTENCE_END` private → internal (`ChatActivity.kt:70,:85–87`).
3. `AiWriter.voiceAsk` private → internal (`AiWriter.kt:292`).
4. `Readers.kt` unzip/resolvePath already `internal` — no change. Optionally parameterise the 600 MB
   total cap (`Readers.kt:44`) as `unzip(bytes, totalCapBytes: Long = 600L*1024*1024)` so the cap path is
   testable without allocating 600 MB; same for the new per-entry cap (Job 8c F6).

### Concrete test cases (18)

1. `unzip`: single-entry zip round-trips name + bytes exactly.
2. `unzip`: directory entries skipped; leading `/` trimmed; duplicate entry names overwrite.
3. `unzip`: empty/garbage input with no entries → `ConvertProblem` ("looks damaged").
4. `unzip` cap: with lowered cap parameter, total > cap → `ConvertProblem` ("too big").
5. `unzip` per-entry cap (after F6 fix): one huge entry > per-entry cap → `ConvertProblem` before heap fills.
6. `resolvePath`: `"../media/a.png"` vs base `"word/document.xml"` → `"media/a.png"`.
7. `resolvePath`: `".."` at root is a no-op (removeAt guard); absolute `/x` → `"x"`; `"."`/empty segments ignored.
8. `resolvePath`: URL-encoded segments decoded (`%20` etc.).
9. `xml`/`a`: namespaced attribute `w:val` found by `a("val")`; `ln` strips `w:` prefix.
10. `titleFor`: first **user** message used; >40 chars → 38 + ellipsis; newlines → spaces; no user msg → "New chat".
11. `ChatStore` (Robolectric): save→load round-trip; empty chat not written; >300 messages capped to `takeLast(300)`; `all()` newest-first; legacy `chat/conversation.json` migrated.
12. `WritingTools` catalog: both `Model`s use `https://`, 64-char lowercase-hex sha256, positive size, distinct ids.
13. `verified`: file whose SHA-256 matches → true and `.ok` marker written; mismatch → false and file deleted; fresh `.ok` marker short-circuits hashing.
14. `tidy`: strips echoed typed prefix and repeated tail words; commentary ("It's likely…") and quoted output → null; >60 chars or empty → null; cuts at first sentence end; ≤6 words; mid-sentence capitalisation lowered but "I" kept.
15. `voiceAsk`: "hey keyboard, can you write me a poem about cats" matches; unrelated text ("write code please") does not; case-insensitive.
16. `REFUSAL` regex: matches "I can't help you with that" / "As an AI, I don't…"; not normal replies.
17. `THINK`/`HEADING`: `<think>…</think>` (incl. unterminated) stripped; leading `#+ ` removed.
18. `TranslatePanel.name`: "en"/"km" resolve to English display names; unknown tag doesn't crash.

---

## Section 2 — Job 8c: Security & reliability hardening

| # | Finding | Exact location | Proposed fix | Risk / defer? |
|---|---|---|---|---|
| F2 | No redirect-scheme validation | `WritingTools.kt:130` (DownloadManager), `MadladTranslator.kt:92`, `PaddleOcr.kt:182` (`HttpURLConnection`) | DownloadManager paths: rely on existing SHA-256+size verify (`WritingTools.kt:328–331`, `PaddleOcr.kt:191`) — system service can't be given a scheme hook. PaddleOcr: set `instanceFollowRedirects=false`, follow hops manually, refuse non-https. | Low. Keep https→https hops (HF CDN redirects). |
| F1 | `usesCleartextTraffic="true"` | `AndroidManifest.xml:40` | Replace with a `network_security_config.xml` (cleartext off, or scoped). | **Defer/flag**: whole-app flag — music/lyrics/voice lookups may rely on it; needs an app-wide audit, not just AI. |
| F6 | No per-zip-entry decompression cap | `convert/Readers.kt:34–45`; only 600 MB total cap at `:44` | Add per-entry cap (suggest 200 MB, product decision) inside the `while` loop before `readBytes` accumulates; `ConvertProblem` on breach. | Low. In-memory unzip means zip-slip is already N/A (`Readers.kt:45`, `resolvePath` guard). |
| F7 | Last scan photo persists in cache | `ScanTextActivity.kt:171–172` (delete-before only); `useText()` at `:464–470` never deletes `photoFile` | Delete `photoFile` in a `finally` after OCR/preview completes (or in `onDestroy`); keep `PhotoTextView` bitmap in memory. | Low. Must not delete while select-mode still reads the bitmap — verify order. |
| F3 | `WriterService` has no `android:permission` | `AndroidManifest.xml:195–197` (exported=false, process `:chat`) | Add signature-level permission `io.github.jrod86.openkeyboard.permission.WRITER` + `android:permission`. | Low. Only same-UID components bind today. |
| F10 | `allowBackup="true"` includes chat JSON | `AndroidManifest.xml:42`; chats at `filesDir/chat/chats` (`ChatPersonalities.kt:153`); **no** `backup_rules.xml`/`data_extraction_rules.xml` exists (`res/xml/` verified) | Add `fullBackupContent` + `dataExtractionRules` excluding `chat/` — **if** privacy decision is "chats stay on-device". | **Decision needed**: app also has its own backup/restore (`settings/`); confirm intent before excluding. |
| F4 | `AiWriterActivity` in main IME process | `AndroidManifest.xml:171–177` (no `android:process`) | Generation already delegated to `:chat` (`WritingTools.kt:161` remote flag), so typing is safe; moving the Activity to `:chat` saves IME-process memory. | **Defer**: `AiWriter` undo state + `WritingTools` objects live in the IME process; needs investigation of shared state before moving. |
| F8 | Dead `ACTION_VIEW` branch | `ConverterActivity.kt:105` (no VIEW filter in manifest `:265–266`) | Remove branch or add filter. Cosmetic. | Defer. |
| F5 | No incognito gating on user-initiated AI paths | `SmartCompose.kt:84` gates well; `TranslatePanel`, `AiWriter.write` (`AiWriter.kt:175–176`) don't | Document as intentional (explicit user action). No code change. | None. |

**Order of attack (lowest risk first):** F6 per-entry cap → F7 scan.jpg cleanup → F3 permission →
PaddleOcr redirect check (F2 partial) → F10 backup exclusion (after decision) → F1 cleartext config (app-wide audit).