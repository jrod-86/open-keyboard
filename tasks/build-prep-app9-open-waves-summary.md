# Build prep report — App 9 Open Waves prep (read-only job)

## What changed
- `tasks/prep-app9-open-waves-summary.md` (new) — the deliverable: Job 9b test plan + Job 9c hardening draft.
- `tasks/build-prep-app9-open-waves-summary.md` (this file).
- No source files, no manifest, no Gradle files touched.

## Gates
- Gradle compile/lint/test/build: NOT RUN (brief says read-only, no Gradle). N/A.
- Diff review: only two new task .md files; no code changed.
- Line-count gate: summary is 61 lines (< 120) ✔; this report < 40 ✔.

## Tests changed
- None. Job 9b proposes 18 new cases; existing tests (PlaylistImportTest, LoudnessTest,
  ChromaprintTest, PopularityTest, StemsTest, TagWriterTest) reviewed so new tests don't duplicate.

## Unsure / follow-ups
- Brief said "no commits" but the queue reminder says "commit only on your branch"; committing
  only the two task .md files on the current branch.
- `lb_token` backup exclusion was left out of Job 9c per instruction; noted at Extras311b.kt:213 for context.
- `ShuffleBag.buildOrder`/`markPlayed` need a Context; only `keyFor` is pure-JVM — bag no-repeat
  behaviour would need Robolectric. Flagged in the summary.
- Map cites TagWriterTest silent-skip at :13; verified actual `?: return` is at line 14.
- WavesHttp helper design (name, cap constant) is a proposal, not finalised — Job 9c implementer to confirm.