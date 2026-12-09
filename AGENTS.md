# Open Keyboard (O-Board) & Open Waves — Agent Instructions

This repo is run full-time by **Gemini (Antigravity)** (with Jarrod's local dual-GPU Goose workers). The old Mon–Thu / Fri–Sun Claude rotation is retired.

GitHub is the **single source of truth** — never rely on private chat memory.

## Separate Parallel Workflows (Do Not Cross Streams)
Jarrod runs **two separate chats / workspaces** on this repo at the same time:
1. **Main Software Development chat (active dev branch, currently `claude/open-torrent`):**
   - Owns all Android app code (`app/`), hardening passes, unit tests, `HANDOFF.md`, `docs/master-index/06-test-log.md`, and test APK builds/releases.
2. **Sticker Pack Pipeline chat (separate workspace, e.g. `100-pack-sticker`):**
   - Dedicated to building and publishing sticker packs (`stickers-src/` → `origin/stickers` branch).
   - Keep separate from app coding: do **not** edit Android app code (`app/`), build/publish APKs, or rebase onto `claude/open-torrent` unless Jarrod explicitly asks.

## Session Start & End Routine
1. **Start of every session:** `git pull` on the active branch, then read **`HANDOFF.md`** first.
2. **End of every session:** Commit and push all changes, update **`HANDOFF.md`** (and `docs/master-index/06-test-log.md` if a new test APK was built), and leave the working tree clean.
3. **Branch rule:** Keep active app development on `claude/open-torrent` (or feature worktrees branched from it and fast-forward merged back) until Jarrod is ready to merge to `main`. Keep sticker pack publishing on `origin/stickers`.

## Where Documentation Lives
- `HANDOFF.md` — live relay baton (latest `testN`, what changed, what needs S24 phone testing, next priorities)
- `docs/master-index/00-start-here.md` — project overview
- `docs/master-index/01-features.md` — feature inventory & S24 test status
- `docs/master-index/02-code-map.md` — package map & licence-checked dependencies
- `docs/master-index/03-build-and-release.md` — APK build & `apk` / `stickers` branch publishing
- `docs/master-index/04-rules-and-decisions.md` — Jarrod's standing rules & design history
- `docs/master-index/05-roadmap-and-open-items.md` — open PRs, known issues, next ideas
- `docs/master-index/06-test-log.md` — test build timeline (test 1 → latest)

## Jarrod's Standing Rules (Non-Negotiable)
- **Strict open-source licence rule (GPL-3.0):** Check every dependency, model, and asset. Nothing non-commercial or closed-source.
- **Keep keyboard typing fast:** Heavy work (LLMs, image generation, TTS, music playback, stem splitting) must stay out of the main IME process (`:chat`, `:music`, Image maker own process).
- **Plain, user-friendly UX:** Gboard-like defaults where helpful; drop confusing features; explain changes in plain language.
- **Languages:** UI menus follow the **phone's** language, not the typing language. English first; Khmer matters.
- **Open Waves (Music):** Local music collection only (no streaming). Online lookups (lyrics, Fix song info, Popularity) are strictly opt-in / on-demand.
- **Test device:** Samsung Galaxy S24 (Australia).

## Test APK Numbering & Publishing
- Always check `HANDOFF.md` and `gh release list -R jrod-86/open-keyboard` before picking a build number — never reuse a number.
- Build: `./gradlew assembleDebug` (signed with shared `app/debug.keystore`) → publish as GitHub Pre-Release `test-N` with asset `OBoard-testN.apk`.
- Download URL format: `https://github.com/jrod-86/open-keyboard/releases/download/test-N/OBoard-testN.apk`
