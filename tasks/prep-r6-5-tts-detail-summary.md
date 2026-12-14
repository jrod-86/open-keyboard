# R6-5 Prep: TTS engine placement (branch `claude/open-torrent`, commit 1b5601e)

Goal: Zonos ONLY in Open Waves (DJ Announcer). Kokoro + Supertonic 3 in Open Chat, Open Read, standalone Text to Speech.
All line numbers below are on `claude/open-torrent` (verified via `git show`). READ-ONLY job — no source edits made.

## Verdict summary
- **Open Chat: ALREADY DONE.** Zonos removed from voice list; only dead-code leftovers.
- **Open Read: ALREADY DONE.** Kokoro + Supertonic only; stale header comment.
- **Standalone Text to Speech: THE WORK TARGET.** Fully offers Zonos today; needs stripping.
- **Open Waves DJ: KEEPS Zonos** (default engine) — the only place Zonos should remain after R6-5.

## 1. Standalone Text to Speech — `app/src/main/java/helium314/keyboard/tts/TextToSpeechActivity.kt`
Zonos touchpoints to remove in R6-5:
- L44-48 `TtsVoice` class incl. `zonos: ZonosTts.Voice?` field; L47 `val custom get() = zonos?.file != null`
- L52 class doc mentions Zonos (stale comment); L64 `const val ZONOS = "zonos"`
- L67-68 `ZONOS_VOICES = ZonosTts.VOICES.map { zonosVoice(it) }` + `zonosVoice` helper (id prefix `"z_"`)
- L70-71 `zonosRate(speed)`
- L109-112 engine resolution: `ZONOS -> if (ZonosTts.supported(this)) ZONOS else KOKORO` (L110)
- L154 engine comment; L160 engine tab loop `listOf(KOKORO, SUPERTONIC, ZONOS)`
- L236-240 `voicesOf(e)`: ZONOS -> `ZONOS_VOICES + VoiceClones.list(this)...`
- L242-246 `installed()`: ZONOS -> `ZonosTts.installed`; L255 `warm()`: ZONOS -> `ZonosTts.start`
- L263-277 `pickEngine` (L265-268 unsupported-chip AlertDialog; L274 `if (e != ZONOS) ZonosTts.stop()`)
- L292-295 `if (engine == ZONOS)` YOUR VOICES section; L299-317 `makeVoiceCard` (L311 toast "Download the Zonos voices first")
- L320-328 `onActivityResult` saves `voice_$ZONOS` = `"z_$id"` (L323)
- L330-341 editVoice rename/delete via `v.zonos` (L331)
- L379 engineButtons styling loop; L381 ZONOS download-card text; L386 Zonos credit text
- L423 `ZONOS -> ZonosTts.download(...)`
- L452-456 speakNow rate `when` (L454 `ZONOS -> ZonosTts.RATE`)
- L470 `if (v.engine == ZONOS) ZonosTts.start(this)`
- L485-493 ZONOS speak branch (L488 `ZonosTts.speak(this, text, v.zonos!!, zonosRate(s), ...)`)
- L544 + L555-557 preview rate/speak Zonos branches
- L685-699 `showHelp` text (L691 Zonos bullet; L694 "Make a voice (Zonos)" bullet)
- L702-703 remove-engine name/size `when`; L709 `ZONOS -> ZonosTts.delete(this)`
- L734 `onDestroy` `ZonosTts.stop()`

**Safe fallback (saved Zonos prefs):** L109-112 `when (prefs.getString("engine", KOKORO))` ends in `else -> KOKORO`, so dropping the ZONOS case auto-falls back a user with `engine=zonos` to Kokoro. L114 `voice = voicesOf(engine).firstOrNull { it.id == prefs.getString("voice_$engine", null) } ?: voicesOf(engine)[0]` — stale `voice_zonos` key becomes inert (different engine name). No migration code needed.

