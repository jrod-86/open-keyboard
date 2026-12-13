# Open Waves — Architectural & Security/Privacy Map (audit-open-waves)

- **Date:** 2026-12-13 · **Branch:** `chore/audit-open-waves` · **Base:** `70003f2`
- **Method:** read-only source audit. Every finding cites `file:line` verified against this tree. No code changed, no build run.
- **Scope:** `app/src/main/java/helium314/keyboard/music/` (54 files, 20,961 LOC total), the `:music` declarations in `app/src/main/AndroidManifest.xml`, `app/build.gradle.kts` music dependencies, and the six existing tests in `app/src/test/java/helium314/keyboard/music/`.

---

## 0. Executive summary

Open Waves is a local-first music player. The library is **MediaStore-only** (`MusicLibrary.kt:20-41` — the `Song` data class and `Library.load` never touch the network), playback is fully local ExoPlayer (`MusicService.kt:44-161`), and every outbound call is a **user-initiated, on-demand lookup** against a handful of open APIs (MusicBrainz, Cover Art Archive, AcoustID, ListenBrainz, Wikipedia/Libristats, LRCLIB, radio-browser, iTunes/LibriVox, Hugging Face model downloads). No OkHttp, no WebView, no Firebase; all networking is plain `java.net.HttpURLConnection` (17 `openConnection` call sites across 12 files).

Privacy posture is **good**: the ListenBrainz token is the only secret and it lives in plaintext `SharedPreferences` (`Extras311b.kt:350`); song metadata is logged to logcat (`MusicService.kt:132,138`) but no token, lyrics or search text is logged. XXE is hardened in the only XML parser used for imports (`Playlists.kt:277,300-301`). Path traversal in backup restore is guarded (`Extras311b.kt:237`) and playlist import paths never reach the filesystem (`Playlists.kt:373`). Every `PendingIntent` in the feature is `FLAG_IMMUTABLE` — zero `FLAG_MUTABLE`. All 54 files carry the SPDX `GPL-3.0-only` header.

Ranked findings (details in §10):

1. **No response-size caps anywhere** — JSON `readText()` (`SongFixer.kt:136`), cover-image `readBytes()` (`SongFixer.kt:205`, `Audiobooks.kt`), playlist import `readBytes()` (`Playlists.kt:109`), and every backup zip entry `z.readBytes()` (`Extras311b.kt:237`). A hostile/large response or zip entry is fully buffered in memory.
2. **Redirect `Location` scheme is never validated** in the five manual-redirect loops (`SongFixer.kt:206,295`, `Stems.kt:225`, `Podcasts.kt:438`, `Audiobooks.kt:396`), and two downloaders follow redirects by default with no scheme check (`Clap.kt:61-77`). Combined with app-wide `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`, needed for plain-HTTP radio streams) a redirect could downgrade HTTPS→HTTP silently.
3. **The entire backup zip is read into a `HashMap` in memory with no entry-count/size limit** (`Extras311b.kt:234-238`), and the backup contains the ListenBrainz token in plaintext (`Extras311b.kt:213-223`) — restoring on a new device carries the secret along.
4. **`MusicService` is `exported="true"` with no permission** (`AndroidManifest.xml:233-244`) — required for Android Auto / MediaBrowser integration, but any app can bind and browse the library metadata.
5. **Four monolith files >1,000 LOC** (`MusicActivity.kt` 1,403, `Extras311d.kt` 1,400, `MusicExtras.kt` 1,288, `WavesUi.kt` 1,271) and systematic duplication: byte-identical `openFollowRedirects`/`httpGet` in `Podcasts.kt:424-449` vs `Audiobooks.kt:382-407`, duplicated redirect loops in `SongFixer.kt:198-210` vs `286-299`, three inconsistent User-Agent schemes, ~20 files each re-implementing `getSharedPreferences("music")`.
6. **`OpenWavesIconWidget` runs in the main IME process** (`AndroidManifest.xml:370-378` — no `android:process`; called from `latin/SystemBroadcastReceiver.java:61,66`), so widget refresh work touches the typing process.
7. **Test coverage is thin**: 246 LOC across six files; `TagWriterTest` silently skips unless `TAG_SAMPLES` env var is set (`TagWriterTest.kt:13`); no tests for backup/restore, XXE/huge imports, Scrobble gating, or the redirect loops (§9).

---

## 1. File inventory (`app/src/main/java/helium314/keyboard/music/`)

All 54 files start with `// SPDX-License-Identifier: GPL-3.0-only` (verified: 0 files missing). LOC = total lines (non-blank in parentheses).

