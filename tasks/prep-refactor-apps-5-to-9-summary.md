# Part 2 Refactor Prep — Apps 5 to 9 (Round 4 order)

Read-only planning job. No source edited, no Gradle run. One focused, zero-behaviour-change job per app; all line numbers verified by reading the current files (stale inventory LOC corrected by direct reads). Risk = low for all.

## App 5 — TTS & DJ Announcer: one shared sha256-hex helper
Files: `tts/KokoroTts.kt` (233 lines), `tts/ZonosTts.kt` (281), `tts/VoiceClone.kt` (312).
- All three model downloaders end with the byte-identical expression `digest.digest().joinToString("") { "%02x".format(it) }` at KokoroTts.kt:145, ZonosTts.kt:117, VoiceClone.kt:118.
- KokoroTts.kt already hosts the App 5 shared helpers `checkedHttpsRedirect` :19-25 and `checkNotOversized` :28-30 — the natural home.
- Job: add `internal fun sha256Hex(digest: MessageDigest): String = digest.digest().joinToString("") { "%02x".format(it) }` next to them; replace the three expressions with `sha256Hex(digest)`. Same digest bytes, same hex casing, same rename logic — zero behaviour change.
Guard tests: `TtsHardeningTest` (checkedHttpsRedirect :22-93, checkNotOversized :102/:109), `TtsUnitTest` (kokoroTablesAreConsistent :301, zonosTablesAreConsistent :319), `VoiceHardeningTest`.
Risk: low.

## App 6 — Stickers, GIFs & Image Maker: one atomic-write helper in MediaSender
File: `media/Media.kt` (535 lines).
- `MediaSender.sendPackSticker` :213-214 and `MediaSender.prefetchAlts` :247-248 duplicate the temp-write-rename: `parentFile?.mkdirs()`; `File(alt.path + <suffix>)`; `writeBytes(bytes)`; `renameTo(alt)` — only the temp suffix differs (`".part" + Thread.currentThread().id` vs `".pre"`).
- Job: extract `private fun writeAtomically(dest: File, bytes: ByteArray, suffix: String)` in Media.kt; pass the existing distinct suffixes so temp filenames stay byte-for-byte identical.
Guard tests: suite-level only — `MediaUnitTest` (importZips* :124-197, safeName* :199/:206, chunkCountBoundaries :217), `MediaHardeningTest` (:26-123), `StickerSharePolicyTest`. `sendPackSticker`/`prefetchAlts` need an InputMethodService so they are not directly unit-tested; keep the helper pure File I/O.
Risk: low.

## App 7 — Open Read: one ellipsis-truncation helper
File: `tts/BookReaderStore.kt` (735 lines).
- The same ellipsis idiom appears twice: bookmark snippet at :162 (`text.trim().take(80)` + `"…"` iff length == 80) and pasted-text auto-title at :464 (`take(48)?.trim()` + `"…"` iff length == 48).
- Job: `private fun withEllipsis(s: String, max: Int): String = if (s.length == max) "$s…" else s`; call sites become `withEllipsis(text.trim().take(80), 80)` and `withEllipsis(it, 48)` — trim/take order and fallbacks (`"Pasted text"`) untouched.
Guard tests: `BookReaderStoreTest.bookmarkToggleSortAndDelete` :446, `fromPastedTextGeneratesAutoTitle` :395; `BookReaderStoreHardeningTest` guards the file's bounded readers.
Risk: low.

## App 8 — Chat & Offline AI: one shared sha256-hex helper across the latin package
Files: `latin/PaddleOcr.kt` (229 lines), `latin/ScanTextActivity.kt` (567), `latin/WritingTools.kt` (691).
- Byte-identical `digest.digest().joinToString("") { "%02x".format(it) }` at PaddleOcr.kt:213 (model download verify), ScanTextActivity.kt:249 (bestDataPath), WritingTools.kt:336 (verified).
- PaddleOcr.kt:219-225 already hosts `internal resolveHttpsRedirect`, shared by all three files — the latin package is the natural home.
- Job: one top-level `internal fun sha256Hex(digest: MessageDigest): String` in the latin package; replace all three expressions. Zero behaviour change.
Guard tests: `ChatAiUnitTest.verified*` :202/:214/:227 (guard WritingTools.verified end-to-end incl. mismatch-delete), `ChatAiHardeningTest` (PaddleOcr.resolveHttpsRedirect :63-92, unzip caps :37-52).
Risk: low.

## App 9 — Open Waves: unify Podcasts/Audiobooks text helpers
Files: `music/Podcasts.kt`, `music/Audiobooks.kt` (both already wrap Job 9c's shared `WavesHttp`).
- Byte-identical private duplicates: `stripHtml` (Podcasts :399-402 / Audiobooks :364-367), `parseDurationMs` (Podcasts :411-421 / Audiobooks :369-379), `NET_AGENT` const (Podcasts :423 / Audiobooks :381), and `formatPodTime` :449-454 / `formatBookTime` :392-397 (identical bodies, different names only).
- Job: move the four into one shared internal helper (candidate home: `music/WavesHttp.kt`, which already owns Job 9c's shared HTTP code); bodies move verbatim, call sites switch over or keep thin private wrappers. Zero behaviour change.
Guard tests: `OpenWavesHardeningTest` (WavesHttp resolveRedirect :42-79, normalizeUrl :86-112, readBounded :119-140, httpGetText end-to-end :255-292) and `OpenWavesUnitTest` cover the suite; the four helpers are private with no direct tests — optionally make them internal and add direct assertions as part of the job.
Risk: low.

## Rejected (checked, no strong target)
- `music/Extras311d.kt` DJ Announcer (1358 lines): monolith; audit findings stale (:558 now logs length + timing, not the spoken sentence).
- `music/MusicService.kt` `onCreate()` :70-199: ~130 lines but built from local closures (buildDeck/count/applyTracks) — split is medium risk; save()/restore() :242-287 already clean.
- `media/StickerStoreActivity.kt` `StoreScreen` composable :209-518: duplicated install-click bodies :490-507 but UI-only and untestable without Compose UI tests.
- `media/WhatsAppStickerProvider.kt` `stageChunk` :189-261 (73 lines): below split threshold; zip read at :213 is unbounded but extraction must preserve that exactly — fallback only.
- `music/SongFixer.kt` `get()` :123-144: own raw HttpURLConnection + MusicBrainz 503 retry loop is deliberate.
- `music/Extras311b.kt` `Scrobble.flush` :403-418: POST, WavesHttp is GET-oriented.
- `convert/Readers.kt` `RtfReader.read` :703-847: only >100-line function but a closure-heavy tokenizer loop with no direct unit tests; shared helpers (unzip/resolvePath/xml/decodeText/tidy) already extracted.
- `music/Extras311b.kt` BackupSettings dead `if (i != null) Unit` :352-355: noted, but Extras311b has no direct unit tests.