# Session Handoff (Relay Baton)

- **Last updated:** 2026-12-19 by Gemini 4 Neon (Antigravity)
- **Brand suite:** **O-Board** (keyboard) + **Open Hub** (built-in mini app store / plugins) + **Open Waves** (music player) + **Open Read** (offline book reader) + **Open Torrent** (BitTorrent search & downloader) + **Open Chat** (offline local AI chat) + **Open Search** (offline knowledge search engine)
- **Active branch:** `main` (local commits through Round 16; `jrod-86/open-keyboard` Pre-Releases up to `test-477`)
- **Latest APK:** **test 477** (GitHub Pre-Release `test-477` → `OBoard-test477.apk`, signed with shared `app/debug.keystore`)
- **Next build number:** **test 478**
- **Unit test suite:** **64 classes, 866 total tests** (`857` passing, `0` failures, `9` pre-existing skipped; **18/18** chunks PASS — **10/10 apps** audited, hardened & tested!)

## Confirmed Working on S24 (through Test 471, 17 Dec 2026)
- ✅ Full 9-app security & hardening pass (Rounds 1–5): cleartext HTTP off app-wide, Android cloud auto-backup off, `MusicService` caller check, `OpenWavesIconWidget` in `:music`, `AiWriterActivity` in `:chat` + live IC delivery + Undo, NVIDIA Nemotron licence notice & SHA-256 verification, zip-slip / streaming caps across all apps, incognito/password privacy guards.
- ✅ Unified **Supertonic 3** + **Kokoro** 2-column side-by-side tabbed Voice Picker (with Jarrod's grades, Male/Female columns, and 50%–200% Reading Speed Slider) across **Open Read**, **Open Chat**, and **Text to Speech** (Zonos kept exclusively in Open Waves DJ Announcer).
- ✅ **Backup & Restore** overhaul (Rounds 6–10): 4 GB cap, non-blocking background executor, live non-dismissible progress dialog, data-safe restore (never wipes models or unchecked apps), synchronous prefs commit + instant Settings reload, and **Selective Backup & Restore Checkboxes** with live per-scope sizes (`Keyboard & settings`, `Sticker packs`, `Open Read`, `Open Chat`, `Open Waves`, `Image Maker gallery`) + single-decrypt reuse for locked `.okbackup` archives.
- ✅ **Open Waves** speedups & polish (Rounds 6–11): Shuffle/Repeat mutual exclusion, DJ Announcer silent on manual skips, CLAP AI listener lock-free `melOf` + single-decoder `extractClips` + 2-clip (35%/70%) batched ONNX speedup, Popular tab 10-song ListenBrainz batching + `Mutex`-paced MusicBrainz + smooth 1-by-1 progress ticks, and live measured ETAs (`ScanEta`) for Popular & Moods scans.
- ✅ **Voice Typing** kept with spoken punctuation (legacy Voice Commands removed).
- ✅ Earlier S24-confirmed features (Tests 332–462): Open Waves playback/stems/Sing mode/DJ/Smart Playlists/EQ/Radio/Podcasts, Open Read (PDF/EPUB/Clean Up Book/Audiobooks), Open Torrent, Open Chat, Open Search, O-Board + Open Hub rebrand.

## Outstanding / Next
- [ ] **S24 verification of Test 477 (Open Search Round 16 Upgrade):** `🎯 Smart` auto-category pack routing, multi-pack selection, ranked Top Matches + collapsible More Matches, curated Explore filtered by pack pills, exact scroll restore on Back, process-scoped download queue, small-pack full-text fallback (*Military Medicine* `"tourniquet"`), Reader guaranteed auto-scroll + streaming `🌐 Translate`, and built-in `🔊 Read Aloud` (header voice/speed/highlight picker + Para+Words + Keep Centered).
- [ ] **S24 verification of Test 472 (Open Torrent) & Test 473 (BrightKB Tracker):** Verify Open Torrent VPN/Wi-Fi guards + BrightKB `v0.5.4` module stats.
- [ ] **Push `main` to GitHub:** When Jarrod gives the word, `git push origin main` to sync Rounds 12–13 commits to `jrod-86/open-keyboard`.
- [ ] **Local `stickers` branch (`1a29da8`):** Kept separate from app coding so it never collides with the Sticker Pack Pipeline chat (`100-pack-sticker`).
- [ ] **Optional future items:** Khmer tile names (native-speaker check), Lyrics editor / Year in music S24 check.

*(Done in cleanup: `main` & `jrod-86/O-Board` synced & pushed, `apk` catalog branch `0c76d0c` pushed to `origin/apk`, 6 old pre-Round-6 local worktrees pruned, and old tracked `tasks/` scratch files removed from `main`.)*
