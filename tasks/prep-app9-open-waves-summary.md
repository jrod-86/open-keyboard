# App 9 (Open Waves) — Job 9b test plan & Job 9c hardening draft

Read-only prep from `docs/quality/open-waves-map.md` + targeted source verification. No source files touched, no Gradle run.

## 1. Job 9b — Safety-net unit tests

### Pure-JVM testable surfaces (verified)
| Surface | File:lines | Status |
|---|---|---|
| `Lyrics.parse`, `Lyrics.lineAt`, `Lyrics.synced` | Lyrics.kt:68, :52, :49 | public, no change needed |
| `LyricLine.sungChars` | Lyrics.kt:24 | public |
| `PlaylistImport.parse` / `PlaylistImport.resolve` | Playlists.kt:125 / :403 | public |
| `csvRows`, `cleanPath`, `unescape` (private) | Playlists.kt:223, :310, :306 | reachable via `parse` — only make `internal` if direct tests preferred |
| `Leveler.target`, `Leveler.gainFor`, `Leveler.db`, `Leveler.levels` | Leveler.kt:40, :106, :71, :33 | public |
| `TagWriter.imageSize` | TagWriter.kt:54 | already `internal` |
| `SongFixer.cleanTitle`, `SongFixer.exact` | SongFixer.kt:236, :218 | already `internal` |
| `Match.confident` (score/length gate) | SongFixer.kt:25 | public |
| `ShuffleBag.keyFor` | ShuffleBag.kt:31 | public + pure (only ctx-free part; `buildOrder`/`markPlayed` need Context → Robolectric or skip) |
| `Popularity.peaksIn`, `Chromaprint.raw/toMono/encode`, `StemDsp.separateWith`, `Fft` | as covered | covered — extend, don't duplicate |

### Existing tests (do NOT duplicate)
`PlaylistImportTest` (m3u, itunesText, csvSpotify, itunesXml, xspfAndPls, lrc) · `LoudnessTest` (sine, gain) · `ChromaprintTest` (2 fixtures) · `PopularityTest` (2 wikitext styles) · `StemsTest` (separateWith + Fft) · `TagWriterTest` (write only; silently skips without `TAG_SAMPLES` env var, TagWriterTest.kt:14).

### 15–18 concrete test cases (new)
1. LRC `[offset:+N]`/`[offset:-N]` shifts all times; negative result clamps to 0.
2. LRC with only 1 time tag falls back to plain lyrics (unsynced).
3. Enhanced-LRC word marks shift correctly on a repeated `[00:10][01:30]` line.
4. `Lyrics.lineAt` boundary: +250 ms window, `-1` before first line.
5. `LyricLine.sungChars` monotonic and saturating, with and without word marks.
6. CSV quoted field containing embedded comma, newline and `""` escapes parses to one field (`csvRows`).
7. CSV header matched via `contains` fallback (partial header names).
8. WPL/ZPL `<media src="..">` extraction incl. percent-encoded paths.
9. `cleanPath`: backslashes normalised, `../` traversal stripped, leading separators removed.
10. iTunes text export: tab-separated header column mapping (name/artist/duration columns).
11. `Leveler.target()` at CUSTOM clamp boundaries (−24f / −8f) and non-custom levels.
12. `Leveler.db("-3,5 dB")` → −3.5f; garbage → null; uppercase `DB` suffix handled.
13. `Leveler.gainFor(null)` → 0f (already asserted; keep as regression).
14. `TagWriter.imageSize`: PNG IHDR (16/18, 20/22 big-endian) → correct W×H.
15. `TagWriter.imageSize`: JPEG SOF0/C0 marker → correct W×H.
16. `TagWriter.imageSize`: JPEG with 0xFF padding / stall markers skipped; truncated file → 500×500 fallback.
17. `SongFixer.cleanTitle` strips `(Remix)`, `[Live]`, "ft. X", "radio edit", collapses whitespace; no-op control.
18. `SongFixer.exact` Lucene-escapes `"`, `:`, `+`; `Match.confident` respects score ≥ 90 and ±6 s length gate.

Bonus (cheap): `ShuffleBag.keyFor` order-independence and differs across id sets.

## 2. Job 9c — Security & reliability hardening

### Highest-risk findings (exact file:line)
1. **Shared network helper (proposed)** — `openFollowRedirects` + `httpGet` are byte-identical in `Podcasts.kt:424-449` and `Audiobooks.kt:382-407`. Introduce one small helper (e.g. `object WavesHttp` in the music package) that (a) validates each redirect `Location` resolves to `http`/`https` — currently `url = URL(url, loc)` with no scheme check at `Podcasts.kt:438`, `Audiobooks.kt:396`, `SongFixer.kt:206` (thumb), `SongFixer.kt:295` (fetchCover) — and (b) bounds total response bytes (`conn.inputStream` read with a cap, e.g. 10 MB) instead of unbounded `readText()`. Route the two manual redirect loops in `SongFixer.kt:198-210` / `:286-299` through it too. This is the whole fix for map findings #1 and #2 in one place — keeps the diff tight.
2. **Response-size caps / unbounded reads** — `Extras311b.kt:234-238` (backup zip: every entry `z.readBytes()` into a HashMap, no entry-count or per-entry cap; only guard is `!e.name.contains("..")`); `Playlists.kt:109-110` (`readFile` slurps whole file before `decode`); `Podcasts.kt:382-396`, `SongFixer.kt:136,205`. Add a cap constant shared with the helper above.
3. **XXE feature settings swallowed** — `Playlists.kt:299-302`: `setFeature` calls wrapped in `runCatching`, so a device rejecting them silently keeps defaults. Real defence is `resolveEntity` → empty InputSource at `Playlists.kt:277`; keep it, and log/ignore deliberately rather than blanket `runCatching`.
4. **`MusicService` exported without permission** — `AndroidManifest.xml:233-244`. Any app can bind it. Add a signature-level custom permission or restrict.
5. **`usesCleartextTraffic=true` app-wide** — `AndroidManifest.xml:40`. Only needed for local dev; consider narrowing.
6. **`OpenWavesIconWidget` runs in main IME process** — `AndroidManifest.xml:370-378`, `SystemBroadcastReceiver.java:61,66`, `MusicActivity.kt:412`. Rule-2 risk (keep heavy work out of IME) but fix = process move → DEFER (below).
7. **`TagWriterTest` silent skip** — `TagWriterTest.kt:14`: `?: return` when `TAG_SAMPLES` missing; test reports pass while doing nothing. Make CI set the env var or fail explicitly.

### Risky refactors to DEFER
- Splitting >1,000 LOC monoliths: `MusicActivity.kt` (1,403), `Extras311d.kt` (1,400), `MusicExtras.kt` (1,288), `WavesUi.kt` (1,271) — big mechanical diff, low security value.
- Moving the widget into its own process (fixes finding 6 but touches manifest + receiver + IPC).
- Unifying the three User-Agent schemes (`OpenWaves/1.0 …` vs `OpenKeyboard-Music/1.0` vs `SongFixer.AGENT`, SongFixer.kt:34) app-wide — cosmetic; can fold into the WavesHttp helper opportunistically.
- Introducing OkHttp — overkill for 17 `HttpURLConnection` call sites; the helper is enough.