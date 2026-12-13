# InputLogicTest — root-cause analysis of the 2 remaining failures

Job 0d (read-only). Worktree `O-Board-investigate-inputlogic`, branch `chore/investigate-inputlogic`, HEAD `9858bfe`.
Evidence base: pure source reading + `git diff 3f8e152..HEAD` (HeliBoard import commit). No Gradle run (Load: light).

Test file: `app/src/test/java/helium314/keyboard/latin/InputLogicTest.kt` (981 lines, Robolectric unit test, **unchanged since 3f8e152** — verified via `git diff 3f8e152..HEAD -- <testfile>` being empty). Same for `Shadows.kt` and `InputLogicHandler.java`.

## Harness mechanics (needed for both failures)

- `ShadowHandler` (`@Implements(Handler::class)`, InputLogicTest.kt:943-953) intercepts **only** `sendMessage(Message)` -> top-level `messages` list (935) and `sendMessageDelayed(Message,Long)` -> `delayedMessages` (935). `removeMessages`/`hasMessages` are **not** shadowed: they operate on the empty real queue, so in tests `removeMessages` is a no-op and `hasMessages(...)` always returns `false`.
- `messages`/`delayedMessages` are file-level `private val`s (933-935) shared across all test methods and **never cleared by `reset()`** (727-738).
- `handleMessages()` (911-929) drains `messages` (912-915), then `delayedMessages` (916-926; `what==2` MSG_UPDATE_SUGGESTION_STRIP is skipped-but-removed at 918), then asserts `messages.size==0` (927) and `delayedMessages.size==0` (928). Every captured message is routed through `latinIME.mHandler.handleMessage(msg)` regardless of its real target.
- `Handler.post()`/`postDelayed()` route through AOSP `sendMessageDelayed` -> land in `delayedMessages` with `what=0`. `sendToTarget()`/`sendMessage()` -> `messages`.
- `TestInputConnection.setSelection` does **not** call `InputMethodService.onUpdateSelection` (Shadows.kt:248 TODO), so `LatinIME.onUpdateSelection` (1066-1105) -> `InputLogic.onUpdateSelection` (InputLogic.java:446) -> `resetEntireInputState` (2205+) never fires in these tests.

---

## Failure 1 — `autospace works in URL field when starting with quotes` (InputLogicTest.kt:556)

`AssertionError: expected:<0> but was:<1>` inside `handleMessages()` (assert at 927/928).

### What the test does (556-563)

URI input field (`PREF_URL_DETECTION=true`, 557-558) -> type `"` (559) -> `pickSuggestion("this")` (560, **no** `handleMessages` — helper at 860-864 only calls `pickSuggestionManually`) -> type `i` (561) -> assert `"\"this i"` (562). The failure fires in the `handleMessages()` triggered by `input("i")` (779-785 -> 752-753/785).

### Why a leftover message is possible at all

Both drain loops in `handleMessages()` provably end with both lists empty (every iteration removes its head; the inner loop at 922-925 re-drains `messages` after each delayed message). Therefore a size of 1 at the asserts can only be a message **added asynchronously by a real background thread after the drain finished** — i.e. a race the single-threaded harness cannot model. `removeMessages` being a no-op (not shadowed) means the production code's "cancel stale message" logic is also invisible to the harness.

### Which messages can even reach the `messages` list

Exhaustive enumeration in main source (`findstr /S "sendToTarget|.sendMessage("` over `app/src/main/java`):

| Source | what | Reachable in this test? |
|---|---|---|
| LatinIME.java:351, 357 (`showGesturePreviewAndSetSuggestions`/`setSuggestions`) | 3 | main-thread, drained synchronously |
| LatinIME.java:361 (`showTailBatchInputResult`) | 6 | main-thread (batch/glide), drained |
| LatinIME.java:365 (`postSwitchLanguage`) | 10 | main-thread via onStartInputInternal:842/845, drained |
| `postResumeSuggestions`/`postResetCaches`/`postReopenDictionaries` (LatinIME.java:259/276/282) | 4/7/5 | main-thread, drained |
| InputLogicHandler.java:162 (`MSG_GET_SUGGESTED_WORDS`) | 1 | glide/batch only (`updateBatchInput`, 78-91) — not exercised here |

`git diff 3f8e152..HEAD -- app/src/main/java/helium314/keyboard/latin/LatinIME.java` adds **no** `sendToTarget`/`sendMessage` calls at all (verified by grep over the diff). So nothing new can populate `messages` — the leftover must be a `what=0` callback message posted from a background thread, captured into `delayedMessages`.

### The O-Board background posters (new since 3f8e152)

`onStartInputViewInternal` (LatinIME.java:849-1015) now kicks off real background work that ends in `Handler.post`/`postDelayed` on the main looper:

