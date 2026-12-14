# Quality Report — App 7: Open Read (Book & Article Reader)

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `a62e685` (Job 7b tests), `e273bb4` (Job 7c hardening)
- **Unit tests added:** **+29 tests** (`BookReaderStoreTest` 19, `BookReaderStoreHardeningTest` 10) — 0 failures.

## What Was Weak (from `docs/quality/open-read-map.md`)
1. **Zero unit tests** for `BookReaderStore` (TXT/RTF/HTML/DOCX/EPUB parsing, paragraph splitting, library storage, bookmarks).
2. **Security — zip-bomb & unbounded import risks:** `parseDocx`, `parseEpub`, and `importUri` (SAF copy) read decompressed/imported streams with no size caps (only TXT had a 15 MB limit).
3. **Security — URL import scheme & size gaps:** `importUrl` accepted non-HTTP(S) schemes if malformed, did not set a Jsoup `maxBodySize`, and silently followed `https://` -> `http://` redirect downgrades.
4. **Unverified XXE safety:** Jsoup's `Parser.xmlParser()` does not expand external entities, but there was no regression test pinning that invariant.

## Security & Reliability Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Unbounded DOCX/EPUB zip reads | Added `readBoundedBytes` (8 KB chunks, `IllegalStateException` over cap); capped `parseDocx` at 64 MiB and `parseEpub` at 64 MiB/entry + 256 MiB cumulative | `BookReaderStore.kt:80-110, :613-645` |
| Unbounded SAF file copy (`importUri`) | Replaced `input.copyTo(out)` with `copyBounded(..., MAX_IMPORT_FILE_BYTES = 200 MiB)` (existing 15 MB TXT cap & `finally { tmp.delete() }` preserved) | `BookReaderStore.kt:112-123, :383` |
| URL import scheme, body size & HTTPS downgrade | Added `normalizeImportUrl()` (prepends `https://` to bare domains, rejects `file://`/`ftp://`/`javascript:`/`content://`/blank), set Jsoup `.maxBodySize(15 MiB)`, and refused `https://` -> `http://` redirect downgrades | `BookReaderStore.kt:328-360` |
| Unpinned XXE defence | Added DOCX & EPUB XXE regression tests verifying external `SYSTEM` entities are never expanded | `BookReaderStoreHardeningTest.kt` |

## What Is Left (Low-Risk / Follow-Ups)
- **`BookReaderActivity.kt` monolith (2,592 LOC) & main-thread library/progress I/O:** Deferred to avoid risky UI churn in this hardening pass.
- **`KokoroTts.release()` on library exit & cancellable download flag:** Deferred to a dedicated TTS/Reader lifecycle polish slice.
- **Note:** Job 7c's Builder accidentally ran `git push -u origin fix/open-read-hardening` (feature branch only; `jrod-86/O-Board` and `apk` were NOT pushed). You can delete the remote feature branch if you want.

## Lessons for Jarrod
1. **Your Open Read security foundation was already strong:** No WebView, `FLAG_IMMUTABLE` on all `ReaderPlaybackService` PendingIntents, `exported="false"`, isolated `:tts` process, and in-memory zip reads (making zip-slip impossible by construction).
2. **Pin security properties of libraries with a regression test:** Jsoup 1.21.2 doesn't expand XML external entities by default, and now `BookReaderStoreHardeningTest` will scream immediately if a future dependency upgrade ever changes that.
3. **Make internal cap parameters default-valued:** Passing `maxEntryBytes: Long = MAX_DOCX_ENTRY_BYTES` lets unit tests verify zip-bomb rejection in milliseconds with 1 KB payloads instead of allocating 64+ MiB in RAM.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted `internal fun withEllipsis(text: String, maxLen: Int): String` in `app/src/main/java/helium314/keyboard/tts/BookReaderStore.kt`, deduplicating the ellipsis-at-max-length check shared by bookmark snippet generation (80 chars) and pasted-text auto-title generation (48 chars) while preserving each caller's own `trim`/`take` order and `"Pasted text"` fallback. Added 1 unit test (`withEllipsisAppendsEllipsisOnlyAtExactMaxLen`) in `BookReaderStoreTest.kt`; all 30/30 Open Read tests passed before and after.
- **Lessons for Jarrod:**
  1. **Respect subtle call-site differences:** One call site trimmed before taking 80 chars and the other took 48 chars before trimming; keeping the helper focused on the shared ellipsis check preserved exact behaviour in both places.
  2. **Document boundary rules with a test:** A tiny unit test now pins that `"…"` is added only when text hits the exact limit (not one character below), so future edits can't silently shift it.
