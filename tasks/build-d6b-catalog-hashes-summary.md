# Build D6B/D6C — Catalog SHA-256 fingerprints (Decision 6c, LOCAL ONLY, not pushed)

## What changed (files)
- `apk` branch: `plugin-store.json` — added `"sha256"` to both plugin entries (2 hashes).
- `stickers` branch: `catalog.json` — added `"sha256"` (after `zip`) and `"wa_sha256"` (after `whatsapp`) to all 23 packs (46 hashes).
- `tasks/scratch-d6c-hash.py` — the hashing/edit/validation script (untracked helper).
- Main `jrod-86/O-Board` working tree untouched (its pre-existing dirty state unchanged).

## Local commits
- `apk`: `0c76d0c` feat(store): add SHA-256 fingerprints to plugin-store.json (Decision 6c, local only)
- `stickers`: `1a29da8` feat(store): add SHA-256 + wa_sha256 fingerprints to catalog.json (Decision 6c, local only)

## Gates
- Files hashed: 2 APKs + 46 sticker zips = **48 total, 0 missing** (every `download`/`zip`/`whatsapp` URL resolved to a file present in the branch).
- Hashing: Python `hashlib.sha256` on checked-out files in temp worktrees `..\O-Board-branch-apk` / `..\O-Board-branch-stickers`; exact lowercase 64-hex.
- JSON validation: **PASS** — both files re-parsed with `json.load`; all 48 hash values match `^[0-9a-f]{64}$`; all original fields/keys preserved (per-field equality asserted); top-level keys unchanged.
- Diff verification: `git diff --stat origin/apk..apk` = plugin-store.json +3/-1 (the -1/+1 is a trailing-newline fix; original file had no final newline). `git diff --stat origin/stickers..stickers` = catalog.json +46/-0.
- Temp worktrees removed via `git worktree remove`; `git worktree list` clean; local branches `apk` and `stickers` retained. **No `git push` was run.**

## Key-name confirmation
- `PluginStore.kt` reads `"sha256"` per plugin (regex-validated `^[0-9a-f]{64}$`) — matches what was added.
- `StickerStoreActivity.kt` `StickerStore.catalog()` does **not** currently parse any hash field; `sha256`/`wa_sha256` are forward-looking data only (no app behaviour change).

## Unsure / follow-ups
- Sticker app code doesn't verify hashes yet; wiring `sha256`/`wa_sha256` into `StickerStore` download verification is a follow-up task.
- `plugin-store.json` trailing-newline addition is an intentional incidental fix.

## When Jarrod wants to publish (later, manually)
```
git push origin apk
git push origin stickers
```