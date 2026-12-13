# Prep: App 4 (Voice Typing) — Job 4b test plan & Job 4c hardening drafts

Light, read-only prep. Sources read: `docs/quality/voice-map.md`, all five listed voice files, and
`VoiceInputController.kt:260-450` (+ companion :681-692, `writeWav` :257-265, `SampleBuffer` :668-679).
All line numbers verified against this tree (branch `jrod-86/O-Board`, 2026-12-13).

## Job 4b — Safety-net unit tests (`app/src/test/java/helium314/keyboard/voice/VoiceUnitTest.kt`)

### Testable surfaces (all public today)
- `VoiceCommands.action(sentence)` — `VoiceCommands.kt:45-49`. Normalizes (lowercase, strip non-letters,
  collapse spaces) then exact-matches the `actions` map (:31-42); gated by `Plugins.isOn`.
- `VoiceCommands.edit(sentence)` — `:66-75`. `replaceCmd` regex (:57) "change/replace X to/with Y"
  (X ≤ 4 words, ≤ 40 chars), `rewriteCmd` (:63) + `rewrites` map (:58-62).
- `VoiceCommands.endsWithSend` / `withoutSend` — `:80,83` (`trailingSend` regex :78).
- `VoiceCommands.punctuate(text)` — `:111-130`: spoken marks → symbols (`marks` :86-95, longest-first
  `markRegex` :96-98), space tidying (:125-126), capitalisation after `.!?`/newline (:108,128).
- `VoiceSpelling.apply(text, region)` — `VoiceSpelling.kt:68-81`: US→region maps (:22-64),
  case handling (ALL-CAPS / Title / lower) (:75-79). `EnglishRegion` enum flags `:8-17`.
- `VoiceModel.url(fileName)` — `VoiceModels.kt:40` (pure). `isInstalled` :41 and `VoicePrefs` :58-90
  need a `Context` → Robolectric (`RuntimeEnvironment.getApplication()`).
- `VoiceSetupActivity`: only `hasMic(ctx)` (:278-279, trivial) and private top-level `download()`
  (:282-325) — no other pure helpers worth testing.
- `VoiceInputController.writeWav(file, pcm)` (:257-265) — WAV header builder; testable if made
  `internal`/extracted. `SampleBuffer` (:668-679) is `private class` — optional test target.

### Minimal `private -> internal` visibility changes (only if those tests are wanted)
1. `VoiceSetupActivity.kt:282` — `private suspend fun download(...)` → `internal` (lets a test drive
   redirect/size/hash logic against a local `MockWebServer`/`HttpURLConnection` fake). Optional.
2. `VoiceInputController.kt:257` — `private fun writeWav(...)` → `internal` (or extract the 44-byte
   header build to a top-level `internal fun` so no IME instance is needed). Optional.
3. Nothing else is required: `VoiceCommands`, `VoiceSpelling`, `VoiceModel.url`, `VoicePrefs` are
   already public. `Plugins.isOn(id)` (`Plugins.kt:66-70`) returns `true` for built-in ids when its
   `prefs` is null (uninitialised), so `action`/`edit`/`punctuate` work in a plain JUnit JVM with no
   Android mocking. Caveat: shared-JVM test pollution if another test calls `Plugins.init` first —
   either run voice tests with default plugin state asserted, or use Robolectric + `Plugins.set`.

### Concrete test cases (18)
1. `action("delete that") == DELETE_THAT`; `action("Delete That.") == DELETE_THAT` (case/punct-insensitive).
2. Mis-hearings map to DELETE_THAT: `"delete it"`, `"the lead that"`, `"deleted that"` (`:35-37`).
3. `action("send") == null` (only "send message" family sends — test 222 rule, `:38-39`);
   `action("send message") == SEND`; `action("please send message now") == null` (whole-sentence match).
4. `action("stop listening") == STOP`; `action("clear everything") == CLEAR_ALL`.
5. `action("I went to the store today") == null` (ordinary sentence never triggers a command).
6. `edit("change dinner to lunch") == Replace("dinner","lunch")`; `edit("replace colour with color")`
   likewise; quotes/commas trimmed from groups (:71).
7. `edit("change the big red apple to a pear") == null` (>4-word X rejected, :72).
8. `edit("make that shorter") == Rewrite("Shorter")`; `edit("make it a bit more friendly") == Rewrite("Friendlier")`.
9. `edit("make that dancing") == null` (unknown rewrite label, :69).
10. `endsWithSend("hey there send") == true`; `withoutSend("hey there send") == "hey there"`;
    `endsWithSend("send me the report") == false` (send not trailing).
11. `punctuate("hello comma world") == "hello, world"`; `"new line" → "\n"`; `"near line"/"knew line"`
    mis-hearings also become newlines (:89).
12. `punctuate("wow exclamation mark")` yields exactly one `"!"` (longest-phrase-first ordering, :85-95).
13. `punctuate("open bracket hi close bracket")` → `" (hi)"`-style spacing (:115-117);
    `punctuate("hello. world")` → `"hello. World"` (capital after sentence end, :128).
14. `VoiceSpelling.apply("my favorite color", UK) == "my favourite colour"` (both maps, :73).
15. `apply("my favorite color", US) == same` (US short-circuit, :69); `apply("favorite color", CA) ==
    "favourite colour"` but `apply("realize", CA) == "realize"` (CA: our=true, ise=false, :9-16).