| File | LOC | Purpose (one line) |
|---|---|---|
| `AcoustId.kt` | 131 (122) | AcoustID sound-match lookup via Chromaprint fingerprints (POST to api.acoustid.org). |
| `ArtistTags.kt` | 71 (65) | MusicBrainz artist-genre lookups feeding the mood scan. |
| `Audiobooks.kt` | 715 (670) | LibriVox audiobook store, RSS browsing, episode download + player UI. |
| `Beats.kt` | 266 (251) | Beat/tempo map for the waveform view. |
| `Chromaprint.kt` | 284 (266) | Fingerprint generator (Kotlin port of libchromaprint, LGPL-2.1 noted in header line 2). |
| `Clap.kt` | 266 (251) | CLAP audio-embedding model download (SHA-256 verified) + score caching. |
| `ClapMel.java` | 69 (64) | Log-mel spectrogram helper for the CLAP model input. |
| `CoverBorders.kt` | 315 (301) | Animated cover-art border effects. |
| `Crossfader.kt` | 162 (153) | Dual-deck crossfade blending between two ExoPlayers. |
| `Discover.kt` | 289 (275) | "Support the artist" links + ListenBrainz/MusicBrainz discover feed. |
| `DjScriptBank.kt` | 670 (653) | Zero-repeat instant-mode DJ script bank (text fed to TTS). |
| `Equaliser.kt` | 443 (418) | 10-band Eq UI + `EqProcessor` (`BaseAudioProcessor`, `Equaliser.kt:208`). |
| `Extras311.kt` | 391 (371) | SmartLists (`:88`) + Playback settings (`:298`). |
| `Extras311b.kt` | 426 (411) | History (`:73`), YearStats (`:84`), **Backup** (`:201`), **Scrobble** (`:348`). |
| `Extras311c.kt` | 293 (272) | PlayerWidget (`:68`), CarLibrary (`:159`), CarModePage (`:253`). |
| `Extras311d.kt` | **1,400** (1,358) | TagEdit (`:73`), LyricsEdit (`:180`), DJ Announcer (`:279`). **Monolith.** |
| `FileFixer.kt` | 58 (53) | Writes fixed tags back into files via MediaStore write requests. |
| `FloatingPlayer.kt` | 499 (470) | Floating overlay player window (SYSTEM_ALERT_WINDOW). |
| `InternetRadio.kt` | 432 (408) | radio-browser.info station directory + favourites. |
| `Leveler.kt` | 222 (203) | K-weighted LUFS loudness measurement + gain leveling. |
| `Lyrics.kt` | 209 (195) | LRCLIB online search/fetch + LRC parse/cache sidecar. |
| `Moods.kt` | 731 (697) | Mood measurement engine (CLAP embeddings → mood scores). |
| `MoodScan.kt` | 221 (205) | `MoodScanService` foreground service for background mood scans. |
| `MoodsUi.kt` | 393 (381) | Mood tab UI (model download button, scan controls). |
| `MusicActivity.kt` | **1,403** (1,344) | Main activity (`:151`), `OpenWavesIconWidget` (`:412`), Favourites (`:453`), shared UI helpers (`:659-1157`). **Monolith.** |
| `MusicExtras.kt` | **1,288** (1,242) | `MusicSettings` (`:89`), SettingsPage (`:301`), FixerPage (`:605`). **Monolith.** |
| `MusicIcons.kt` | 79 (75) | Material icon constants. |
| `MusicLibrary.kt` | 323 (295) | `Song` data class (`:20-39`) + MediaStore-backed `Library`. Local only. |
| `MusicService.kt` | 288 (277) | `MediaLibraryService` (`:44`) — dual ExoPlayer decks, session, timers. |
| `NotMusic.kt` | 162 (151) | "Not music" hide-list rules. |
| `NotMusicMark.java` | 94 (87) | Marks files as not-music. |
| `PlayingRow.kt` | 60 (57) | Bass-pulse cover animation for the now-playing row. |
| `PlaylistPages.kt` | 581 (565) | Playlist browsing/editing UI pages. |
| `Playlists.kt` | 417 (382) | Playlist store (`filesDir/music/playlists.json`) + `PlaylistImport` (`:105`). |
| `Podcasts.kt` | 754 (706) | `PodcastStore` (`:104`), iTunes search, RSS feeds, offline episode downloads. |
| `Popularity.kt` | 292 (269) | Popularity lookup: MusicBrainz recordings, ListenBrainz, Wikipedia chart peaks. |
| `PopularityScan.kt` | 183 (167) | `PopScanService` foreground service for bulk popularity scans. |
| `PopularityUi.kt` | 350 (342) | Popular tab UI (scan start button at `:227`). |
| `Radio.kt` | 119 (109) | "Radio" from a song — similar-song seeding. |
| `RingtoneCutter.kt` | 512 (496) | `RingtoneMaker` (`:96`) — trim/crossfade/export ringtones. |
| `SessionLook.kt` | 103 (94) | `CoverBitmapLoader` (`:33`) for the system pop-up player + shuffle/repeat buttons. |
| `ShuffleBag.kt` | 163 (144) | No-repeat shuffle bag queue. |
| `SongActions.kt` | 117 (107) | Per-song play stats (counts, last-played). |
| `SongFixer.kt` | 335 (306) | MusicBrainz "Fix song info" engine: search, match, apply, cover fetch. |
| `Stems.kt` | 681 (642) | Spleeter 4-stem separation (ONNX model download + DSP split). |
| `StemsUi.kt` | 242 (237) | Stems tab UI. |
| `TagWriter.kt` | 68 (64) | jaudiotagger tag/artwork writes for FLAC/OGG/MP3/M4A. |
| `TimelineStyles.kt` | 506 (481) | Waveform/timeline styling. |
| `WavesFx2.kt` | 321 (311) | Extra audio effects. |
| `WavesLogo.kt` | 260 (252) | Animated logo drawing. |
| `WavesStudio.kt` | 333 (319) | Studio tab (recording/mixing helpers). |
| `WavesThemes.kt` | 380 (368) | Theme palettes. |
| `WavesUi.kt` | **1,271** (1,226) | Tab host (`allTabs` at `:119`) + remaining tabs. **Monolith.** |

