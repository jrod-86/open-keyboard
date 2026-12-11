# Session Handoff (Relay Baton)

- **Last updated:** 2026-12-11 — v7 sticker pipeline + pack #15 review gate (sticker chat)
- **Brand suite:** **O-Board** (keyboard) + **Open Hub** (built-in mini app store / plugins) + **Open Waves** (music player) + **Open Read** (offline book reader)
- **Active branch:** `claude/book-reader` (branched from `claude/genre-overhaul`)
- **Latest APK:** **test 429** (building via GitHub Actions → GitHub Pre-Release `test-429`, signed with shared `app/debug.keystore`)
- **Next build number:** **test 430**

## Confirmed Working on S24 (23–28 Nov)
- ✅ Custom volume level, Hide any tab, Measure All
- ✅ Wavy & 10 animated timeline seek bar styles (Now Playing + Mini Player)
- ✅ Hold Prev/Next to scrub (Now Playing + Mini Player)
- ✅ Now Playing scrolling title + animated artist
- ✅ Car mode symmetric buttons
- ✅ Popular Top 20s, Top 20–50, Before 1970s filters + Genres chip row
- ✅ Support artist (`⋮` menu → official links)
- ✅ Equaliser & styles
- ✅ Borderless top-bar DJ icon, Design studio at top of Settings, Discover tab removed
- ✅ Moods 15 / 30 / 60 / All mix length buttons
- ✅ Phone warmth improved (not getting hot during playback)
- ✅ Home screen Open Waves icon survives APK updates without re-adding (Test 332+)
- ✅ Settings → Tabs `" · opens here"` removed
- ✅ Stem Splitter + live Stem mode playback (Vocals/Drums/Bass/Other sliders, quick picks, Back to normal, Export)
- ✅ DJ Announcer (truck drive test): Heart (Kokoro · Low battery) warmth/battery, 65/35 dual-deck crossfade smoothness, Short/Medium/Long scripts
- ✅ Radio, Podcasts & Audiobooks tabs (including offline download & exact resume)
- ✅ Random music pausing resolved
- ✅ Voice typing in loud places (work truck)
- ✅ O-Board + Open Hub rebrand (Test 373 & 375)
- ✅ Home screen player widget (Play/Pause, Previous, Next) (Test 374)
- ✅ Metadata / artwork (`Save info & artwork`, `Save artwork only`, `Edit tags`) (Test 374–375)
- ✅ Backup / Restore
- ✅ Smart playlists (Popular-style chips, one-tap `⚡ Smart` in Popular, long-press delete/edit) + Star ratings removed (Tests 376–378)
- ✅ Playback speed slider (Test 379)
- ✅ Sing mode (Spleeter-4 vocal removal, Accent stage mic icon, auto-open Lyrics, 4-line lyric highlight window) (Test 386)
- ✅ Old superseded GitHub PRs (#2–#9) cleaned up

## Outstanding S24 Phone Testing
- [ ] **Open Waves optional extras (if desired):** Lyrics editor, Year in music. *(Android Auto skipped for now — car head unit connection issues.)*
- [ ] **Keyboard remaining items:** Khmer tile names (native-speaker check), full animated sticker packs (PC pipeline).

## Sticker Packs — 100-pack-sticker chat (2026-12-10)
- **Pack #14 "Medusa"** PUBLISHED to `origin/stickers` (commit e287647): `medusa` (Free 50) + `medusa-pro` (Pro 50) WebP zips, WhatsApp zips, `medusa-alt/` GIFs, icons + previews; catalog.json v1 entries `medusa` / `medusa-pro`.
- Pack sources kept at `C:\AI\tools\open-keyboard\01-stickers\14-medusa` (stills v1, animated v1, medusa_base.png). All 100 clips passed vision audit (the one `qc_error` timeout on #088 was verified clean manually).
- Pipeline learning: MiniMax H3 prompts must be **POSITIVE-ONLY** — naming an unwanted object summons it ("no trench coat" summoned the coat). Use per-clip `--species` variants for coat-less / tail-less shots and set the manifest `shot` column per row (bust vs full-body).
- **Pack #15 "Bowling Pin"** BUILT, awaiting user review (2026-12-10): 100/100 stills + 100/100 webms at `C:\AI\tools\open-keyboard\01-stickers\15-Bowling-pin` (stills v1 / animated v1\webm). Triage of the 19 step-1 failures: 16 promoted from attempt folders, 8 bust rows switched to `full-body` shot; 29/58/59 re-run with positive-only cell strengthening; #73 re-rolled (H3 never seals the head in the cube — manifest cell now describes the head-out/scarf look); #92 + #66 re-animated with fresh seeds. Final vision audit 98/100 pass; advisory flags #13 (one-frame eye nitpick) and #66 (papers cling, not buried) eyeballed and accepted. Tidy + `publish_pack.py --push` ONLY after explicit user approval.
- Next pack: follow `o-board-100-pack-stickers` WORKFLOW-SOP.md; check `origin/apk`/test log for numbering before starting.

## Sticker Packs — 100-pack-sticker chat (2026-12-11)
- **Workflow upgraded to v7** in `C:\AI\tools\pinokio\pinokio-comfy-ui-workflows\Creative-studio\o-board-100-pack-stickers` — all scripts compile + smoke-tested:
  - NEW `scripts/run_pipeline.py`: one-command orchestrator for Steps 0.5→3 with streaming (animate `--watch` starts on first approved still; audit `--watch` overlaps animate drain; deterministic stop-flag files in `_run`). Target 1.5–3 h/pack (honest figure: ~2–2.75 h realistic; 1.5 h only with `max_attempts:4` + a clean manifest — the 3090 serialises all renders, so GPU time is conserved).
  - NEW `scripts/harden_manifest.py`: one batched local-LLM pre-pass rewriting face/prop/motion cells positive-only + shot-aware before Step 1 (backs up `manifest.orig.csv`).
  - `run_pack.py`: config-driven `max_attempts` (default 6), deterministic pre-QC screen (blank/edge-clip/over-fill rejected without spending Vision time), auto bust→full-body shot-switch promotion when only `framing` fails, `wait_for_idle()` instead of queue asserts.
  - `animate_pack.py --watch` + `audit_animations.py --watch` (state in `animated v1\audit_state.json`; border check now enforced as a hard fail).
  - `character.template.json` adds `anim_prefix`, `max_attempts: 6`, `auto_shot_switch_min_attempt: 3`. WORKFLOW-SOP.md, 03-CHANGELOG.md, 01-CURRENT-STATE.md all updated to v7.
- **Pack #15 Bowling Pin** (built on v6) remains at the user review gate: 100/100 stills + webms at `C:\AI\tools\open-keyboard\01-stickers\15-Bowling-pin`, audit 98/100 with advisory #13/#66 accepted. Tidy + publish ONLY after explicit user approval. v7 applies from pack #16 onward.
- **Next:** pack #16 via `run_pipeline.py --config <character.json>` after user supplies the base-image target.
- **Vision QC reality check (2026-12-11):** `8094` verified live serving **Qwen4-35B-A3B** (vision-capable); Inkling 2 Mini on `8092` is **not running**. Docs corrected to name Qwen4-35B as the primary Vision QC (`01-CURRENT-STATE.md`, `WORKFLOW-SOP.md` Step 1/3 + manual audit command, `ask_vision.py` example). Scripts already auto-detect `8092 → 8094`, so no code change needed.
