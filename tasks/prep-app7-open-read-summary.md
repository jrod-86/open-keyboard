# App 7 (Open Read) — Light Prep Summary: Job 7b test plan & Job 7c hardening drafts

Read-only investigation. Sources: `docs/quality/open-read-map.md`, `tts/BookReaderStore.kt` (615 L),
`tts/ReaderPlaybackService.kt` (265 L), `convert/Readers.kt` (cap model). No source files modified, no Gradle run.

---

## Section 1 — Job 7b: Safety-net unit tests (`BookReaderStoreTest.kt`)

### Testable surfaces in `BookReaderStore.kt`

| Surface | Line | Visibility today | Test approach |
|---|---|---|---|
| `textToParagraphs(raw, dropPageNumbers)` | 442 | **public** | Pure JVM, no changes needed |
| `splitLongParagraphs` (380-char cap) | 510 | private → **internal** | Pure JVM |
| `stripRtf` | 421 | private → **internal** | Pure JVM |
| `decodeTextFile` (BOM/encoding) | 399 | private → **internal** | Temp `File` inputs |
| `looksBinary` | 413 | private → **internal** | Pure JVM |
| `parseDocx` (zip + Jsoup xml) | 532 | private → **internal** | Build minimal DOCX zip in-test (`ZipOutputStream`) |
| `parseEpub` (container/OPF/spine/fallback) | 546 | private → **internal** | Build minimal EPUB zip in-test |
| `htmlToParagraphs` / `extractJsoupParagraphs` | 595 / 597 | private → **internal** (only `htmlToParagraphs` strictly needed) | Pure JVM strings |
| `ReaderBook.minutesLeft()` / `sizeLabel()` | 57 / 68 | **public** | Pure JVM data class |
| `addBook`/`list`/`loadChapters`/`rename`/`updateProgress`/`delete` | 189–250 | **public** | Robolectric (`@RunWith(RobolectricTestRunner)`, `robolectric.properties` sdk=36; dep at `app/build.gradle.kts:183`) — `ctx.filesDir` is a real temp dir |
| `bookmarks`/`toggleBookmark`/`deleteBookmark` | 84–124 | **public** | Robolectric |
| `fromPastedText` | 354 | **public** | Robolectric |
| `importUrl` | 275 | public | Network-bound; only testable if scheme-normalisation (line 276) is extracted to an internal helper — optional refactor |
| `importUri` / `parsePdf` / `renderPdfThumb` | 288 / 363 / 254 | public/private | Needs ContentResolver + `PdfRenderer` — skip in JVM tests (Robolectric can't render PDFs reliably) |

Minimal visibility changes: 7× `private → internal` (lines 399, 413, 421, 510, 532, 546, 595).
Everything else is already public. `object BookReaderStore` itself needs no change.

### Concrete unit test cases (18)

1. `textToParagraphs` dehyphenates wrap-split words: `"some-\nthing" → "something"`.
2. `textToParagraphs` drops lone page numbers (`"14"`, `"- 14 -"`) when `dropPageNumbers=true`; keeps them when false.
3. `textToParagraphs` merges hard-wrapped mid-sentence lines into one paragraph; splits on blank lines, sentence-end+short-line, bullets (`•`, `- `) and `Chapter/Part/Section` headings.
4. `textToParagraphs` strips markdown (`**b**`, `__u__`, leading `#`), collapses dot-leaders (`". . . . ."→" — "`), removes control chars/soft hyphens/BOM/ligatures; empty input → empty list.
5. `splitLongParagraphs`: >380-char paragraph splits on sentence boundaries; every output ≤380 chars; short paragraphs pass through untouched; whitespace-only dropped.
6. `stripRtf`: `\par`/`\line`→paragraph breaks, `\tab`→space, `{\*\...}` groups removed, `\'e9`→é, `\u8217`/negative `\u`→char, control words and braces removed.
7. `decodeTextFile`: plain UTF-8, UTF-8 BOM, UTF-16LE BOM, UTF-16BE BOM all decode correctly.
8. `decodeTextFile`: bytes that yield `\uFFFD` under UTF-8 fall back to windows-1252 (e.g. 0x92 → ’).
9. `looksBinary`: >8% control chars in 1 KB sample → true; normal text → false; empty string → false.
10. `parseDocx`: minimal zip with `word/document.xml` (`<w:p>` paragraphs) → extracted text; missing entry → `IllegalStateException("Not a valid DOCX file")`.
11. `parseEpub`: minimal zip (container.xml + OPF + xhtml) → title/author from `dc|title`/`dc|creator`, one chapter per spine item, heading from `h1–h3`/title; URL-encoded href decoded via `URLDecoder` (line 568).
12. `parseEpub`: no container.xml → falls back to first `.opf` entry (line 554); OPF with no spine & no xhtml entries → `"Not a valid EPUB book"` / `"Missing EPUB spine"` errors.
13. `htmlToParagraphs`: removes script/style/nav/head/noscript/svg; selects `p/h1-6/li/blockquote`; container elements wrapping >1 block skipped; no block elements → `wholeText` fallback.
14. `addBook` → `loadChapters` round-trip; blank paragraphs filtered, empty chapters dropped; all-blank chapters throw the OCR `IllegalStateException`; `totalWords`/`sizeBytes` correct.
15. `fromPastedText`: blank title → auto-title from first paragraph trimmed to 48 chars + `"…"`.
16. Library ops: `list` sorted by `updatedAt` desc; `rename` updates title (blank rename ignored); `updateProgress` updates ch/para + timestamp; `delete` removes content/thumb/bookmarks files and the index entry.
17. Bookmarks: `toggleBookmark` adds (true) then removes (false) at same position; snippet capped at 80 chars + `"…"`; `bookmarks` sorted by (chapter, paragraph); `deleteBookmark` removes.
18. `ReaderBook`: `minutesLeft()` ≥1 at end-of-book, 0 when `totalWords=0`; `sizeLabel()` thresholds B/KB/MB correct.

Note: tests 10–12 build zips with `java.util.zip.ZipOutputStream` — no Android dependency, could even run without Robolectric if the parsers stay `internal` top-level-accessible.

---

## Section 2 — Job 7c: Security & reliability hardening drafts

### Top findings (exact `file:line`), from `docs/quality/open-read-map.md` §10 + code re-verified

1. **Zip-bomb: no decompressed-size caps (GAP #2, medium)** — highest priority.
   - `tts/BookReaderStore.kt:548–551` — EPUB `readStr` reads each entry fully into a `String`, no cap.
   - `tts/BookReaderStore.kt:533–536` — DOCX `word/document.xml` read fully, no cap.
   - `tts/BookReaderStore.kt:299–301` — SAF stream copied to cache with no total-size limit (only TXT gets a 15 MB cap at line 342).
   - Model to copy: `convert/Readers.kt:33–52` `unzip()` — per-entry `readBytes` with a running total, 600 MB cap, friendly error.
   - Draft fix: in `readStr`/`parseDocx`, stream-read with a counter; throw `IllegalStateException` at per-entry cap (suggest 64 MB) and total cap (suggest 300 MB for books). Optionally cap the SAF copy at line 299–301 too.
   - Caller impact: errors surface via the existing `runCatching`+Toast import path (`BookReaderActivity.kt:929–936`) — no new UI needed. Temp file cleanup already handled (`finally tmp.delete()`, line 350).

2. **URL import: cleartext accepted, no response size limit (finding #15)** — `tts/BookReaderStore.kt:275–284`.
   Scheme-less URLs forced to `https://` (276) but explicit `http://` accepted; app-wide `usesCleartextTraffic="true"` (manifest:40). Redirects may downgrade https→http (flagged in `docs/quality/tts-map.md`). `Jsoup.connect(...).timeout(20_000)` (279) bounds time but **not body size** — a huge page buffers fully in RAM.
   Draft: reject non-http(s) schemes; check `Content-Length`/streamed byte count against a cap (e.g. 15 MB, matching TXT); note SSRF risk is low (user-typed URL, `BookReaderActivity` `exported="false"`).

3. **XXE — PASS, unverified (finding #3)** — `BookReaderStore.kt:537, 559` use Jsoup `Parser.xmlParser()` which does not expand external entities (jsoup 1.21.2, `app/build.gradle.kts:153–154`). Hardening = add regression test: DOCX/OPF containing `<!ENTITY xxe SYSTEM "file:///etc/passwd">` must not leak the path into output. `container.xml` is regex-parsed (553) — no XXE but brittle full-path match; leave as-is, note it.

4. **Path traversal — PASS (finding #1)** — zip entries never touch disk (`readStr` 548–551, DOCX 533–536), so zip-slip is impossible by construction. Book IDs in filenames (`contentFile` 80, `thumbFile` 81, `bookmarksFile` 82) come from `currentTimeMillis+random` (line 200), not user input — safe. If IDs ever become external input, sanitise before `File(dir, "book_$id.json")`.

5. **PDF text unbounded in RAM (finding #5 caveat)** — `BookReaderStore.kt:380–391` accumulates the whole book's paragraphs; `MemoryUsageSetting.setupTempFileOnly()` (368) bounds PDFBox buffers only. Optional: cap `allParas` total chars (e.g. 5 M) with a friendly error.

6. **Model download not cancellable + unvalidated redirects (finding #16)** — `KokoroTts.kt:101–106` (≤6 redirect hops, no scheme check on targets); cancel callback hard-coded `{ false }` at `BookReaderActivity.kt:1611–1624` for the ~114 MB download. Out of `BookReaderStore` scope but listed in the Open Read map — flag for the TTS hardening slice.

7. **Engine never released (finding #12 GAP)** — `ReaderSpeaker.stop()` (`BookReaderActivity.kt:271–286`) never calls `KokoroTts.release()` (`KokoroTts.kt:206–212`); both ONNX slot engines stay resident in `:tts`. Acceptable while slots are shared; document or release on library-screen exit.

### `ReaderPlaybackService.kt` skim (security/lifecycle) — mostly PASS

- PendingIntent flags `FLAG_UPDATE_CURRENT or FLAG_IMMUTABLE` on all intents — line 173. PASS.
- All `onStartCommand` actions return `START_NOT_STICKY` (55–92); `start()` wrapped in `runCatching` (242–257). PASS.
- Wake lock: partial, non-ref-counted, 6-hour timeout, released in `onDestroy` (138–147, 96–101). PASS-ish.
- Static `@Volatile` callbacks (237–240) work only because Activity+Service share `:tts` — fragile if processes ever split; flag as design note.
- Lock-screen book text exposure `VISIBILITY_PUBLIC` (205–209) — by design (finding #19).
- Album art decoded with no `inSampleSize` (216–221) — minor, covers are pre-capped.

### Edge cases / affected callers

- Any new cap must throw `IllegalStateException` (not a custom exception) so existing import Toast paths show it.
- Robolectric storage tests need a fresh `filesDir` per test (Robolectric provides one per test instance) — no cross-test pollution expected.
- `parseEpub`/`parseDocx` tests must not depend on `Context` — they already don't (File-only), good.
- `importUrl`/`importUri`/`parsePdf` stay out of scope for JVM tests (network/ContentResolver/PdfRenderer).
- Do NOT touch `BookReaderActivity.kt` monolith in the same slice as visibility changes — keep diffs tight and revert-safe.