**Monoliths (>1,000 LOC):** `MusicActivity.kt` 1,403 · `Extras311d.kt` 1,400 · `MusicExtras.kt` 1,288 · `WavesUi.kt` 1,271. Largest cluster of concerns: `MusicActivity.kt` mixes the activity, a second `AppWidgetProvider`, favourites, and ~500 lines of shared UI helpers (`MusicActivity.kt:659-1157`).

---

## 2. Entry points & manifest map (`:music` declarations)

`AndroidManifest.xml` header SPDX `Apache-2.0 AND GPL-3.0-only` (lines 1-6).

| Component | Manifest | Process | Exported | Notes |
|---|---|---|---|---|
| `MusicActivity` | `:200-212` | `:music` | **true** | `singleTask`, taskAffinity `io.github.jrod86.openkeyboard.music`; launcher + `android.media.browse` intent filters. |
| `OpenWavesLauncher` (activity-alias) | `:213-223` | `:music` | true (alias) | `enabled="false"` by default; separate home-screen icon. |
| `MoodScanService` | `:225-228` | `:music`, `dataSync` | false | Foreground service, `FOREGROUND_SERVICE_DATA_SYNC` (`:29`). |
| `PopScanService` | `:229-232` | `:music`, `dataSync` | false | Same as above. |
| `MusicService` | `:233-244` | **`:mediaPlayback`** | **true, no permission** | Three intent filters: `androidx.media3.session.MediaSessionService`, `MediaLibraryService`, `android.media.browse.MediaBrowserService`. Required for Android Auto + system media controls. |
| `MediaButtonReceiver` | `:245-250` | `:music` | true | Standard Media3 receiver. |
| Car meta-data | `:252` | — | — | `com.google.android.gms.car.application` — Android Auto declaration. |
| `PlayerWidget` | `:358-369` | `:music` | true | `AppWidgetProvider` (`Extras311c.kt:68`). |
| `OpenWavesIconWidget` | `:370-378` | **none → main IME process** | true | Defined in `MusicActivity.kt:412`; refreshed from `latin/SystemBroadcastReceiver.java:61,66` — see §7.4. |

App-level flags: `usesCleartextTraffic="true"` (`:40`), `allowBackup="true"` (`:42`), `largeHeap`. Music-relevant permissions: `INTERNET`, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` + `FOREGR…BACK` (`:29`), `MANAGE_MEDIA` (`:24`), `READ_MEDIA_AUDIO`, `READ_EXTERNAL_STORAGE` (maxSdk 32), `SYSTEM_ALERT_WINDOW` (`:31`), `WAKE_LOCK`, `POST_NOTIFICATIONS`, `RECORD_AUDIO` (ringtone cutter/Studio), `WRITE_SETTINGS` (`:22`), `READ_CONTACTS` (`:33`, shared with IME), `RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `READ/WRITE_USER_DICTIONARY`.

**Process isolation verdict:** playback, scanning, widgets (except `OpenWavesIconWidget`), and all heavy DSP (ONNX CLAP/spleeter, chromaprint decode) run in `:music`/`:mediaPlayback`, never in the IME process — consistent with Jarrod's "keep typing fast" rule. The one leak is `OpenWavesIconWidget` (§7.4). `MusicService` in `:mediaPlayback` and the rest of `:music` are separate processes; they share state only through `SharedPreferences("music")` and `filesDir/music` (see §10.3 for the multi-process caveat).

---

## 3. Media3 lifecycle, threads & DSP map