- **CommandPlugins.refresh** (LatinIME.java:1004 -> CommandPlugins.kt:44-79): throttled to once per 60 s (`lastRefresh`, line 46) — fires on the first `onStartInputView` of the whole suite. Spawns a real thread `name="command-plugins"` (50) doing `PackageManager.queryIntentContentProviders` + `callWithTimeout` (up to 3 s join), then `main.post { SlashCommands.setExternal(...) }` (70-77). **Primary suspect** — its thread is most likely still alive when an early test runs `handleMessages()`, so its post lands after the drain.
- McpServers.refresh (LatinIME.java:1005 -> McpServers.kt:169 `main.post(onAnswer)`), WritingTools (`scope.launch` -> `main.post`, WritingTools.kt:239-253), ClipboardHistoryManager.refresh (LatinIME.java:855 -> ClipboardHistoryManager.kt:128 `postDelayed`, 161 `GlobalScope.launch`), AutoBackup.maybeRun (LatinIME.java:826 -> AutoBackup.kt:97 `post`), MediaSender.sendPending (827), VoiceInputController posts, takeAutoMic `postDelayed(400)` (LatinIME.java:999-1003).

All of these use `post`/`postDelayed` -> `sendMessageDelayed` -> `delayedMessages` with `what=0`. When the harness later handles such a message via `UIHandler.handleMessage`, `case 0` runs `updateShiftState` and the `Runnable` in `obj` is never executed (no case runs `msg.callback`), so it is silently swallowed — but only if it is captured *before* the drain.

### Verdict: **Outdated test / harness limitation** (not a production bug)

O-Board added real background-thread work that posts to the main `Handler` asynchronously; the test harness (a) never clears the two shared lists in `reset()`, (b) cannot model `removeMessages`/`hasMessages`, and (c) drains single-threaded, so any post arriving after the drain trips the `expected:<0> but was:<1>` assert. Upstream HeliBoard never had these posters, which is why this test passed before the import.

Note on the cited line: because every O-Board post routes through `sendMessageDelayed`, the leftover lands in `delayedMessages`, so the failing assert is expected to be line 928 (`delayedMessages.size`); the baseline's line-927 citation (`messages.size`) is adjacent and likely off by one — both asserts are inside `handleMessages()` and the race explanation covers either. (Without a Gradle run there is no JUnit XML to confirm which of the two adjacent asserts fired.)

### Minimal fix plan

1. In `reset()` (InputLogicTest.kt:727-738) clear both lists: `messages.clear(); delayedMessages.clear()`.
2. Make `handleMessages()` quiescent instead of one-shot: repeat the drain loops while either list is non-empty (bounded, e.g. <= 10 rounds), or ignore `what==0` callback messages in the delayed loop the same way `what==2` is ignored (918).
3. Optional hardening: gate O-Board background refreshes (`CommandPlugins.refresh`, `McpServers.refresh` at LatinIME.java:1004-1005) behind a `DebugFlags`/test hook so unit tests do not spawn them at all.

Fix (1)+(2) is test-only, touches only `InputLogicTest.kt`, and keeps production code unchanged.

---

## Failure 2 — `revert autocorrect on delete` (InputLogicTest.kt:652)

`ComparisonFailure: expected:<h[e]llo> but was:<h[u]llo>` at the part-2 assertion (666).

### What the test does (652-667)

Part 1 (653-658): type `hullo`, autocorrect to `hello` + space, press DELETE -> expects revert to `hullo` (default `PREF_BACKSPACE_REVERTS_AUTOCORRECT=true`). `reset()` (660).
Part 2 (661-666): AUTO_CORRECT field, write `PREF_BACKSPACE_REVERTS_AUTOCORRECT=false` (662), type `hullo`, autocorrect to `hello` + space (663-664), DELETE (665), expect **no** revert -> `"hello"` (666). Got `"hullo"`.

### Root cause: O-Board's `mSuppressAutoCorrectForCurrentWord` leaks across the mid-test `reset()`

New O-Board feature (test-423) "hands off" autocorrect for the current word after a revert:

- Field: `private boolean mSuppressAutoCorrectForCurrentWord;` (InputLogic.java:133).
- Set `true` when a delete reverts an autocorrect: InputLogic.java:1352-1363 — `if (mLastComposedWord.canRevertCommit() && sv.mBackspaceRevertsAutocorrect) { ... revertCommit(...); ...; mSuppressAutoCorrectForCurrentWord = true; (1361) return; }`. Also set on composing-word delete (1342) and held-delete tail (1469).
- Cleared only at: 1345 (non-composing delete), 2208 (`resetEntireInputState`), 2444 (consumed in `commitCurrentAutoCorrection`), 2496 (`commitChosenWord`). **Exhaustive — verified by `findstr /N` over the file: the only occurrences are 133, 1342, 1345, 1361, 1469, 2208, 2441, 2444, 2496.**

Sequence in the failing test:

