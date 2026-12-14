# Round 6 Prep — Jobs 3–6 findings (branch jrod-86/O-Board, 2026-12-14)

Read-only mapping; no source edited. Paths relative to `app/src/main/java/helium314/keyboard/` unless noted.

## Job 3 — "Write for me" fails on 2nd/3rd tries

### Call chain (same on every try — there is no special first-run path)
1. `latin/AiWriter.kt:112-134` `start()` → `anyDownloaded` check L113, `autoMic=true` L121, `startActivity(AiWriterActivity, FLAG_ACTIVITY_NEW_TASK)` L123.
2. `AndroidManifest.xml:174-181`: AiWriterActivity process=`:chat`, `taskAffinity=""`, **no launchMode** → standard, fresh instance every launch. `job` field per-instance (`AiWriterActivity.kt:33`), so the L120 guard only swallows taps within one activity session.
3. `AiWriterActivity.kt:119-151` `startWriting()`: L120 `if (job?.isActive == true) return` (silent, no feedback); L133-140 `job = scope.launch { withContext(Dispatchers.Default) { runCatching { AiWriter.write(...) }.getOrNull() } }`.
4. `AiWriter.kt:175-178` `write()` → `WritingTools.generate(ctx, system, prompt, 400, onPiece)`; talk-box `write()` does NOT check/set `busy` (only `launch()` L182-184 does).
5. `WritingTools.kt:187-188` generate → `generateFor` L190-214: L161 `remote = !processName.contains(':')` → in `:chat` remote=**false** → local engine L201-213 (`engine.startFresh` L204-209; `finally scheduleUnload(ctx)` L212).
6. `AiWriterActivity.kt:153-159` `insert()`: L157 `AiWriterHandoff.write(this, text, "", text)`; L158 `finish()`.
7. `AiWriterHandoff.kt:24-39` write: tmp file → `renameTo(target)` atomic; consume L42-64 claims via rename L48-49, stale-discard >5 min L53, `claim.delete()` finally L62.
8. IME `latin/LatinIME.java:443` `onStartInput` → `onStartInputViewInternal` L849: L1007 `getCurrentInputConnection()`; L1010 `AiWriterHandoff.consume(this)`; L1011-1014 `Plugins.setPending` + `rememberForUndo`; L1015 `deliverPending(pluginIc)` — **unconditional**, not nested in `if (handoff != null)`; L1016-1019 resync.
9. `latin/Plugins.kt:171-177` `deliverPending`: `val text = pending ?: return false; ic ?: return false; pending = null; ic.commitText(text, 1); return true` — if `ic==null`, pending is RETAINED and delivery deferred.

### Root-cause hypotheses (ranked)
- **H1 (top): InputConnection null at handoff time.** When talk box `finish()`s, `getCurrentInputConnection()` (LatinIME.java:1007) can be null; `Plugins.kt:173` returns false before clearing `pending` while the handoff file is already claimed+deleted (AiWriterHandoff.kt:48-49,62). Text lands late on the next `onStartInputViewInternal` into whatever field is focused then — looks like the write "failed"/went to the wrong place on tries 2/3.
- **H2: local-engine reload/unload race.** After try #1, `scheduleUnload(90_000)` (WritingTools.kt:212, L646-652) unloads the model; try #2/#3 inside/outside the window pay full reload. Under memory pressure the engine throws (test-203 comment WritingTools.kt:220-223) → `runCatching{}.getOrNull()` null (AiWriterActivity.kt:135-139) → "Couldn't write that. Please try again." L141-144. Also null if active model missing L202 or damaged download L203.
- **H3: silent tap-swallow.** `AiWriterActivity.kt:120` returns with zero feedback while a job is active.
- **H4: WriterService busy only affects IME-process callers** (voice/slash: WriterService.kt:58, WriterClient ask L184; `AiWriter.busy` set only in `launch()` L184). Talk-box path never consults it — not the cause, but can collide if both used.
- **H5: undo-pill clobber.** `rememberForUndo("", text)` per try overwrites prior pill; `undo()` fails "Can't undo now" if text changed since (WritingTools.kt:672-683).
- RULED OUT: launchMode reuse (standard → fresh instance); cross-launch job guard (per-instance L33); timeout mismatch (both 180 s).

