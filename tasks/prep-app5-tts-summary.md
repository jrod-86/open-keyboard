# App 5 (TTS & DJ Announcer) — Light Prep: Job 5b test plan & Job 5c hardening drafts

Read-only investigation. Sources: `docs/quality/tts-map.md`, `tts/Pronounce.kt`, `tts/KokoroTts.kt`,
`tts/ZonosTts.kt`, `tts/VoiceClone.kt`, `music/Extras311d.kt:530-590`. No source files changed, no Gradle run.

## Job 5b — Safety-net unit tests (`TtsUnitTest.kt`)

### Testable surfaces

**Pronounce.kt** — public: `say` (:64), `ordinal` (:82), `writeExtraLexicon` (:34), `prepare` (:47), `soundOut` (:209).
Private: `cleanup` (:49), `numbers` (:110), `decimal` (:153), `fixWords` (:161), `withEnding` (:174), `year` (:94), `plain` (:101).
`prepare(text, known)` is the end-to-end entry covering cleanup→numbers→fixWords→soundOut, so most cases need **no
visibility change**. Existing `PronounceTest` covers only `say(101)`, `ordinal(21)`, `say(1234)` + printed samples.

**VoiceClone.kt** — public & already tested: `tidy` (:251), `resample` (:267) (don't duplicate). Public & untested:
`rms` (:292), `FloatList` (:295-298). JSON voice store `list/save/rename/delete` (:118-140) all take `Context`
(`voicesDir` :115 = `filesDir/tts-voices`) — not plain-JVM testable as-is.

**KokoroTts.kt** — public `VOICES` (:29-76) invariants; private `ModelFile` (:78) + `FILES` (:80-87) table;
redirect loop (:100-108) and SHA-hex formatting (:125) are inline, not extractable without a small refactor.

**ZonosTts.kt** — public `VOICES` (:35-46); private `ModelFile`/`FILES` (:50-55); private `split` (:266-277, pure —
ideal test target); port-parse regex (:176) and loopback URL (:232) inline.

### Minimal `private -> internal` changes (only if needed)

1. `VoiceClone.kt`: add `internal fun voicesDirFor(filesDir: File)` and internal File-based
   `saveVoice/listVoices/renameVoice` used by the Context wrappers (:118-140) — callers
   (`ChatSpeaker.kt:41`, `TextToSpeechActivity.kt:230,319,323`, `MakeVoiceActivity.kt:298`) unchanged.
   Optional: `writeNpyF32`/`readNpyI32` (:170,:185) → `internal` to drop reflection in `VoiceCloneTest`.
2. `KokoroTts.kt` / `ZonosTts.kt`: `ModelFile` + `FILES` → `internal` (table invariant tests).
3. `ZonosTts.kt`: `split` → `internal`; extract `internal fun parseEnginePort(line: String): Int?` (:176) and
   `internal fun speechUrl(port: Int): URL` (:232).
4. Shared (also the Job 5c fix): extract `internal fun checkedRedirect(current: URL, location: String?): URL`
   enforcing `https` — used by both download loops (:106 / :93) and tested directly.
5. `Pronounce.kt`: none required; optional `internal` on `cleanup` (:49) for targeted URL-strip asserts.

### 18 concrete test cases (complement, not duplicate, `PronounceTest`/`VoiceCloneTest`)

1. `prepare` strips URLs: `"see https://open.keyboard/x ok"` → contains `" link "`, no `"open"` (cleanup :52).
2. `prepare` money: `"$4.50"`→`"four dollars and fifty cents"`, `"$1"`→`"one dollar"`, `"€5"`→`"five euros"`,
   `"£2.05"`→`"two pounds and five pence"` (:111-121).
3. `prepare` times: `"3:30"`→`"three thirty"`, `"10:05"`→`"ten oh five"`, `"3:00"`→`"three o'clock"` (:124-129).
4. `prepare` dates: `"15/11/2026"`→`"the fifteenth of November, two thousand and twenty-six"`; invalid
   `"45/32/2026"` passes through unchanged (:131-137).
5. `prepare` phone: `"0412 345 678"` → digit-by-digit `"zero four one two, three four five, six seven eight"`;
   short `"12 34"` (no leading 0, <8 digits) unchanged (:141-143).
6. `prepare` unknown-word spelling: `"Zoltrix"` → every piece an `xqu`/`xqs` key; known word passes through (:161-170).
7. `prepare` acronym: `"TV"` → `"T V"` (:168).
8. `prepare` possessive/inflection: known `"dog"` → `"dogs"` = `"dog-xqfz"`; `"Jarrod's"` → soundOut + `xquz` suffix,
   no crash (:166-167, :174-207).
9. `writeExtraLexicon` content-diff: write temp file, rewrite identical content → same bytes **and** unchanged
   `lastModified` (proves the :34-44 diff-write); output contains `xqu`/`xqs`(with `ˈ`)/`xqf` lines.
10. `ordinal` irregulars: 1→`"first"`, 5→`"fifth"`, 8→`"eighth"`, 22→`"twenty-second"` (:82-90).
11. `say` boundaries: 0→`"zero"`, -7→`"minus seven"`, 1_000_000→`"one million"`, 999_999_999_999 billion-path (:64-80).
12. `FloatList` growth: 70 000 adds across the 65 536→131 072 doubling; `toArray` size + order correct (:295-298).
13. `rms`: empty→0; constant 0.5f→≈0.5; silence→0 (:292).
14. `tidy` edges: all-silence→empty array; 60 s loud tone→length ≤ `MAX_SECONDS*RATE` cap (:260-261).
15. `resample` identity/empty: `from==to` returns input; empty input returns empty (:268).
16. JSON voice store (via internal File API): save→list round-trip keeps name + `made` ordering; rename updates
    `name` only (codes untouched); delete removes the file (:115-140).
17. Data-table invariants: Kokoro 27 voices / unique ids / unique sids / grade order non-increasing / `TOTAL_BYTES`
    == sum(FILES) / each sha 64-hex; Zonos 10 voices / 2 files / same checks (:29-87, :35-55).
18. `ZonosTts.split`: splits on `.!?…`+space/newline, every part ≤400 chars unless one sentence, no blanks,
    trims ends; one 1000-char sentence comes out whole. Plus `parseEnginePort` (`"listening on
    http://127.0.0.1:54321"`→54321, `"repack: x"`→null) and `speechUrl` host/path (:176,:232,:266-277).

## Job 5c — Security & privacy hardening (exact locations)

1. **DJ spoken text in logcat — `music/Extras311d.kt:558`.**
   `Log.w("OpenWaves", "announcer: line ready in ${...} ms: $line")` logs the full spoken sentence (only place
   spoken content reaches logcat). Fix: log length only, e.g. `"... ms (${line.length} chars)"`. `line` is still
   used for synthesis at :559 — log-only change, no callers affected. Neighbours are already clean: :519 (position),
   :531 (song title = metadata), :563 (audio size/rate), :568 (exception).
2. **HTTPS enforcement on redirect `Location`.**
   - `KokoroTts.kt:106`: `url = URL(url, conn.getHeaderField("Location"))` accepts any scheme (≤6 hops).
     Require the **resolved** URL's protocol == `https`, else throw (guard null Location too).
   - `ZonosTts.kt:93`: identical pattern, identical fix (note its Range-resume logic :91-96 must be preserved).
   - `VoiceClone.kt:75-77`: relies on default redirect following, no scheme check. Either set
     `instanceFollowRedirects=false` + manual validated loop (parity with the other two), or post-check
     `conn.url.protocol == "https"` after the response. Recommend the former; raw.githubusercontent.com is
     commit-pinned HTTPS today so risk is low, the check is cheap.
   - Context: `AndroidManifest.xml:40` `usesCleartextTraffic="true"` app-wide, so the scheme check is the real
     control; SHA-256 catches corruption but not a malicious same-content swap.
3. **Download size caps — all three already present; nothing missing.**
   - Kokoro: fixed size table (:80-87) + `part.length() != f.size` check (:126).
   - Zonos: same check (:115); Range-ignored restart path (:94-96) still lands on the check.
   - VoiceClone: per-piece `part.length() != end` (:99) + whole-file SHA (:107). Minor: `done += part.length()`
     (:69) counts stale `.part` bytes before validation — optional early-abort in the read loop if `out` exceeds
     the piece end; not required.
   - Optional hardening (all three): abort the stream as soon as bytes exceed the expected size instead of
     downloading the full over-long body.

**Callers / edge cases affected:** `download()` entry points are `TextToSpeechActivity.kt:387-416`,
`BookReaderActivity.kt:1616` (inline Kokoro, always-false cancel), `MakeVoiceActivity` (clone models). A scheme-check
failure throws `IllegalStateException`, which the existing error UI already handles like any HTTP failure — no new
UI paths. No existing tests touch these paths, so no breakage; Job 5b adds the safety net. Out-of-scope adjacent
items from `tts-map.md` §7: Zonos bundle ships no LICENSE file, `ModelProvider` has no `readPermission`.