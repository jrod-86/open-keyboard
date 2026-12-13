# Build Prep — App 3 (Keyboard Core) summary

- **Date:** 2026-12-13 · Branch: `jrod-86/O-Board` (worktree `C:\Users\jrodb\orca\workspaces\open-keyboard\O-Board`)
- **Type:** light, read-only prep. No source edits, no Gradle, no commits by this job.

## What changed (files)

- `tasks/prep-app3-keyboard-core-summary.md` (new, 95 lines) — Job 3b test plan (26 test cases,
  visibility-change list), Job 3c gate fix sites, Job 3d hardening notes.
- `tasks/build-prep-app3-keyboard-core-summary.md` (this file).

## Gates

- No build gates run (read-only job; Gradle deliberately not invoked).
- Verification instead: every `file:line` cited was re-read against this tree
  (TextShortcuts.kt, FancyText.kt, MyInfo.kt, SlashCommands.kt, SmsCodes.kt,
  ClipboardHistoryManager.kt 90–140/220–290, LatinIME.java 1070–1130/1365–1435,
  InputAttributes.java 56–65/130–138, SettingsValues.java 271–275,
  InputTypeUtils.java 47–61, Plugins.kt 40–79).

## Tests changed

- None. Plan only: new `KeyboardCorePrivacyTest.kt` (26 cases) + 5 minimal
  `private -> internal` changes (FancyText.kt:146 style setter; MyInfo.kt:171/196/207/217).

## Unsure about

- `docs/quality/keyboard-core-map.md` LOC figures are stale vs current tree
  (e.g. TextShortcuts 84 vs 96 lines) — cited line numbers are from the current tree, not the map.
- Whether to gate TextShortcuts/FancyText at the LatinIME call sites vs inside the objects
  (summary recommends call-site gating; needs Adversarial Review sign-off).
- Fixed-mask choice for the password paste chip (`"••••"` vs `"****"`) — cosmetic, needs Jarrod's pick.