- **Session:** `MusicService` extends `MediaLibraryService` (`MusicService.kt:44`), builds a `MediaLibrarySession` with `CarLibrary` callback (`MusicService.kt:157`, implemented `Extras311c.kt:196-230`: `onGetLibraryRoot :203`, paginated `onGetChildren :207`, `onGetItem :214`, `onSearch :219`, `onGetSearchResult :225`) and `CoverBitmapLoader` (`MusicService.kt:158`, `SessionLook.kt:33` — single-thread executor, `:36`). Session PendingIntents are `FLAG_IMMUTABLE` (`MusicService.kt:152-154`).
- **Threads:** `MusicService` uses one `Main` coroutine scope (`:51`) + main-looper `Handler` (`:52`); `saveTick` 60 s (`:53-56`); `sleepTick` 1 s drives `Scrobble.tick` (`:60`), `Announcer.tick` (`:61`), sleep timer (`:62-65`). `Scrobble.flush` runs on a bare `Thread { flush(ctx).start() }` (`Extras311b.kt:368`). AcoustID decodes audio off-main (`AcoustId.kt:44`). No shared-mutable-state hazards found beyond the cross-process prefs/files caveats.
- **Dual-deck playback:** `activeDeck`/`standbyDeck` ExoPlayers (`MusicService.kt:46-47`, built `:74-82`) with `handleAudioBecomingNoisy` and `WAKE_MODE_LOCAL`; crossfade in `Crossfader.kt`.
- **DSP chain (all in `:music`/`:mediaPlayback`):** `Equaliser.EqProcessor` (`Equaliser.kt:208`), `Leveler` LUFS (`Leveler.kt`), `Beats` tempo map (`Beats.kt`), `Chromaprint` fingerprinting (`Chromaprint.kt`, tested against libchromaprint 1.5.1), CLAP ONNX model (78 MB, `Clap.kt:36`), spleeter ONNX stems (`Stems.kt`), `RingtoneCutter` (`RingtoneCutter.kt:96`). ONNX runtime ships as a retargeted classes jar + sherpa-onnx `libonnxruntime.so` (`app/build.gradle.kts:131-133`); media3 1.8.0 (`:150-152`); jaudiotagger 3.0.1 LGPL-2.1 (`:157-158`).
- **Foreground services:** `MoodScanService` (`MoodScan.kt:65`, `startForegroundService` at `:51`, pause action `:55,188`) and `PopScanService` (`PopularityScan.kt:68`, start `:50`, pause `:54`) — both user-started from UI buttons (`PopularityUi.kt:227`, Moods tab), notification PendingIntents `FLAG_IMMUTABLE` (`MoodScan.kt:187-188`, `PopularityScan.kt:151-152`).

---

## 4. Network inventory — every outbound call

All 17 `openConnection` sites use `java.net.HttpURLConnection`. **Every call is user-initiated/opt-in**; the single auto-fire is the Fixer auto-lookup of the first row (`MusicExtras.kt:797`). "Cap" = response-size cap (none exist anywhere). Timeouts in ms.