1. Part 1's DELETE hits the revert branch -> text `hullo`, **flag = true** (InputLogic.java:1361). No commit happens afterwards, so nothing clears it (`commitChosenWord`:2496 never runs; `resetEntireInputState`:2208 needs `onUpdateSelection`, which the tests never call — Shadows.kt:248).
2. `reset()` (InputLogicTest.kt:727-738) clears prefs and calls `setText("")` -> `onStartInput`/`onStartInputView`. `onStartInputViewInternal` calls `mInputLogic.startInput(...)` (LatinIME.java:930). **`startInput` (InputLogic.java:166-188) does NOT clear the flag** — it calls `resetComposingState(true)` (175), resets composer/space state/etc., but the flag is absent from its body (verified by reading 160-200 verbatim).
3. Part 2: `chainInput("hullo")` then the space commit reaches `commitCurrentAutoCorrection` (InputLogic.java:2425-2465). At 2441: `if (mSuppressAutoCorrectForCurrentWord || shouldSkipAutoCorrectForWord(typedWord)) { autoCorrectionOrNull = null; }` — the leaked `true` suppresses the `hello` autocorrection, so the **typed** word `hullo` is committed (flag cleared at 2444, `commitChosenWord` at 2447/2496). Text becomes `"hullo "`.
4. DELETE (665) removes the space -> `"hullo"`. `assertEquals("hello", text)` (666) fails with `h[u]llo` vs `h[e]llo`. Matches the observed failure exactly.

### Ruled out / secondary: stale `SettingsValues` (mechanism A)

Alternative hypothesis: the pref write at InputLogicTest.kt:662 happens after the last `loadSettings()` (the `setInputType` at 661 reloads via `onStartInputViewInternal` -> `isDifferentTextField` always true in tests -> `LatinIME.loadSettings()` at 872-873/564), so `sv.mBackspaceRevertsAutocorrect` could stay `true` (cached at SettingsValues.java:237) and DELETE would revert `hello`->`hullo`. This also yields `hullo`, but it is **not** the operative cause:

- The flag leak (mechanism B) is deterministic and proven from source (no clear path exists between part-1 revert and part-2 commit), and it alone reproduces the failure regardless of the pref's freshness.
- The listener chain is intact: `PREF_BACKSPACE_REVERTS_AUTOCORRECT` is not excluded from reload (Settings.java:228-234); `Settings.onSharedPreferenceChanged` (267-287) reloads; the AppProfiles wrapper forwards listener registration to the base prefs (AppProfiles.kt:160-167) and, with `target==null` in tests, routes every write straight to the base editor (AppProfiles.kt:174-188).
- `SettingsValues.java` changed by exactly 1 line since 3f8e152 (gesture-lib JNI check removal) — unrelated. `Settings.java` changes are background-image caching + `isTablet` null-safety only.

### Verdict: **Real bug** (O-Board regression introduced after the HeliBoard import)

`mSuppressAutoCorrectForCurrentWord` is documented as applying to the *current word*, but it survives a full input-session restart because `InputLogic.startInput` never resets it. Any real user flow that reverts an autocorrect and then starts a new field/word (e.g. via an app's send button or a text-field switch that calls `onStartInputView` without a cursor-move `onUpdateSelection`) gets one spurious "hands off" autocorrect. The unit test simply exposes it.

### Minimal fix plan

Add one line to `InputLogic.startInput` (InputLogic.java:166-188), next to the other per-session resets (e.g. after `resetComposingState(true)` at 175):

```java
mSuppressAutoCorrectForCurrentWord = false;
```

This restores HeliBoard semantics (a new input session starts with autocorrect enabled) and makes part 2 commit `hello`, so DELETE leaves `"hello"` and InputLogicTest.kt:666 passes. No test change needed; `resetEntireInputState` (2208) already covers the cursor-move path, so this only closes the `onStartInputView`-without-cursor-move gap.

---

## Summary table

| Failure | Verdict | Root cause | Minimal fix |
|---|---|---|---|
| `autospace works in URL field when starting with quotes` (556) | Outdated test / harness limitation | O-Board background threads (CommandPlugins.kt:70 primary; McpServers/WritingTools/ClipboardHistory/AutoBackup) post `what=0` callbacks after the harness's single-threaded drain; lists never cleared in `reset()`, `removeMessages`/`hasMessages` not shadowed | Clear lists in `reset()` + drain-until-quiescent in `handleMessages()` (test-only); optionally gate background refreshes in tests |
| `revert autocorrect on delete` (652) | Real bug (O-Board regression) | `mSuppressAutoCorrectForCurrentWord` (InputLogic.java:133) set by part-1 revert (1361) is not cleared by `startInput` (166-188) nor by anything reachable in the test; suppresses part-2 autocorrect at 2441 | Clear the flag in `InputLogic.startInput` (one line) |
