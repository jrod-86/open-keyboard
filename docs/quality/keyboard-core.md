# Quality Report — App 3: Keyboard Core (Typing, Shortcuts, Privacy & Clipboard)

- **Status:** Complete (all 2 jobs merged locally on `jrod-86/O-Board`; ready for S24 morning check)
- **Commits:** `233d906` (Job 3b tests), `182f3ad` (Job 3c privacy hardening)
- **Unit tests added:** **+50 tests** (`KeyboardCorePrivacyTest` 50) — 0 failures.

## What Was Weak (from `docs/quality/keyboard-core-map.md`)
1. **Zero custom unit tests** for O-Board's own keyboard-core features (`TextShortcuts`, `FancyText`, `MyInfo`, `SlashCommands`, `SmsCodes`).
2. **Privacy — missing incognito/password gates:** While HeliBoard's password -> `mIncognitoModeEnabled` chain and clipboard/OTP protections were intact, four custom O-Board hooks (`FancyText.handle`, `TextShortcuts.expandOnSpace`, `MyInfo.chip`, `SlashCommands.chip`) did not check `mIncognitoModeEnabled` (which covers always-incognito, `IME_FLAG_NO_PERSONALIZED_LEARNING`, and password/PIN fields).
3. **Privacy — password clip length leak:** `ClipboardHistoryManager` masked sensitive clips with `"*".repeat(shortenedContent.length)`, revealing the exact character length of copied passwords/codes in the suggestion strip.

## Security & Privacy Findings & What Changed
| Finding | Fix | File:Line |
|---|---|---|
| `FancyText` & `TextShortcuts` active in incognito / password fields | `LatinIME` reads `mSettings.getCurrent().mIncognitoModeEnabled` once per key event (zero extra IPC) and passes it to `FancyText.handle(..., incognito)` and `TextShortcuts.expandOnSpace(..., incognito)`, which return `false` immediately when `incognito == true` | `LatinIME.java:1383-1394`, `FancyText.kt:156-159`, `TextShortcuts.kt:52-55` |
| `MyInfo` & `SlashCommands` chips shown in incognito / password fields | Added `chipAllowed(...)` gates called at the real `MyInfo.chip()` and `SlashCommands.chip()` entry points | `MyInfo.kt:226-233`, `SlashCommands.kt:125-130` |
| Clipboard strip leaked password length via `"*".repeat(len)` | Replaced per-character `*` mask with fixed-length `PASSWORD_CLIP_MASK = "••••"` via `maskSensitiveClip()` (tap-to-paste still pastes the real text) | `ClipboardHistoryManager.kt:272, :375-378` |

## What Is Left (Low-Risk / Follow-Ups)
- **Startup `App.onCreate` `runBlocking`:** Bounded at 10 s with stuck-job warning in Job 0b-v2 (`a5ab256`); moving fully off the main thread is a larger architectural change deferred for a dedicated startup slice.
- **Other suggestion-strip chips (NIT from Critic):** `SmartCompose` already self-gates on incognito; `AiWriter` / `LongPaste` chips are user-initiated and could optionally be incognito-gated in a future slice.

## Lessons for Jarrod
1. **Use `mSettings.getCurrent().mIncognitoModeEnabled` as the single privacy switch:** HeliBoard already computes it from always-incognito + `IME_FLAG_NO_PERSONALIZED_LEARNING` + password/PIN input types, so reading that one boolean per key event protects all three cases with zero extra IPC.
2. **Never reveal length in a password mask:** Using a fixed `"••••"` mask instead of `"*".repeat(text.length)` stops shoulder-surfers and screenshots from seeing whether a copied secret is a 4-digit PIN or a 24-character passphrase.
3. **Always verify the real call site, not just a helper:** Gate 4 checked that `LatinIME.java`, `MyInfo.chip()`, and `SlashCommands.chip()` actually invoke the new privacy gates on every keystroke.

---

## Round 5 — Part 2 Refactor Pass (2026-12-14)
- **What was tidied:** Extracted shared `findIme(context)`, `dp(ctx, v)`, and `CollapsingPanelRoot` into `app/src/main/java/helium314/keyboard/latin/ImePanelUtils.kt`, removing three duplicated copies across `FancyText.kt`, `AppProfiles.kt`, and `MyInfo.kt`; removed the dead `SHOW_CHIP = false` and unreachable `chip()` body in `FancyText.kt` (keeping the `chip() = null` stub called by `LatinIME.java`); and extracted `MyInfo.resyncTail()` shared by `type()` and `complete()`. Net 85 insertions / 121 deletions; all 79/79 tests (`KeyboardCorePrivacyTest` 50 + `SettingsBackupUnitTest` 29) passed before and after.
- **Lessons for Jarrod:**
  1. **One shared panel utility:** Three keyboard overlay panels (`FancyText`, `AppProfiles`, `MyInfo`) each carried their own copy of `ime()`, `dp()`, and `Root` — now one shared 35-line file covers all three.
  2. **Dead code removed safely:** The disabled fancy-text chip body was unreachable behind `SHOW_CHIP = false`; deleting the dead body while keeping the stub kept `LatinIME.java` untouched and simplified `FancyText.kt`.
  3. **Verify real behaviour against specs:** The builder spotted that `Root` collapses whenever height isn't `EXACTLY` (not just when `childCount == 0`) and preserved the real behaviour verbatim.