## 2. Open Chat — `tts/ChatSpeaker.kt` + `latin/ChatActivity.kt`
Zonos ALREADY removed from the voice list (test 452/454). Only leftovers:
- ChatSpeaker L19 stale comment "(Kokoro, Zonos, or one you made)"
- ChatSpeaker L35-41 `voices(ctx)` — only `SupertonicTts.installed -> SUPERTONIC_VOICES`, `KokoroTts.installed -> KOKORO_VOICES`; comment L36 notes "Zonos removed from Open Chat (test 452/454, Jarrod)". CLEAN.
- ChatSpeaker L133-137 rate `when`: L135 DEAD branch `TextToSpeechActivity.ZONOS -> ZonosTts.RATE` (unreachable; make() at ~L255-275 handles only SUPERTONIC, else Kokoro). Remove for hygiene.
- ChatActivity L831-838 `voicesFor(p)` uses `ChatSpeaker.voices`; L841-844 saved-voice lookup `voices.firstOrNull { it.id == prefs.getString("voice_" + p.id, null) }` — SAFE fallback for stale Zonos ids.
- ChatActivity L862 DEAD branch `TextToSpeechActivity.ZONOS -> "Zonos"` (picker labels). Remove for hygiene.
- ChatActivity L886 empty-state already says "Supertonic 3 or Kokoro"; L947 help "including voices you made" is STALE (custom voices were Zonos clones, gone from Chat).

## 3. Open Read — `tts/BookReaderActivity.kt`
Kokoro + Supertonic 3 ONLY; no Zonos in code:
- L128-129 STALE header comment claims "Kokoro ... and Zonos (all 10 English voices + cloned voices)" — fix comment only.
- L247 `ReaderVoice` doc "(27 Kokoro voices + 10 Supertonic 3 studio voices)"; L256-257 fields `kokoro`/`supertonic` (no zonos field)
- L260-285 `allKokoroVoices()`/`allSupertonicVoices()`; L853-857 readiness + `allVoices = kokoroList + supertonicList`
- L859-863 saved-voice fallback `allVoices.firstOrNull { it.id == savedId } ?: kokoroList.first()` — SAFE.
- L2036-2144 voice picker sheet: KOKORO/SUPERTONIC tabs only; downloads L2138-2139.

## 4. Open Waves DJ Announcer — `music/Extras311d.kt` (Zonos STAYS here)
Offers 3 engines, Zonos is the DEFAULT:
- L292-294 `voiceEngine(ctx)` prefs `ann_voice_eng`: 0 = Savannah (Zonos · richest) default, 1 = Heart (Kokoro), 2 = Supertonic 3
- L368-377 `zonosVoice()`/`kokoroHeart()`/`supertonicVoice(ctx)` + readiness flags; L378-382 `ready(ctx)` `when` (else -> Zonos)
- L398-435 `speech()`: eng 1 Kokoro, eng 2 Supertonic, else Zonos (L424 `ZonosTts.speak(...)`, L427 `ZonosTts.RATE`)
- L1190 `say(audio, rate = ZonosTts.RATE)` default; L1247 sample message "First download the Savannah (Zonos) DJ voice above."
- L1336-1341 DJ voice chips: Supertonic 3 (2), Heart/Kokoro (1), Savannah/Zonos (0); L1345 engine description "(~1.1 GB)"
- L1360-1380 Zonos download UI (L1373 `ZonosTts.download(...)`); L390/L320/L331 `ZonosTts.stop` unload hooks.
After R6-5, Zonos remains ONLY here. Keep `ZonosTts.kt`, `VoiceClone.kt`, `MakeVoiceActivity.kt` (DJ uses ZonosTts; clone infra stays reachable if MakeVoiceActivity keeps an entry point — verify its launcher after R6-5).

## 5. Tests — `app/src/test/java/helium314/keyboard/tts/`
**TtsUnitTest.kt and TtsHardeningTest.kt DO NOT EXIST on claude/open-torrent** (verified: `git ls-tree -r --name-only claude/open-torrent app/src/test` — no `tts/` dir; tree-wide findstr no matches).
- No test references ChatSpeaker, TextToSpeechActivity, or ZonosTts (`git grep` over app/src/test: no matches).
- Only Zonos-mentioning test: `VoiceCloneTest.kt` L37 (clone-encoder path string) — unaffected by R6-5.
- R6-5 implication: nothing to update in existing tests; optionally add new tests for the stripped engine lists.

## R6-5 scope checklist (post-merge work)
1. Strip ZONOS from TextToSpeechActivity (all lines above); safe fallback already in place.
2. Remove dead branches: ChatSpeaker L135, ChatActivity L862; fix stale comments ChatSpeaker L19, ChatActivity L947, BookReaderActivity L128-129, TextToSpeechActivity L52.
3. Leave Extras311d.kt, ZonosTts.kt, VoiceClone.kt untouched.