| # | Call site | Host / purpose | Gating (opt-in) | Redirects | Timeouts | Cap | SHA-256 |
|---|---|---|---|---|---|---|---|
| 1 | `SongFixer.kt:123-144` (`get`) | musicbrainz.org — search/lookup/release-group | "Fix song info" taps (`MusicExtras.kt:749-776`) | default follow | 10 s/15 s (`:134`) | ✗ | — |
| 2 | `SongFixer.kt:192-216` (`thumb`) | archive.org cover-art front-250 | same | manual, **no scheme check** (`:201,206`) | 10 s/15 s (`:201`) | ✗ | — |
| 3 | `SongFixer.kt:277-310` (`fetchCover`) | archive.org front-500 | same | manual, **no scheme check** (`:289,295`) | 10 s/20 s (`:290`) | ✗ | — |
| 4 | `AcoustId.kt:42-75` | api.acoustid.org POST lookup | Fixer UI (`MusicExtras.kt:764-765,797,808,870,901,952-957`) | default | 10 s/20 s (`:57-59`) | ✗ | — |
| 5 | `Extras311b.kt:379-384` (Scrobble.flush) | api.listenbrainz.org submit-listens (≤100 listens) | `lb_on` pref + non-blank token (`Extras311b.kt:351`) | default | 8 s/10 s | ✗ | — |
| 6 | `Extras311b.kt:389-393` (Scrobble.check) | ListenBrainz validate-token | on token set (`:352`) | default | 8 s/10 s | ✗ | — |
| 7 | `Lyrics.kt:162-165` | lrclib.net search | "Find lyrics online" tap (`:155` comment) | default | 8 s/10 s | ✗ | — |
| 8 | `Lyrics.kt:189-197` | lrclib.net get | same | default | 8 s/10 s | ✗ | — |
| 9 | `Popularity.kt:147` | MusicBrainz recordings (via `SongFixer.get`) | Popular tab / PopScanService | default | (inherits #1) | ✗ | — |
| 10 | `Popularity.kt:200-216,218-223` | ListenBrainz popularity POST + ListenBrainz fresh | same; 3 retries with sleep | default | 10 s/20 s (`:205`) | ✗ | — |
| 11 | `Popularity.kt:231-232` | en.wikipedia.org api chart peaks | same | default | (getText 10 s/20 s `:218-223`) | ✗ | — |
| 12 | `Discover.kt:67-73,81,84` | MusicBrainz artist search + url-rels (Bandcamp/Ko-fi/Patreon/BuyMeACoffee links) | Discover tab (`:57` "no API keys, on-demand only") | default | 8 s/8 s | ✗ | — |
| 13 | `Discover.kt:163-169,176,187` | ListenBrainz fresh-releases + MusicBrainz release-group by tag | Discover feed tap | default | 10 s/10 s | ✗ | — |
| 14 | `InternetRadio.kt:185-197` (ping) / `:199-238` (fetch) | de1/at1/nl1.api.radio-browser.info; then the stream itself (`url_resolved`, often **plain HTTP**) | Radio tab; custom URL field (`:415`) | default / ExoPlayer | 9 s/12 s (`:203-204`) | ✗ | — |
| 15 | `Podcasts.kt:235,258,281,301` + `:424-444` | iTunes search/lookup + podcast RSS | Podcasts tab | manual max 6, **no scheme check** (`:434,438`); artwork 8 s/10 s (`:382-396`) | 10 s/15 s (`:446-449`) | ✗ | — |
| 16 | `Podcasts.kt:191-228` | episode audio download | user tap | `openFollowRedirects` (`:197`) | 15 s/30 s | ✗ | — |
| 17 | `Audiobooks.kt:296,382-407,404-407` | LibriVox API + RSS + book download | Audiobooks tab | manual max 6, **no scheme check** (`:396`) | 10 s/15 s (`:404-407`) | ✗ | — |
| 18 | `Clap.kt:53-87` | huggingface.co CLAP model (78,155,433 B) | Moods UI download button | **default follow** (`:61-77`) | 15 s/30 s (`:61`) | ✓ exact size (`:79`) | ✓ (`:37,79`) |
| 19 | `Stems.kt:203-255` | huggingface.co spleeter 4-stem ONNX files | Stems UI download button | manual max 6, **no scheme check** (`:222,225`) | 20 s/60 s (`:223`) | ✓ per-file size (`:244`) | ✓ digest-in-stream (`:216,237,244`) |

**Local-only verdict:** PASS with caveats. Nothing phones home automatically. Caveats: (a) `Scrobble.tick` runs every second from `MusicService` (`MusicService.kt:60`) and *can* POST when enabled — but only with `lb_on` + token (`Extras311b.kt:351`), so it is opt-in; (b) `MoodScan`/`PopScan` do network inside a background service, but the service is user-started and both have pause actions (`MoodScan.kt:55`, `PopularityScan.kt:54`); (c) radio streams are plain HTTP by nature — `usesCleartextTraffic=true` (`AndroidManifest.xml:40`) is global rather than per-domain (`network_security_config` would scope cleartext to `*.radio-browser.info`-resolved hosts only, but resolved hosts vary, so the blanket flag is a pragmatic choice); (d) the Google-Images "search online" button is a browser **intent**, not an in-app call (`MusicExtras.kt:1072-1073`).

**Only the two model downloads verify SHA-256** (`Clap.kt:37,79`; `Stems.kt:244`) — appropriate, since they are large binaries executed as code; the JSON/image endpoints are data-only. Both use `.part` + rename (`Clap.kt:67-80`; `Stems.kt:245`), and `SongFixer.fetchCover` does too (`SongFixer.kt:289,295` area, `filesDir/music/art/$id.part`). `SongFixer.get` retries 4× with rate-limit delay (`SongFixer.kt:127-130`) and stops on 4xx except 429 (`:140`); AcoustID rate-limits 350 ms between lookups (`AcoustId.kt:50-52`); API key handling: AcoustID key from prefs or built-in app key (`AcoustId.kt:27-28`), ListenBrainz user token (`Extras311b.kt:350`).

---

## 5. Untrusted inputs

### 5.1 Playlist import (`Playlists.kt`)
- `PlaylistImport.readFile` (`:105-111`) does `openInputStream().readBytes()` with **no size cap** (`:109`) — a huge import file is fully buffered.
- Encoding fallback BOM→UTF-16→ISO-8859-1 (`:114-123`); format dispatch by extension/content sniff (`:125-141`).
- Parsers: m3u (`:143-162`), pls (`:164-180`), xspf regex (`:182-188`), wpl/zpl regex (`:190`), iTunes text (`:192-203`), hand-rolled CSV (`:205-241`), iTunes XML (`:244-261`), Apple plist SAX (`:264-304`).
- **XXE: hardened.** `resolveEntity` returns an empty `InputSource` (`:277`), `load-external-dtd=false` (`:300`), `external-general-entities=false` (`:301`). Both `setFeature` calls are wrapped in `runCatching` (`:300-301`) — on a device lacking a feature the parser would silently fall back to defaults, but both are standard on Android.
- **Path traversal: N/A by design.** Parsed `file:///` paths (`cleanPath`, `:310-318`) are used *only* for matching against the library (`Index.byFile` lookup, substringAfterLast('/') at `:373`, `match()` `:370-401`, `resolve()` `:403-410`) — they never open a filesystem path.
- Save writes `filesDir/music/playlists.json` (`:22,412-416`).

### 5.2 Tag writing (`TagWriter.kt`, `FileFixer.kt`)
- `TagWriter.write` (`:24-51`) writes title/artist/album/year + embedded artwork with PNG/JPEG magic sniff (`:34`); FLAC/Ogg/ID3 branches (`:36-48`); `af.commit()` (`:50`). jaudiotagger logging silenced (`:18-21`). `imageSize()` (`:54-67`) is a pure-Kotlin dimension scan with 500×500 fallback. Inputs are library-derived, not network-derived (covers come from #2/#3 above but are re-validated as images).
- `FileFixer.writeAll` (`:30-52`): copy to `cacheDir/tagfix_$id.$ext` → write tags → **re-read and verify** (`AudioFileIO.read` at `:42`) → sanity check `tmp.length() < size/2 → throw` (`:43`) → write back (`:44`) → `MediaScannerConnection.scanFile` (`:51`). Write permission via `MediaStore.createWriteRequest` on SDK ≥30 (`:22-23`), `MANAGE_MEDIA` flow on SDK ≥31 (`:25-27`). This is the best-hardened write path in the feature.

### 5.3 Backup / restore (`Extras311b.kt`)
- `Backup.write` (`:203-230`) zips `songs.json` + **all** `SharedPreferences("music")` (`:213-223`, includes `lb_token`) + a walk of `filesDir/music` (`:224-226`).
- `Backup.read` (`:232-305`): entry guard `if (!e.isDirectory && !e.name.contains(".."))` (`:237`) — **traversal guarded**; every entry read into a `HashMap` with **no count/size cap** (`:234-238`); song-id remap by filename+duration (±3,000 ms) or title/artist (`:242-251`); keyed-JSON remap of stats/ratings/hidden/feel/clap/fixes (`:255-266`); playlists/history remap (`:267-273`); lyrics/art files renamed to new ids (`:274-277`); prefs restore incl. queue/spots remap (`:283-301`).
- Risk: a malicious backup zip with many/large entries exhausts heap (mitigated by `largeHeap` + internal-storage-only import path); the `..` guard is substring-based so names like `a..b` are rejected too (harmless false positive).

### 5.4 Other inputs
- `MediaButtonReceiver`/session intents carry only standard Media3 extras; widget queue/index come from prefs (`Extras311c.kt:133-134`).
- `MusicActivity.playStream(name, subtitle, url, id, artworkUrl)` (`MusicActivity.kt:272`) accepts an arbitrary URL for radio/podcast playback — internal callers only; it is an exported activity, so another app could start it with a crafted URL (low risk: it just plays it).

---

## 6. Android components & PendingIntents

- **Every `PendingIntent` in the feature is `FLAG_IMMUTABLE`**; zero `FLAG_MUTABLE` found. Sites: `MusicService.kt:152-154`, `Extras311c.kt:116-118,142-146` (widget buttons), `MusicActivity.kt:429-433` (icon-widget buttons), `MoodScan.kt:187-188`, `PopularityScan.kt:151-152`.
- **Exported surface:** `MusicActivity` (`:200-212`, launcher + browse), `MusicService` (`:233-244`, **no permission** — needed for Auto/MediaBrowser; any app can bind and enumerate library metadata via `MediaBrowser`), `MediaButtonReceiver` (`:245-250`), both widget receivers (`:358-378`). Services `MoodScanService`/`PopScanService` are correctly non-exported (`:225-232`).
- **FloatingPlayer overlay:** gated by `MusicSettings.floatOn && !appVisible && !floatClosed` (`FloatingPlayer.kt:114`), `Settings.canDrawOverlays` check (`:115`) and `mediaItemCount > 0` (`:116`); `TYPE_APPLICATION_OVERLAY` on SDK ≥26 (`:135`), `FLAG_NOT_FOCUSABLE | FLAG_TRANSLUCENT` (`:137-138`), 600 ms tick (`:103`). Permission `SYSTEM_ALERT_WINDOW` (`AndroidManifest.xml:31`). Clean design — overlay only exists while media is loaded and the app is not visible.
- **Android Auto:** car meta-data (`:252`), `CarLibrary` callback (`Extras311c.kt:159,196-230`), `CarModePage` (`:253`). Browsing exposes library metadata to the head unit only.

---

## 7. Privacy, process isolation, token, logging

1. **ListenBrainz token:** plaintext `SharedPreferences("music")` key `lb_token` (`Extras311b.kt:350`); trimmed on set (`:352`); sent as `Authorization: Token …` (`:379-384`); **exported inside the backup zip's `prefs.json`** (`:213-223`) — acceptable (internal storage, user-carried backup) but worth knowing it travels.
2. **What leaves the device, by feature:** Fixer → song title/artist/album (+ISRC-less MusicBrainz queries); AcoustID → 2-min audio fingerprint (encoded, not raw audio); Scrobble → play timestamps + metadata; Lyrics → name/artist/album/length only (`Lyrics.kt:155` comment confirms); Popularity → recording MBIDs; Discover → tags/artist names; Radio → station queries; Podcasts/Audiobooks → search terms; model downloads → nothing but GETs. Recent searches are stored locally (`WavesUi.kt:911-913`). No analytics, no beacon, no ad SDK anywhere in `music/`.
3. **Logging:** `Log.w` under tag `OpenWaves` logs **song titles and file paths** — `MusicService.kt:132,138` (pause/error), `FileFixer.kt:49`, `Extras311d.kt:121`, crossfade title `Crossfader.kt:149`, stem failures `Stems.kt:286`; the DJ Announcer logs its spoken line (`Extras311d.kt:519-568`, full sentence at `:558`). The token is never logged. Metadata in logcat is low-sensitivity but is device-global; fine for a debuggable build, worth keeping quiet in release.
4. **Process-isolation leak:** `OpenWavesIconWidget` (`MusicActivity.kt:412`) is declared **without** `android:process` (`AndroidManifest.xml:370-378`), so it runs in the **main IME process**; `latin/SystemBroadcastReceiver.java:61,66` calls `OpenWavesIconWidget.refreshAll(context)` on boot/package-replace, meaning IME-process work (widget RemoteViews + prefs reads) happens there. `refreshAll` is light (widget update only) so impact is small, but it violates the "`:music` owns everything music" rule and should get `android:process=":music"` (or move into `Extras311c.PlayerWidget`'s pattern).
5. **Storage footprint (all internal, all under `filesDir/music`):** playlists.json (`Playlists.kt:22`), fixes.json (`SongFixer.kt:37`), skipped-fixes pref (`SongFixer.kt:82-87`), thumbs cache (`rg_thumbs`), `art/` covers, scrobble queue (`Extras311b.kt:353`), clap.json (`Clap.kt:104-130`, 10 s write throttle), radio favs (`InternetRadio.kt:99-121`), lyrics caches + `.lrc` sidecars (`Lyrics.kt:142-151`), history.txt (`Extras311b.kt:73`), audiobook positions (`Audiobooks.kt:114`, separate `music_audiobooks` prefs). Nothing is written to external/shared storage.

---

## 8. Licence & dependency check (Jarrod's GPL rule)

- **SPDX:** all 54 music files carry `GPL-3.0-only` line 1 (`Chromaprint.kt:2` additionally notes the LGPL-2.1 libchromaprint port origin). Manifest header `Apache-2.0 AND GPL-3.0-only` (`AndroidManifest.xml:1-6`). Tests all GPL-3.0-only.
- **Dependencies used by this feature:** jaudiotagger 3.0.1 (LGPL-2.1, `app/build.gradle.kts:157-158`) — fine for GPL app; media3 1.8.0 (Apache-2.0, `:150-152`); onnxruntime-android 1.28.0 classes jar + sherpa-onnx native lib (`:131-133`, Apache/MIT-class, JNI retargeted by `tools/onnxruntime/retarget_jni.py`); compose BOM 2025.11.01 (`:169`); navigation-compose 2.9.8 (`:174`); skydoves colorpicker-compose 1.1.3 (Apache-2.0, `:176`).
- **Models (user-downloaded):** CLAP model — Apache-2.0 per comment (`Clap.kt:29-32`), SHA-256 pinned (`:37`); spleeter 4-stem ONNX from Hugging Face `Best-Practice/spleeter-4stems-onnx` (`Stems.kt:57`) — per-file SHA-256 + size pinned (`:244`). Both commercial-friendly → PASS.
- **DJ script bank:** bundled asset (`DjScriptBank.kt:35`) — text, GPL-compatible.

---

## 9. Tests: coverage vs gaps (`app/src/test/java/helium314/keyboard/music/`)

Existing (6 files, ~246 LOC, all GPL-3.0-only):

| Test | LOC | Covers | Verdict |
|---|---|---|---|
| `ChromaprintTest.kt` | 28 | Fingerprint vs libchromaprint 1.5.1 reference, 2 cases (`resampledMono`, `stereo11k`) from `/chromaprint/*.pcm+.txt` resources | Good — real reference vectors. |
| `LoudnessTest.kt` | 34 | BS.1770 −3.01 LUFS sine check + `Leveler.gainFor` | Good. |
| `PlaylistImportTest.kt` | 70 | m3u-Samsung, iTunes-text, Spotify-CSV, iTunes-XML (with Apple DTD DOCTYPE), xspf+pls, LRC parse | Decent; **no WPL/ZPL case, no XXE probe, no huge-file case**. |
| `PopularityTest.kt` | 34 | Wikipedia single-chart + old-table parsing | Good for the parser only. |
| `StemsTest.kt` | 52 | `StemsDsp.separateWith` stems-add-up with fake models; `STEMS_DUMP` env hook | Good DSP coverage. |
| `TagWriterTest.kt` | 28 | `writesAllFormats` — **silently skips without `TAG_SAMPLES` env var** (`TagWriterTest.kt:13`: `System.getenv("TAG_SAMPLES")?.let(::File) ?: return`) | ⚠ In CI this test is a no-op unless the env var is set; a silent-skip pattern that hides regressions. |

**Gaps (no tests at all):** backup write/read + id remap (`Extras311b.kt:203-305`); Scrobble gating/queue (`Extras311b.kt:348-393`); `SongFixer` cleanTitle/matching (`SongFixer.kt:236-241` + match logic); `ShuffleBag` no-repeat guarantee; `Crossfader` blending; `DjScriptBank` zero-repeat; redirect loops (`SongFixer.kt:198-210`); playlist CSV quoting edge cases; `WavesUi` tab routing. Suggested cheap wins: a `Backup` round-trip JVM test (it is pure zip+JSON), a `ShuffleBag` determinism test, and making `TagWriterTest` fail-fast or emit a visible skip reason.

---

## 10. Duplicated code & structural debt

1. **Byte-identical HTTP helpers:** `Podcasts.kt:424-449` (`openFollowRedirects` + `httpGet`) ≡ `Audiobooks.kt:382-407` — same UA string `OpenWaves/1.0 (OpenKeyboard; GPL-3.0)` (`Podcasts.kt:431`), same 6-redirect cap. Should be one shared helper.
2. **Redirect loops duplicated inside one file:** `SongFixer.kt:198-210` (thumb) vs `SongFixer.kt:286-299` (fetchCover) — same manual-follow logic twice.
3. **`getJson` duplicated within one file:** `Discover.kt:67-73` vs `Discover.kt:163-169` (different timeouts, same shape).
4. **`getSharedPreferences("music")` re-implemented in ~20 files** (`MusicService.kt:240`, `Extras311b.kt:350`, `MoodScan.kt:44`, `PopularityScan.kt:44`, `FloatingPlayer.kt:108`, `MusicActivity.kt:454`, `MusicExtras.kt:143,802`, …). One shared `MusicPrefs` object would centralise the token, keys and future encryption.
5. **Three inconsistent User-Agent schemes:** `AGENT` constants (`AcoustId.kt:24`, `SongFixer.kt:34`, `Popularity.kt:45`) vs inline `OpenWaves/1.0 (OpenKeyboard; GPL-3.0)` (`Podcasts.kt:431`, Audiobooks) vs `OpenKeyboard-Music/1.0` (`Lyrics.kt:164,196`, `Clap.kt`). MusicBrainz/LRCLIB policies care about UA format — unify.
6. **Monoliths** (§1): splitting `MusicActivity.kt`'s UI-helper block (`:659-1157`) and moving `OpenWavesIconWidget` out would remove the largest offenders without behaviour change.
7. **Multi-process state caveat:** `:mediaPlayback` (MusicService) and `:music` (activity/services/widgets) share `SharedPreferences("music")` and `filesDir/music` with no locking; last-writer-wins. Works in practice (single user, single device) but a corrupt interleaved write to `playlists.json`/`clap.json` is theoretically possible.

---

## 11. Prioritised findings

| # | Severity | Finding | Citations |
|---|---|---|---|
| 1 | **Medium** | No response-size caps on any network read or backup-zip entry — memory exhaustion vector from a hostile/large response or backup. | `SongFixer.kt:136,205`; `Playlists.kt:109`; `Extras311b.kt:234-238`; `Podcasts.kt:382-396`; `Audiobooks.kt` |
| 2 | **Low-Medium** | Redirect `Location` scheme never validated (5 manual loops + 2 default-follow downloaders); app-wide `usesCleartextTraffic=true` means an HTTPS→HTTP redirect downgrade is silently accepted. | `SongFixer.kt:206,295`; `Stems.kt:225`; `Podcasts.kt:438`; `Audiobooks.kt:396`; `Clap.kt:61-77`; `AndroidManifest.xml:40` |
| 3 | **Low-Medium** | Backup zip fully in-memory, no entry limits; token exported inside `prefs.json` in the backup. | `Extras311b.kt:213-223,234-238` |
| 4 | **Low** | `MusicService` exported without permission (Auto requirement, but broad metadata exposure). | `AndroidManifest.xml:233-244` |
| 5 | **Low** | `OpenWavesIconWidget` runs in the main IME process. | `AndroidManifest.xml:370-378`; `SystemBroadcastReceiver.java:61,66`; `MusicActivity.kt:412` |
| 6 | **Low** | `TagWriterTest` silently skips without `TAG_SAMPLES` env — CI blind spot. | `TagWriterTest.kt:13` |
| 7 | **Low** | XXE `setFeature` calls wrapped in `runCatching` — silent fallback if a feature is missing. | `Playlists.kt:300-301` |
| 8 | Info | 4 monoliths >1,000 LOC; systematic duplication (§10); 3 UA schemes; ~20× prefs helper copies. | §1, §10 |
| 9 | Info | `WRITE_SETTINGS` (`:22`) and `READ_CONTACTS` (`:33`) are IME-wide permissions carried by the whole app; music itself needs neither — no action needed, noted for the permission review. | `AndroidManifest.xml:22,33` |

**Positives worth keeping:** SHA-256 + exact-size verification with `.part`+rename on both model downloads; `FileFixer` re-read verification + size sanity (`FileFixer.kt:42-43`); XXE-hardened plist parser; `'..'`-guarded backup restore; 100% `FLAG_IMMUTABLE`; 100% SPDX coverage; every network call genuinely user-initiated with the single documented auto-fire (`MusicExtras.kt:797`); real reference-vector tests for Chromaprint/Loudness/Stems DSP.

---

*Audit performed read-only; no source files, manifest, or gradle files were modified. This document is the only change on `chore/audit-open-waves`.*