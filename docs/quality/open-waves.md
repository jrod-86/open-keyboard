# Quality Report — App 9: Open Waves (Local Music Player)

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `42922e5` (Job 9b tests), `213f522` (Job 9c hardening)
- **Unit tests added:** **+43 tests** (`OpenWavesUnitTest` 21, `OpenWavesHardeningTest` 22; 49/49 targeted music tests pass in 6 s) — 0 failures.

## What Was Weak (from `docs/quality/open-waves-map.md`)
1. **Unverified pure-JVM helpers:** `Lyrics` offsets/word-marks, `Playlists` CSV/WPL/iTunes edge cases, `Leveler` ReplayGain tag parsing, `TagWriter.imageSize`, `SongFixer.cleanTitle`/`exact`, and `ShuffleBag.keyFor` lacked direct unit test coverage.
2. **Security — duplicated network redirect loops without scheme or size checks:** `Podcasts.kt` and `Audiobooks.kt` duplicated identical `openFollowRedirects`/`httpGet` helpers that followed `URL(url, loc)` without checking schemes (`file://`, `https://` -> `http://` downgrade) and read full responses with unbounded `readText()`. `SongFixer.kt` had two more manual redirect loops (`thumb()` and `fetchCover()`) with the same gaps.
3. **Security — unbounded backup zip extraction:** `Extras311b.kt:234-238` read every entry of an Open Waves backup zip via unbounded `z.readBytes()` with no entry-count, per-entry, or total decompressed caps.

## Security & Reliability Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| Duplicated unchecked redirect loops & unbounded HTTP reads | Created shared `WavesHttp` (`resolveRedirect`, `readBounded`, `openFollowRedirects`, `httpGetText`): validates initial URL + every redirect hop (`http`/`https` only, refuses `https://` -> `http://` downgrade), caps responses (10 MiB text default, 15 MiB covers/thumbs), handles `-1` chunked `Content-Length` cleanly | `WavesHttp.kt:1-144` |
| Unhardened callers in `Podcasts`, `Audiobooks`, `SongFixer` | Delegated `Podcasts.kt`, `Audiobooks.kt`, and `SongFixer.kt` (`thumb`/`fetchCover`) through `WavesHttp` (preserving `http://` opt-in podcast feeds while blocking downgrades and non-http(s) schemes) | `Podcasts.kt`, `Audiobooks.kt`, `SongFixer.kt` |
| Unbounded backup zip extraction (`Extras311b.kt`) | Extracted `readBackupZip()` enforcing 10 MiB per entry, 256 MiB total (headroom for large libraries with cached `music/art/*.jpg` covers), and 5,000 entries while keeping existing `..` skip | `Extras311b.kt:208-234, :269-270` |

## What Is Left (Deferred for Jarrod's Decisions)
- **AndroidManifest items:** `MusicService` `exported` without custom permission, `OpenWavesIconWidget` running in the main IME process, and app-wide `usesCleartextTraffic="true"` — deferred for a dedicated manifest/process pass.
- **`lb_token` in Android backup:** Flagged in `open-waves-map.md`; decide alongside App 8's `backup_rules.xml` policy.
- **Large UI monoliths (>1,000 LOC):** `MusicActivity.kt`, `Extras311d.kt`, `MusicExtras.kt`, `WavesUi.kt` — deferred (low security value for high UI churn).

## Lessons for Jarrod
1. **Your Open Waves licence & local-only hygiene was already spotless:** All 54 files carry `GPL-3.0-only`, XXE entity resolution in `Playlists.kt` was already hardened, and all `PendingIntent`s already use `FLAG_IMMUTABLE`.
2. **One 140-line shared helper (`WavesHttp`) beat fixing 4 copy-pasted loops separately:** Deduplicating `Podcasts`, `Audiobooks`, and `SongFixer` cut ~90 lines of duplicated networking code while giving all opt-in lookups the exact same redirect & size protections — tested live against a local `HttpServer` in 6 seconds.
3. **Gate 2 caught a real sizing trap before a single line of code was written:** Local Critic noticed `Backup.write` zips every cached `music/art/*.jpg` album cover, so our initial 500-entry / 50 MiB cap would have broken large libraries; raising it to 5,000 entries / 256 MiB keeps large backups working while still stopping zip bombs.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Consolidated 4 byte-identical feed helpers (`NET_AGENT`, `stripHtml`, `parseDurationMs`, and `formatPodTime`/`formatBookTime` -> `formatFeedTime`) duplicated across `Podcasts.kt` and `Audiobooks.kt` into shared top-level `internal` declarations in `app/src/main/java/helium314/keyboard/music/WavesHttp.kt`. Added 1 unit test (`sharedFeedHelpers`) in `OpenWavesUnitTest.kt`; all 79/79 music tests passed before and after.
- **Lessons for Jarrod:**
  1. **One shared copy for both feed stores:** Podcasts and Audiobooks now share one HTML stripper, duration parser, time formatter, and User-Agent string — any future RSS fix applies to both automatically.
  2. **Helper pinning locks in edge cases:** The new `sharedFeedHelpers` test pins entity decoding, `h:mm:ss` / `mm:ss` / plain-seconds parsing, and zero/negative duration formatting without needing a phone or live RSS feed.