16. Case preservation: `apply("COLOR", UK) == "COLOUR"`, `apply("Color day", UK) == "Colour day"` (:75-79).
17. `VoiceModel.LIVE_NEMOTRON.url("tokens.txt")` starts with `https://huggingface.co/` and ends with
    repo + filename (`VoiceModels.kt:40`); same for PARAKEET_EN.
18. Robolectric: `VoicePrefs` defaults — noiseReduction `true` (:74), callMic `false` (:78),
    keepRecording `false` (:82), region `US` (:87-88), `lastRecording` path = `cacheDir/voice/last-recording.wav` (:84);
    plus `writeWav` header sanity if made internal: RIFF size = 36+pcm.size, 16 kHz mono 16-bit (:260-264).

## Job 4c — Security & reliability hardening

### 1. `VoiceSetupActivity.download()` — `VoiceSetupActivity.kt:282-325`
- **Redirect scheme check — `:299-301`.** After `url = URL(url, conn.getHeaderField("Location"))`
  (:300), validate `url.protocol == "https"`; reject `http://`, `ftp:`, `file:`, `mailto:` etc.
  (throw `IllegalStateException` → caught at :158-159 and shown as "Download failed: …"). Today any
  scheme is accepted and the manifest allows cleartext app-wide (`AndroidManifest.xml:40`).
- **Size cap — read loop `:305-320`.** Add a per-file cap constant (suggest `MAX_FILE_BYTES =
  1_500_000_000L`, 1.5 GB; largest real file is well under this) and count bytes written in the
  loop (:309-312), aborting with an error if exceeded. Optionally also sanity-check
  `conn.getContentLengthLong()` before streaming. Note progress is cumulative vs `approxMb` estimate
  (:284,313) — a cap throw leaves the `.part` file behind (:290), which is fine: next attempt
  overwrites it (`renameTo` only on success, :322).
- **SHA-256 — optional/pluggable only.** Verified: `VoiceModels.kt` has **no** hash fields (enum at
  :8-36 carries title/description/repo/files/approxMb/license only). Do NOT fabricate hashes: the
  URLs track `resolve/main` (branch tip, `VoiceModels.kt:40`), so file contents can change without
  a new app build — pinned hashes would require commit-pinned URLs first (pattern:
  `MadladTranslator.kt:25` pins a commit). Recommended shape: add `val sha256: String? = null` to
  `VoiceModel` (:8-14), compute `MessageDigest` while streaming (:305-320), verify only when
  non-null, and document that pinning waits for real download measurement.

### 2. Mic-error busy-spin — `VoiceInputController.kt:360-361`
`val n = record.read(chunk, 0, chunk.size); if (n <= 0) continue` spins until the 30 s silence
timeout (:408-411; `SILENCE_TIMEOUT_MS = 30_000L` at :684). Fix: count consecutive non-positive
reads (or specifically negative codes `AudioRecord.ERROR_INVALID_OPERATION` -3, `ERROR_BAD_VALUE`
-2, `ERROR_DEAD_OBJECT` -6, `ERROR_INVALID_ADDRESS` -4); after N consecutive (suggest 10 ≈ 1 s of
100 ms chunks, `chunk` size at :322) break out and `main.post { stop() }` with a toast, mirroring
the silence-timeout path (:409). Distinguish `n == 0` (transient) from `n < 0` (error) if desired.
Break must flow through the existing `finally` (:427-447) so `record/stream/vad/suppressor` release
and `VoiceEngine.end()` still run — they already do for any loop exit.

### 3. Incognito vs "keep my last recording" — `VoiceInputController.kt:366-367, 433`
Today `keep` is created whenever the pref is on (:327) and written in `finally` (:433), regardless of
incognito. Cleanest single-point fix: gate the creation at `:327` —
`val keep = if (VoicePrefs.keepRecording(ime) && !incognito) ByteArrayOutputStream() else null` —
which automatically skips both the capture loop (:366-367) and the write (:433).
Incognito source: established pattern is `Settings.getValues().mIncognitoModeEnabled`
(`SettingsValues.java:159,273` — covers both the always-incognito pref and per-field `noLearning`;
used the same way in `GestureDataGathering.kt:176`). Pref-only alternative:
`Settings.get(ime).getBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false)` (`ToolbarUtils.kt:55`) —
misses field-level incognito, so prefer `Settings.getValues()`.

### Edge cases / callers affected
- `download()` errors are user-facing: caught at `VoiceSetupActivity.kt:156-163`, `.part` files and
  `VoiceEngine.release()` (:324) behaviour unchanged; progress callback stays on `Dispatchers.Main` (:316).
- Redirect check: Hugging Face CDN redirects are HTTPS today, so rejection is safe; it is defence in
  depth against `usesCleartextTraffic="true"` (`AndroidManifest.xml:40`).
- Busy-spin fix: no caller changes — `listen()` returns via the existing paths; the toast/stop keeps
  UX identical to the silence timeout. Chime-wait `Thread.sleep` (:285) is unaffected.
- Incognito gate: an already-saved recording stays on disk until the next non-incognito session
  overwrites it (:433) or the toggle is switched off (`VoiceSetupActivity.kt:213` deletes it). The
  share button (:227-236) may therefore still share a pre-incognito file — acceptable (internal
  cache, `res/xml/media_paths.xml:6`, `exported=false`). Voice auto-start paths (Chat hands-free,
  `LatinIME.java:999-1003`) can run in fields with per-field incognito — another reason to use
  `SettingsValues.mIncognitoModeEnabled` rather than the pref alone.