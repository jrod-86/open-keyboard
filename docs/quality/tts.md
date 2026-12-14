# Quality Report — App 5: TTS & DJ Announcer

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `b1858d6` (Job 5b tests), `3be36f6` (Job 5c hardening)
- **Unit tests added:** **+46 tests** (`TtsUnitTest` 33, `TtsHardeningTest` 13; 50/50 TTS tests total) — 0 failures.

## What Was Weak (from `docs/quality/tts-map.md`)
1. **Shallow unit test coverage** for `Pronounce`, `VoiceClones`, `KokoroTts`, and `ZonosTts` (only 4 existing tests).
2. **Privacy — DJ Announcer logged full spoken text:** `Extras311d.kt:558` wrote the entire generated `$line` into Android logcat.
3. **Security — model download redirect & size-abort gaps:** `KokoroTts.kt` and `ZonosTts.kt` followed redirect `Location` headers without checking `https://`; `VoiceClone.kt` used `HttpURLConnection`'s automatic redirects; none of the three aborted mid-stream if a server sent more bytes than `f.size` (they only rejected after finishing the whole download).

## Security & Privacy Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| DJ Announcer logged full spoken line to logcat | Redacted to duration + character count: `"… ms (${line.length} chars)"` | `Extras311d.kt:558` |
| Unchecked redirect schemes on TTS/voice-clone model downloads | Added shared `checkedHttpsRedirect()` (rejects null/blank/non-`https` redirects) and wired it into `KokoroTts`, `ZonosTts`, and a new manual ≤6-hop loop in `VoiceClone` | `KokoroTts.kt:19-25, :123`, `ZonosTts.kt:93`, `VoiceClone.kt:79-91` |
| No mid-stream size abort on oversized model responses | Added `checkNotOversized()` checking per-file `wrote` (and `have + wrote` for Range-resume in `ZonosTts`, `end - start` per piece in `VoiceClone`), deleting `.part` immediately on violation while preserving SHA-256 & Range-resume | `KokoroTts.kt:28-30, :137-143`, `ZonosTts.kt:109-115`, `VoiceClone.kt:103-109` |

## What Is Left (Needs Jarrod / Follow-Ups)
- **Zonos bundle `LICENSE` file:** `docs/quality/tts-map.md` noted the Zonos native/model bundle is missing a bundled `LICENSE` file — add the upstream Apache-2.0 licence notice when you next update the bundle.
- **VoiceClone `tidy()` on all-silence:** Currently returns `RATE/5` (8,820) zero samples rather than an empty array; characterised and pinned in `TtsUnitTest` (harmless, left unchanged).

## Lessons for Jarrod
1. **Never log user-facing or generated text to logcat:** Logging `"${line.length} chars"` gives you the exact same timing/debugging visibility without leaking private content into system logs.
2. **Abort oversized downloads mid-stream, not just at the end:** You already had exact byte sizes and SHA-256 hashes for every Kokoro/Zonos/VoiceClone file — adding a 3-line `checkNotOversized(wrote, f.size)` inside the read loop stops a misbehaving server immediately instead of filling storage first.
3. **Manual redirect loops beat `HttpURLConnection` auto-redirects:** `VoiceClone` previously relied on auto-redirects, which don't let you enforce `https://` on every hop; a 6-line manual loop reuses `checkedHttpsRedirect()` identically across all three downloaders.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted `internal fun sha256Hex(digest: MessageDigest): String` in `app/src/main/java/helium314/keyboard/tts/KokoroTts.kt` (next to `checkedHttpsRedirect` and `checkNotOversized`) and replaced the three identical `digest.digest().joinToString("") { "%02x".format(it) }` expressions across `KokoroTts.kt`, `ZonosTts.kt`, and `VoiceClone.kt`. Added 1 unit test (`sha256HexMatchesKnownVectors`) in `TtsHardeningTest.kt`; all 77/77 TTS tests passed before and after.
- **Lessons for Jarrod:**
  1. **One copy of every formatting rule:** All three TTS model downloaders now format SHA-256 checksums through one helper, so they can never drift apart.
  2. **Pure helpers are trivial to pin:** Moving that one-liner into `sha256Hex` let us verify it against standard SHA-256 test vectors (`""` and `"abc"`) with zero network calls.
