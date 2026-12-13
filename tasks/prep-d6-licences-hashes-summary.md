# Prep D6 — Licences and Checksums (READ-ONLY prep, 2026-12-14)

Sources: tasks/DECISIONS-JARROD.md item 6; code inspection; HF API + model-card fetches
(kept in tasks/scratch-d6-*.json / .md for reference). No source code edited, no Gradle, no push.

## 6a Nemotron voice model

- HF repo ID (runtime download): `csukuangfj/sherpa-onnx-nemotron-speech-streaming-en-0.6b-int8-2026-01-14`
  (VoiceModels.kt:29-30; URL builder `https://huggingface.co/$repo/resolve/main/$fileName` at VoiceModels.kt:45).
- Upstream NVIDIA model page: `nvidia/nemotron-speech-streaming-en-0.6b`.
- **Licence CONFIRMED: NVIDIA Open Model License Agreement** — NOT the newer "Nemotron Open Model License".
  Evidence: upstream model card front-matter `license_name: nvidia-open-model-license` and its
  "License/Terms of Use" section (model-card lines 222-223, saved to tasks/scratch-d6-nemotron-upstream-readme.md):
  URL https://www.nvidia.com/en-us/agreements/enterprise-software/nvidia-open-model-license/
  The csukuangfj fork's own card declares no licence (HF API cardData empty — tasks/scratch-d6-nemotron-api.json),
  but it states "This model is from nvidia/nemotron-speech-streaming-en-0.6b".
- Existing text already close: VoiceModels.kt:28 description = "Credit: NVIDIA, NVIDIA Open Model License."
- **Pre-download notice insertion point:** VoiceSetupActivity.kt lines **195-207** — the per-model
  `models.forEach { model -> Column(...) }` block inside the "2. Download voice typing" card (lines 175-239).
  Title Text :197-200, `Text(model.description, ...)` :201, progress :202-204. This sits ABOVE the
  Download button (:219-236), so adding "Licensed by NVIDIA Corporation under the NVIDIA Open Model
  License Agreement" + link there satisfies "before download". Parakeet model (CC-BY-4.0, VoiceModels.kt:36-37)
  shares the same block.

## 6b Zonos bundle

- Upstream engine source: https://github.com/Zyphra/ZONOS3-Mini at commit `96d9e0ec1e39083ed336ac78f24e3dbc93721c0f`
  (per third_party/zonos3/README.md). Weights: https://huggingface.co/Zyphra/ZONOS3-Mini (HF API confirms
  `license: apache-2.0`, tasks/scratch-d6-zonos-api.json; ZonosTts.kt header: "weights Apache-2.0, runtime MIT").
- Upstream licence status (verified via raw fetch of the pinned commit):
  - `LICENSE` at repo root = **MIT** (engine/runtime), NOT Apache-2.0.
  - `NOTICE` exists and lists third-party components (1. Mini-SGLang MIT, 2. NVIDIA NeMo-text-processing
    Apache-2.0, ...) with full texts claimed in upstream `third_party/licenses/`.
- What O-Board already bundles: third_party/zonos3/{LICENSE-MIT.txt, NOTICE.txt, README.md,
  textnorm-LICENSE, textnorm-NOTICE.txt}. NOTE: bundled NOTICE.txt points at `third_party/licenses/`
  but that dir does NOT exist in O-Board (full texts not vendored) — separate follow-up.
- **Missing piece for 6b:** the Apache-2.0 text covering the downloaded model WEIGHTS.
  Recommended placement: `third_party/zonos3/LICENSE-Apache-2.0.txt` (Apache-2.0 full text, copyright
  Zyphra, Inc., model repo commit d2d142a86b1e6aeb4252679673c86ecd86177bf8) + a one-line NOTICE.txt
  addendum. Upstream has no standalone Apache-2.0 file to copy — use the canonical Apache-2.0 text.
- Zonos weights already have hardcoded SHA-256 in ZonosTts.kt (backbone-ptq.gguf 66fceb6d...,
  zac-keep2.gguf 834e5b70..., pinned HF commit) — NOT part of 6c.

## 6c SHA-256 inventory

| Store | Files needing hashes | Sizes | sha256 status |
|---|---|---|---|
| origin/apk:plugin-store.json | 2 APKs: raw.githubusercontent-style `https://github.com/jrod-86/open-keyboard/raw/apk/OpenKeyboard-plugin-installer.apk` + `.../OpenKeyboard-plugin-hello.apk` | ~1 MB each (~2 MB) | no sha256 fields anywhere |
| VoiceModels.kt | 8 files: 2 models x {encoder.int8.onnx, decoder.int8.onnx, joiner.int8.onnx, tokens.txt} on `.../resolve/main/` | Nemotron 633 MB + Parakeet 661 MB (~1.26 GB) | `sha256 = emptyMap()` at :19 for both models |
| origin/stickers:catalog.json | 23 packs x zip (`https://raw.githubusercontent.com/jrod-86/open-keyboard/stickers/<id>.zip`) + 23 WA zips (`<id>-wa.zip`) = 46 downloads; icons/previews optional | zip total 1273.2 MB (~1.24 GB); WA sizes not in catalog | no sha256 fields anywhere |

- URL builders: plugins from plugin-store.json `download` fields; stickers from StickerStoreActivity.kt:94
  (`BASE` raw.githubusercontent.com/.../stickers/) + :104 (`zipUrl = BASE + p.getString("zip")`).
- **Grand total to hash: 56 files, ~2.5 GB.** Batch plan: stream each download through sha256 once
  (voice files already stream via VoiceSetupActivity.copyWithCapAndHash MAX 1.5 GB, :304-340; verification
  hook `expectedSha256 = model.sha256[name]` at :381 is wired and tested — docs/quality/voice.md).
- Branch changes prepared locally only; Jarrod pushes (per DECISIONS-JARROD.md 6c).

## Uncertainties
- "Nemotron Open Model License" exists for other NVIDIA models but is NOT what this speech model page names.
- Whether to also hash sticker icons/previews is a scope call for Jarrod (46 zips are the minimum set).