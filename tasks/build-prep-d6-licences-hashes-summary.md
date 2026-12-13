# Build prep — D6 Licences and Checksums (research only)

## What changed
- tasks/prep-d6-licences-hashes-summary.md (new — the 6a/6b/6c research output, 61 lines)
- Reference scratch files (untracked, not committed): tasks/scratch-d6-{plugin-store,catalog,
  nemotron-api,parakeet-api,zonos-api,nemotron-readme,nemotron-upstream-api,
  nemotron-upstream-readme,zonos-upstream-LICENSE.txt,zonos-upstream-NOTICE.txt}

## Gates
- READ-ONLY: no source edits, no Gradle, no push — satisfied.
- 6a licence question: RESOLVED — upstream nvidia/nemotron-speech-streaming-en-0.6b model card
  names the NVIDIA Open Model License Agreement
  (https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-open-model-license/),
  not the Nemotron Open Model License.
- 6b: upstream Zyphra/ZONOS3-Mini root LICENSE is MIT (engine); NOTICE exists; NO standalone
  Apache-2.0 file upstream — canonical Apache-2.0 text must be added for the weights
  (weights are Apache-2.0 per HF API). Recommended path third_party/zonos3/LICENSE-Apache-2.0.txt.
- 6c inventory: 56 files (~2.5 GB) need hashes — 2 plugin APKs (~2 MB, apk branch),
  8 voice model files (~1.26 GB, VoiceModels.kt sha256=emptyMap()), 46 sticker zips (~1.24 GB,
  stickers branch). Zonos weights already hashed in ZonosTts.kt (excluded).
- Pre-download notice point: VoiceSetupActivity.kt:195-207 (per-model Column, above Download button).

## Tests changed
- None (read-only prep job; no code touched).

## Unsure
- Whether sticker icons/previews should also be hashed (minimum set = 46 zips).
- Bundled third_party/zonos3/NOTICE.txt references third_party/licenses/ which does not exist in
  O-Board — separate follow-up, outside 6b scope.
- Working tree has many pre-existing untracked files; only the two prep summaries were committed.