## Job 4 — Shuffle/Repeat + DJ Announcer

### DJ Announcer trigger — exact line
- `music/MusicService.kt:121` `if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) Announcer.songStarted(this@MusicService, mediaItem?.mediaId?.toLongOrNull())` inside `onMediaItemTransition` L106-128. Second REPEAT-guarded resume-spot block L123-127 (test 311).

### Every Shuffle/Repeat toggle/sync site
- `music/MusicActivity.kt`: `play()` L244-255 (L249 `c.shuffleModeEnabled = isShuffled`; ShuffleBag.prepare L253 / clearActive L257); `playRadio` L286-287 (BOTH→OFF); `playPodcast` L309-310 (BOTH→OFF); `playAudiobook` L340-341 (BOTH→OFF); now-playing shuffle toggle L1255-1256; repeat cycle L1272-1276 (L1274 OFF→ALL→ONE→OFF; L1275 `c?.repeatMode = next`); PlayShuffle L716-719.
- `music/MusicService.kt`: `onShuffleModeEnabledChanged` L141-146 (L143 `ShuffleBag.applyForCurrentQueue`); `onRepeatModeChanged` L147 (prefs only); persist L266-267; restore L283-284.
- `music/SessionLook.kt` (phone pop-up / Android Auto): REPEAT command L70, button L76-79, registered L86, cycle L94-97. `music/Extras311c.kt:237` session-command wiring.
- `music/Crossfader.kt`: L55 `repeatMode == REPEAT_MODE_ONE` → skip crossfade advance (2000 ms); L130 `getNextWindowIndex(idx, REPEAT_MODE_OFF, true)`.
- `music/ShuffleBag.kt`: MAX_BAG_SIZE 300 L17; `markPlayed` L127-142 (called from MusicService L108-110 when shuffle on); bag reset on full cycle L136-138; boundary-repeat avoidance swap L81-84; `applyPending` L108-114.

### Why Repeat might not repeat cleanly
1. Three entry points force `repeatMode = OFF`, wiping user-set repeat (MusicActivity L286-287, L309-310, L340-341).
2. REPEAT-reason transitions skip DJ Announcer (L121) and resume-spot (L123-127) but still run save/leveler/Radio.topUp/Stems (L114-120).
3. REPEAT_MODE_ALL + shuffle: `markPlayed` accumulates until full cycle (ShuffleBag L127-142, reset L136-138) — boundary repeats possible; avoidance swap only covers one boundary (L81-84).
4. REPEAT_MODE_ONE + crossfade: Crossfader.kt:55 early-returns, changing timing behaviour.
5. `MEDIA_ITEM_TRANSITION_REASON_SEEK` never referenced anywhere in `music/` (zero hits) — manual next runs AUTO-style side paths (markPlayed, save, topUp).
6. No mutual-exclusion logic exists: shuffle ON + repeat ALL coexist by design; the requested exclusion is not implemented.

## Job 5 — TTS engine placement

### Current branch (jrod-86/O-Board)
- (a) **Open Waves DJ — offers BOTH Zonos AND Kokoro**: `music/Extras311d.kt:1289-1290` chips "Savannah (Zonos)" (voiceEng==0) / "Heart (Kokoro · Low battery)" (voiceEng==1); engine pick L388 `val useKokoro = voiceEngine(ctx) == 1` (Kokoro L394-399, Zonos L402-405); pref `ann_voice_eng` comment L292; download blocks L1298-1314 (Zonos) / L1320-1336 (Kokoro). ⚠ Contradicts goal "Zonos only in DJ".
- (b) **Open Chat — Kokoro + Zonos (+ cloned Zonos voices)**: `tts/ChatSpeaker.kt:38-41` voice list straight from TTS tile; rate L136; speak L259-264 (`ZONOS` → `ZonosTts.speak` L260, else Kokoro L262-264). `latin/ChatActivity.kt:783` engine label; L805 dialog text.
- (c) **Open Read — Kokoro ONLY**: `tts/BookReaderActivity.kt` ReaderVoice kokoro-only L212-231; gate "Download Kokoro voices first" L793-795; "⚡ N offline Kokoro voices" L1586; download UI L1597-1619; workers L399-457 (`KokoroTts.generateAt` L453). Zonos appears ONLY in stale header comment L127 — not offered.
- (d) **Standalone TTS — Kokoro + Zonos**: `tts/TextToSpeechActivity.kt` `TtsVoice(kokoro, zonos)` L46; ids L61-62; default `engine = KOKORO` L85; engine-offer loop L147-153; help "• Two engines" L636-640.

