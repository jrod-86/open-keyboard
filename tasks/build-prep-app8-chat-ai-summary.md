# Build report — App 8 (Chat & Offline AI) light prep

## What changed
- `tasks/prep-app8-chat-ai-summary.md` (new, 64 lines): Job 8b test plan (18 test cases, 3 minimal
  visibility changes) + Job 8c hardening drafts (F1/F2/F3/F6/F7/F10 with exact file:line, plus F4/F8/F5
  deferral notes).
- This report (new).
- No source files modified; no Gradle run; no source commits.

## Gates (per job spec: LIGHT READ-ONLY — none required)
- Compile / lint / unit tests / assembleDebug: **not run** (job forbids Gradle; nothing to compile).
- Deliverable length check: summary is 64 lines (< 120 line cap) — PASS (manual count).

## Tests changed
- None. This job produces plans only; test cases are drafted for Job 8b, not implemented yet.

## Unsure / flags
- F10: excluding `filesDir/chat/` from Android backup needs a privacy decision first — the app already has
  its own backup/restore in `settings/`; confirm whether chats should be excluded from cloud backup.
- F1: `usesCleartextTraffic="true"` is an app-wide flag (music/lyrics/voice may depend on it); flagged for
  an app-wide audit rather than fixing here.
- F4: moving `AiWriterActivity` to `:chat` deferred — `AiWriter` undo state and `WritingTools` objects live
  in the IME process; needs shared-state investigation before any move.
- Pre-existing uncommitted `.gitignore` modification in the working tree was left untouched (not ours).

## Commit
- Branch `jrod-86/O-Board`; committed only the two task .md files, message
  `tasks: App 8 light prep — Chat & offline AI test plan & hardening drafts (read-only)`
  (matches App 6/7 convention; `prep-app8-chat-ai-report.txt` left untracked).