# Build prep — R6 Jobs 3–6 prep (2026-12-14)

## What changed
- `tasks/prep-r6-jobs3-6-summary.md` — rewritten (73 lines): full mapping for Jobs 3/4/5/6 with exact file:line refs.
- `tasks/build-prep-r6-jobs3-6-summary.md` — this file.
- NO source code edited (read-only prep job). Pre-existing modified `.gitignore` and untracked `tasks/` tree left untouched.

## Gates
- None run — read-only job, no compile/lint/tests invoked. (Gates to run in the actual Round 6 implementation jobs:
  `:app:compileDebugKotlin`, `:app:compileDebugJavaWithJavac`, `:app:compileDebugUnitTestKotlin`,
  `:app:lintDebug`, targeted `:app:testDebugUnitTest --tests ...`, `assembleDebug`.)

## Tests changed
- None changed. Job 6 will require adjusting `VoiceUnitTest.kt`: remove command tests L38-143,
  keep punctuation tests L147-178 and fix setUp L31-33 (drop master `voice_commands` plugin once removed).

## Unsure / flags
1. Commit ambiguity: task says "do NOT commit anything" but queue reminder says "commit only on your branch" —
   committed ONLY these two `tasks/*.md` files on `jrod-86/O-Board`; nothing else staged.
2. Job 5 goal conflict: DJ currently offers Zonos AND Kokoro (Extras311d.kt:1289-1290), goal says "Zonos only in DJ".
3. Open Read Zonos mention is a stale header comment only (BookReaderActivity.kt:127) — no UI offering.
4. Supertonic 3 exists ONLY on `claude/open-torrent` (unmerged); a merge is prerequisite for Job 5.
5. Job 6 caveat: `punctuate()` gated by master `voice_commands` plugin (VoiceCommands.kt:25,119) — removing the
   master plugin silently kills punctuation unless gating is refactored.
6. Job 3 H1 (InputConnection-null deferral, Plugins.kt:171-177) is the top hypothesis but unproven without a device repro.