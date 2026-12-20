# R18-1 Build Summary — Full-Screen UX, Pack Dropdown States, Cleaner A–Z Explorer

Branch: feat/r18-1-fullscreen-ux (base afe31cd) -> commit 25701cc (worktree O-Board-r18-1-fullscreen-ux)

## What changed (4 allowed files only)
- app/src/main/java/helium314/keyboard/search/OpenSearchActivity.kt: header Row + tab-switcher Row + 10dp Spacer wrapped in AnimatedVisibility(!hideTopChrome); hideTopChrome = remember{derivedStateOf{tab==0 && (firstVisibleItemIndex>0 || firstVisibleItemScrollOffset>48)}}. Header+tab bar collapse on scroll-down in Search tab, reappear at top. Modules tab unaffected; DownloadBanner/importingZim rows stay visible.
- app/src/main/java/helium314/keyboard/search/OpenSearchSearchTab.kt: search input Row moved inside LazyColumn as first item(key="search_bar"); headerItemCount +1 (3 + packs + smart badge) so onScrollToAiCard still hits the AI card index; added internal enum PackFilterSelection {SMART,ALL,CUSTOM} + resolvePackFilterSelection(useSmartRouting, selectedPaths); dropdown AlertDialog Smart/All buttons now mutually exclusive — active = filled CrimsonAccent + Color.White bold, inactive = OutlinedButton CardDark container + BorderSubtle 1dp + InkSecondary text; CUSTOM state fills neither. Fixed BorderStroke import to androidx.compose.foundation.BorderStroke (verified against foundation aar).
- app/src/main/java/helium314/keyboard/search/ZimReader.kt: added internal isCleanExploreTitle(title, url) in companion — requires isUsefulBrowseTitle first, rejects =,+,[,],{,},<,>,\ chars, rejects digits>0&&letters<4 or digits*2>=letters; used in both browseByLetter branches. isUsefulBrowseTitle untouched for existing callers/tests.
- app/src/test/java/helium314/keyboard/search/OpenSearchHardeningTest.kt: added 2 @Test methods (see below).

## Gates and results
- Gate 1 (worktree, 16:00:45): FAILED compileDebugKotlin — Unresolved reference 'border' (bad BorderStroke import). Superseded by gate 3.
- Gate 2 (main repo, 16:03:11): BUILD SUCCESSFUL 14s but INVALID — gradle-gate ran from main repo cwd, not the worktree.
- Gate 3 (worktree, 16:03:58): powershell -NoProfile -ExecutionPolicy Bypass -File C:\AI\tools\bin\gradle-gate.ps1 testDebugUnitTest --tests "helium314.keyboard.search.*" -TimeoutMin 5 -> BUILD SUCCESSFUL in 1m 52s, exit 0, 8 tasks executed (real compile), log C:\AI\tools\locks\gate-logs\gradle-20261220-160358-6596.log.
- JUnit XML (worktree app/build/test-results/testDebugUnitTest): OpenSearchHardeningTest 30 tests / 0 failures / 0 errors / 0 skipped; OpenSearchQualityTest 24/0/0/0; ZimReaderTest 15/0/0/0.

## Tests changed and why
- 2 NEW @Test methods in OpenSearchHardeningTest.kt only (per task spec): isCleanExploreTitleRejectsFormulaAndCodeNoiseWhileKeepingReadableTopics (false: "A242","A = Z + N","C6H12O6","B12"; true: "Acid","Antibiotic","Biosand water filter","Vitamin B12") and packDropdownModeStateIsMutuallyExclusive (SMART/ALL/CUSTOM cases). Both PASS in gate 3. No existing tests changed or weakened; OpenSearchQualityTest.kt, OpenSearchSpeaker.kt, OpenSearchArticleReader.kt untouched.

## Unsure / follow-ups
- AnimatedVisibility collapse/expand visuals and the 48px threshold need S24 phone testing.
- Search bar now scrolls with content inside LazyColumn — verify on-device that tapping it and the Ask button still behave well during fast flings.
- Cosmetic: tight-diff indentation inconsistency in OpenSearchSearchTab.kt moved Row block (intentionally not re-indented).
- Benign: pre-existing NullPointerException UncaughtExceptionHandler noise in gradle output; builds still succeed.