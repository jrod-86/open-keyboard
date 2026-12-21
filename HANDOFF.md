# Session Handoff (Relay Baton)

- **Last updated:** 2026-12-20 by Gemini 4 Neon (Antigravity)
- **Brand suite:** **O-Board** (keyboard) + **Open Hub** (built-in mini app store / plugins) + **Open Waves** (music player) + **Open Read** (offline book reader) + **Open Torrent** (BitTorrent search & downloader) + **Open Chat** (offline local AI chat) + **Open Search** (offline knowledge search engine)
- **Active branch:** `main` (local commits through Round 20; `jrod-86/open-keyboard` Pre-Releases up to `test-481`)
- **Latest APK:** **test 481** (GitHub Pre-Release `test-481` → `OBoard-test481.apk`, signed with shared `app/debug.keystore`)
- **Next build number:** **test 482**
- **Unit test suite:** **64 classes, 879 total tests** (`870` passing, `0` failures, `9` pre-existing skipped; **18/18** chunks PASS — **10/10 apps** audited, hardened & tested!)

## Confirmed Working on S24 (through Test 471, 17 Dec 2026)
- ✅ Full 9-app security & hardening pass (Rounds 1–5): cleartext HTTP off app-wide, Android cloud auto-backup off, `MusicService` caller check, `OpenWavesIconWidget` in `:music`, `AiWriterActivity` in `:chat` + live IC delivery + Undo, NVIDIA Nemotron licence notice & SHA-256 verification, zip-slip / streaming caps across all apps, incognito/password privacy guards.
- ✅ Unified **Supertonic 3** + **Kokoro** 2-column side-by-side tabbed Voice Picker (with Jarrod's grades, Male/Female columns, and 50%–200% Reading Speed Slider) across **Open Read**, **Open Chat**, and **Text to Speech** (Zonos kept exclusively in Open Waves DJ Announcer).
- ✅ **Backup & Restore** overhaul (Rounds 6–10): 4 GB cap, non-blocking background executor, live non-dismissible progress dialog, data-safe restore (never wipes models or unchecked apps), synchronous prefs commit + instant Settings reload, and **Selective Backup & Restore Checkboxes** with live per-scope sizes (`Keyboard & settings`, `Sticker packs`, `Open Read`, `Open Chat`, `Open Waves`, `Image Maker gallery`) + single-decrypt reuse for locked `.okbackup` archives.
- ✅ **Open Waves** speedups & polish (Rounds 6–11): Shuffle/Repeat mutual exclusion, DJ Announcer silent on manual skips, CLAP AI listener lock-free `melOf` + single-decoder `extractClips` + 2-clip (35%/70%) batched ONNX speedup, Popular tab 10-song ListenBrainz batching + `Mutex`-paced MusicBrainz + smooth 1-by-1 progress ticks, and live measured ETAs (`ScanEta`) for Popular & Moods scans.
- ✅ **Voice Typing** kept with spoken punctuation (legacy Voice Commands removed).
- ✅ Earlier S24-confirmed features (Tests 332–462): Open Waves playback/stems/Sing mode/DJ/Smart Playlists/EQ/Radio/Podcasts, Open Read (PDF/EPUB/Clean Up Book/Audiobooks), Open Torrent, Open Chat, Open Search, O-Board + Open Hub rebrand.

## Outstanding / Next
- [ ] **Round 21 (Test 482) — Open Search Read Aloud Final Polish (from Jarrod's S24 Test 481 feedback):**
  1. **Floating top-right `⏹ Stop` pill (Gemini-style) on BOTH Articles & AI Answers:** Collapse both Article Reader top bars on scroll again for 100% full-screen reading; put the `🔊 Read Aloud` / `📖 Send to Open Read` / `Copy` bar at the top of the AI Answer card too; show a sleek floating top-right `⏹ Stop` button whenever `isSpeaking == true` (hides automatically when stopped/finished).
  2. **True dead-center line tracking in Articles & AI Answers:** Measure the actual `LazyColumn` viewport height (`onSizeChanged`) instead of full `screenHeightDp` (fixes the 10–20% low offset).
  3. **Fix AI Answer paragraph 2+ center tracking + tap-to-jump paragraphs in AI Answers:** Track each paragraph's `y` offset inside `AiOfflineAnswerCard` (so paragraph 2+ scrolls smoothly instead of sticking on paragraph 1) and add `.clickable` tap-any-paragraph to jump/start Read Aloud in AI Answers too.
  4. **Read Article Headings aloud (don't skip headings):** Include `ZimReader.ArticleBlock.Heading` (and `Bullet`) in `OpenSearchArticleReader`'s spoken blocks so headings are read & highlighted in order.
- [ ] **S24 verification of Test 472 (Open Torrent) & Test 473 (BrightKB Tracker):** Verify Open Torrent VPN/Wi-Fi guards + BrightKB `v0.5.4` module stats.
- [ ] **Push `main` to GitHub:** When Jarrod gives the word, `git push origin main` to sync Rounds 12–13 commits to `jrod-86/open-keyboard`.
- [ ] **Local `stickers` branch (`1a29da8`):** Kept separate from app coding so it never collides with the Sticker Pack Pipeline chat (`100-pack-sticker`).
- [ ] **Optional future items:** Khmer tile names (native-speaker check), Lyrics editor / Year in music S24 check.

*(Done in cleanup: `main` & `jrod-86/O-Board` synced & pushed, `apk` catalog branch `0c76d0c` pushed to `origin/apk`, 6 old pre-Round-6 local worktrees pruned, and old tracked `tasks/` scratch files removed from `main`.)*