### claude/open-torrent (unmerged) — adds Supertonic 3
- `tts/TextToSpeechActivity.kt`: rate switch L544-546; speak switch L555-561 (`SUPERTONIC -> SupertonicTts.generate(this, v.supertonic!!, hello, speed = 1.0f, maxThreads = 4)` L560); help "Three engines" L688-694; delete L709-711. New `tts/SupertonicTts.kt` exists only there.

### Goal-vs-current gaps
Goal: Zonos ONLY in DJ; Kokoro + Supertonic 3 in Open Chat, Open Read, TTS. Currently violated: TTS tile offers Zonos (L147-153); Open Chat offers Zonos (ChatSpeaker L259-264); DJ also offers Kokoro (Extras311d L1290); Supertonic 3 absent from jrod-86/O-Board entirely (merge from claude/open-torrent required first).

## Job 6 — Remove Voice Commands (keep Voice Typing + punctuation 100%)

### Voice-commands references (complete)
- `voice/VoiceCommands.kt` (~131 lines): commands side — `Action` enum L6, `Command` L12, commands list L13-22 (vc_punctuation L14 … vc_write L21), `isOn` L25 (`Plugins.isOn("voice_commands") && Plugins.isOn(id)`), actions map L32-44, `action()` L46-51 (gate L46), `Edit` sealed L54-57, rewrites L62-66, `edit()` L68-79, trailing-send L82-88. **Punctuation — KEEP**: marks L91-103, markRegex L104-106, `punctuate()` L118-131.
- `voice/VoiceInputController.kt`: command branches — chat-box trailing-send L485-490, `VoiceCommands.edit` L492-496, `VoiceCommands.action` L497-502, `saidSend || endsWithSend` L514-515, `runAction(SEND)` L523, `runAction` L596-638, `runEdit` L640-693. **Punctuation — KEEP**: L516 `VoiceCommands.punctuate(VoiceSpelling.apply(heard, ...))`; formatStreaming L691/L693 call `punctuate`.
- `latin/Plugins.kt:27` built-in `Plugin("voice_commands", "Voice commands", ...)` — the master switch entry.
- `settings/screens/PluginsScreen.kt:88-96`: per-command switch rows (block L91-95 gated on `it.id == "voice_commands"`).
- `latin/AiWriter.kt:301` `fromVoice` gate depends on `VoiceCommands.isOn("vc_write")`.
- Test `app/src/test/java/helium314/keyboard/voice/VoiceUnitTest.kt`: setUp sets master + all 8 vc_* (L31-33); COMMAND tests to remove/adjust — action L38-76, edit L80-125, trailing-send L129-143; **PUNCTUATION tests KEEP** L147-178 (comma L147-150, new line L152-159, longest-phrase L161-167, brackets L169-172, capitalisation L174-178); unaffected VoiceSpelling/VoiceModel/VoicePrefs L182-265.
- ZERO VoiceCommands refs: `VoiceEngine.kt`, `VoiceSetupActivity.kt`, `VoiceSpelling.kt`, `VoiceModels.kt` — mic→ASR voice typing itself untouched.
- `res/`: NO voice-command strings (all Compose). Voice-typing strings only: strings.xml:358, strings-talkback-descriptions.xml:53, strings_openkeyboard.xml:9/11. No res/ work needed.

### Critical caveat
- `punctuate()` is gated by `isOn("vc_punctuation")` (VoiceCommands.kt:25, used L119), which requires BOTH master `voice_commands` AND `vc_punctuation` plugin entries. If the removal deletes the master plugin (Plugins.kt:27) without refactoring, punctuation silently dies. Refactor must keep an `isOn` path for `vc_punctuation` (or drop the gate); keep the punctuation tests green.