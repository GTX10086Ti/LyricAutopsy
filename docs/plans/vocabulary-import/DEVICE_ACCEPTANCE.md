# V1.3 · Device acceptance record (MuMu)

This record is the evidence trail for Tickets 23 and 24. It follows the
[RUNBOOK](RUNBOOK.md) and the [spec](spec.md). All checks ran on the current
host with the MuMu emulator; nothing from the Storyboard prototype is part of
the Android build.

## Environment

- **Baseline revision** — `1c1561be15eed98d6467ab07cfca6080d830af3c`
  (`docs_commit_sha` in the runbook is `060cc2d5…`; ticket implementations
  through 22 were already integrated at this baseline).
- **Final acceptance tree** — `f90fca7` for code and tests (the API 32 fix and
  all device suites); the final regression run used that tree, and this record
  is added in the following documentation commit.
- **Host** — Windows; JDK 17 at `C:\Program Files\Java\jdk-17`, Android SDK at
  `E:\Develop\android-sdk`, Gradle user home `E:\Develop\toolchain\gradle-home`,
  `adb` at `E:\Develop\android-sdk\platform-tools\adb.exe`.
- **MuMu** — `E:\MuMuPlayer\nx_main\MuMuManager.exe`, instance 0 already
  running, adb endpoint `emulator-5554` (also forwarded as `127.0.0.1:16384`).
  Android 12 / API 32, model V2362A, 900×1600 px. Configurations used:
  450 dp @320 dpi (900×1600), 320 dp @450 dpi, light/dark and font scale
  1.0 / 1.3. IME: Sogou; `show_ime_with_hard_keyboard=1`.
- **Fixtures** — rebuilt from the pinned upstream sources in the runbook:
  `en-ipa.tsv` (125,927 rows, SHA-256 `2af6f154…70de67`), `en-sample.tsv`
  (7 rows), `group-5000.csv` (5,000), `group-300.csv` (300), `ja-senses.tsv`
  (50 rows across eight heads). Host copy:
  `E:\Develop\LA_vocabulary_fixtures\build\LA-v13`. The same five files were
  pushed to `/sdcard/Download/LA-v13` and their device SHA-256 sums matched
  the host. The scale test reads them through the instrumentation shell so
  an APK reinstall cannot erase them.
- **Evidence** — `E:\Develop\LA_screenshot\vocabulary-import\scene-matrix\`
  (outside Git). Configuration is encoded in each filename.

## Commands

```bash
./gradlew.bat :app:testDebugUnitTest
./gradlew.bat :app:connectedDebugAndroidTest
./gradlew.bat :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.vocabulary.VocabularyScaleDeviceTest"
./gradlew.bat :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.vocabulary.VocabularySceneWalkthroughDeviceTest,com.lyricautopsy.app.vocabulary.VocabularyNarrowAccessibilityDeviceTest,com.lyricautopsy.app.vocabulary.VocabularyReleaseCrossFlowDeviceTest"
sqlite3 batch checks: docs/plans/vocabulary-import/verify-migration.ps1
```

The verification script was executed with PowerShell 5.1 after replacing its
`$ErrorActionPreference = 'Stop'` line in a temporary copy (PowerShell 7 is
not installed on this host); all 11 SQL checks passed.

Display configurations were applied with `wm size`, `wm density`,
`settings put system font_scale` and `cmd uimode night`, then restored to
900×1600 / 320 dpi / 1.0 / light.

## Ticket 23 · large library and device usability

### Scale and timing

`VocabularyScaleDeviceTest` ran both real-fixture flows on MuMu (API 32):

| Flow | Measured result |
| --- | --- |
| `en-ipa.tsv` preview | 125,927 valid rows, 0 rejected, 0 duplicates, 916 ms |
| Dictionary plan | 12,618 ms |
| Dictionary apply | 13,817 ms; 125,927 entries and 125,927 senses committed |
| Search `ha` | 5,613 ms; 6,118 results (6,117 vocabulary), two contextual hits first and 6,115 quieter rows after |
| Completeness | all 1,861 `ha`-prefix heads present exactly once; no duplicated vocabulary identities |
| 5,000 list | preview 102 ms; apply 56 ms; cancel wrote zero rows |
| 300 list | apply 6 ms; +100 new / 200 unchanged → 5,100 members; clear 9 ms; reload 3 ms → 300 members |
| Isolation | group-only import created 0 dictionary entries, 0 senses, 0 lexemes and 0 occurrences; `dictionaryRevision` unchanged |

The dictionary write is a single transaction and stays within the generous
test ceilings; the 26 ms-level membership writes are not a concern. The
~26 s combined plan/apply for 125,927 rows is a recorded performance gap: UI
responsiveness during that write was not separately instrumented. The search
result list is complete and context-first across the full result set.

### Ten scenes and both themes

`VocabularySceneWalkthroughDeviceTest` renders the ten Storyboard scenes with
the real production screens and the seeded acceptance fixture. Each scene
asserts its learner-visible content and captures a PNG. All 10 scenes passed
in four configurations: 450 dp light/dark at 1.0× and 320 dp light/dark at
1.3×. Files: `scene01_song_reader` … `scene10_data_backup` with the matching
`450dp_light_1.0x`, `450dp_dark_1.0x`, `320dp_light_1.3x` and
`320dp_dark_1.3x` suffixes. Visual comparison against layout A (phone
interior) confirmed the player, current-line card, scope row, marker switch,
word detail, search cards, management groups, import plan, re-extraction diff,
review counts, prompt modes and backup choices remain in that order; dark
theme keeps every status readable as text rather than colour alone.

### Narrow screen, enlarged text, keyboard and accessibility

`VocabularyNarrowAccessibilityDeviceTest` passed at 320 dp / 1.3× in both
themes. It verifies:

- focused search field (`assertIsFocused`), IME insets reported visible,
  accessible `清空搜索` action, and context-first plus muted `无歌曲` results;
- import error row `缺少词头`, visible rejection count, acknowledgement off →
  on, `确认导入` reachable and enabled, accessible `返回` action and its
  callback, all while the destination field requests the keyboard;
- reader summary content description, checked 学习标记 state and a selected
  lyric row after tap.

Evidence: `a11y_search_keyboard_visible_*`, `a11y_search_muted_results_*`,
`a11y_import_keyboard_visible_*`, `a11y_reader_selection_*`.

**Device gap:** the Sogou IME raised `WindowInsetsCompat.Type.ime()`, but
MuMu's `UiAutomation.takeScreenshot()` did not include IME pixels; keyboard
presence was verified through insets and focus, not by screenshot.

### Cross-scene links

`VocabularyReleaseCrossFlowDeviceTest` passed both links that per-screen
suites do not cover in one pass:

- combined commute CSV import → dictionary and 通勤词汇 membership commit
  together → search `ha` shows *harmony* as a dictionary-only result (*无歌曲*
  in the UI) behind the contextual hits; the learner's *happy* correction,
  lexeme count and review states are unchanged (T05);
- imported pronunciation plus learner IPA correction → dictionary removal →
  correction survives; resetting only that correction reveals the missing
  fallback without touching built-in columns (T07).

Marker-independent prompts (T11) are covered by
`ExternalAnnotationStudyTargetsDeviceTest.fourModesCountPositionsManualDreamAndCopyStayReadOnly`.

### Other device checks

The full connected suite exercised unavailable audio
(`TrackDetailPlaybackUiTest`, `Ticket24MediaAccessDeviceTest`), picker
cancellation and route changes (`ImportRouteFlowTest`,
`PickerRouteResolverDeviceTest`), injected mid-write failures and rollback
(`Vocabulary*RepositoryTest`, `MigrationImportMergeDeviceTest`), and review
session recreation during a scope change
(`ReviewScopeSessionDeviceTest.scopeChangeFromRecallAndDetailKeepsSessionAndRecreation`).
Clip playback and preserved relink explanations after batch changes and
restore are covered by `ReextractionApplyRepositoryTest`,
`MigrationV3RestoreDeviceTest` and `MigrationImportMergeDeviceTest`.

## Ticket 24 · integrated release candidate

### Full regression

- `:app:testDebugUnitTest`: 1,314 JVM tests, 0 failures.
- `:app:connectedDebugAndroidTest`: 1,022 device tests, 0 failures, 3 skipped
  (pre-existing skips); `:app:lintDebug` also passed. The earlier diagnostic
  run found 15 failures, all traced to device-only fixtures or
  narrow-window timing, and each was fixed and re-verified:
  - `GrammarPackMigrationTest` asserted the v14 identity hash after a
    v11→v15 migration; it now asserts the v15 hash.
  - `MigrationImportDaoTest` built a v3 manifest without vocabulary sections;
    its legacy fixture is now explicitly pinned to schema 2.
  - `StudyReaderMarkersDeviceTest`, `ReviewScopeSessionDeviceTest`,
    `ExternalAnnotation*`, `Reextraction*`, `PracticeClipUiDeviceTest`,
    `TrackDetailReachabilityShellTest` and `MigrationV3VocabularyDeviceTest`
    needed narrow-window scrolling/waits, seeded pending extraction or
    corrected fixture counts; no production behavior was weakened.
- A production fix was required for API 32: `TrackDetailScreen` produced a DEX
  verifier rejection (`VerifyError … copy1 v316<-v280 type=Undefined` in
  `TrackDetailUiKt`) whenever the clip dialog was composed. The conditional
  audio-unavailable message is now computed in a small helper, so the method
  no longer emits the invalid merge. All reader/clip device tests now start.

### Scenario map (T01–T12)

| Scenario | Executed coverage |
| --- | --- |
| T01 | `StudyReaderMarkersDeviceTest.storyboardFixtureMarksOnlyEligibleOccurrencesAndToggleKeepsState`; `scene01_song_reader` |
| T02 | `LearningScopeRepositoryTest.previewIeltsPlusCet4AppliesAtomically…`, `explicitEmptySelection…`; `LearningScopeUiDeviceTest`; `scene02_learning_scope` |
| T03 | `StudyPreferenceRepositoryTest.forceRainIgnoreHarbor…`, `masteredDueCardStillReviews…`; `LexemeStudyPreferenceUiTest`; `scene03_lexeme_detail` |
| T04 | `SearchVocabularyContextTest.fixtureSearchRanksContextualVocabularyFirst…`, `encounteringAWordAddsContext…`, `distinctSongCount…`; `scene04_global_search` |
| T05 | `VocabularyCombinedImportRepositoryTest.commuteCombinedImport…`; `VocabularyCombinedImportUiDeviceTest`; `VocabularyReleaseCrossFlowDeviceTest.combinedCommuteImport…`; `scene06_import_preview` |
| T06 | `VocabularyMembershipImportRepositoryTest.largeListFlowFiveThousandPreviewThreeHundredApplyTwiceClearAndReloadThreeHundred`; `VocabularyScaleDeviceTest.fiveThousandMemberIncrement…` |
| T07 | `VocabularyCorrectionUiTest`, `VocabularyCorrectionRepositoryTest`, `VocabularyDictionaryRemovalRepositoryTest.fallbackAfterRemoval…`; `VocabularyReleaseCrossFlowDeviceTest.removalKeepsTheLearnersPronunciation…` |
| T08 | `VocabularyDictionaryImportRepositoryTest` (quoted rows, repeated partial updates, polysemy, kana, language separation); `VocabularyScaleDeviceTest` |
| T09 | `ReextractionPreviewSourceTest`, `ReextractionApplyRepositoryTest.japaneseExampleAppliesReplacement…`, `ReextractionBatchUiTest`; `scene07_reextraction_preview` |
| T10 | `ReviewScopeSessionDeviceTest`, `ReviewAdvanceUiTest`, `ReviewRecallUiTest`, `ReviewReratingUiTest`; `scene08_review_home` |
| T11 | `ExternalAnnotationDeviceTest`, `ExternalAnnotationStudyTargetsDeviceTest`, `ExternalAnnotationApplyDeviceTest`; `scene09_external_annotation` |
| T12 | `MigrationV3RestoreDeviceTest`, `MigrationV3VocabularyDeviceTest`, `MigrationImportMergeDeviceTest`, `MigrationImportDaoTest`, `MigrationV1RestoreDeviceTest`, `MigrationV2RoundTripDeviceTest`; `scene10_data_backup` |

### Upgrades, counts and portability

- Fresh install, populated Room 14→15, populated 13→15 and multi-hop 12→15
  upgrades passed (`Migration13To14Test`, `Migration14To15Test`,
  `verify-migration.ps1`). Fresh and upgraded libraries start in **全部词条**
  with follow-group defaults; existing familiarity, visibility, history,
  occurrence positions and clips survive.
- Seeded IELTS / IELTS+CET-4 / empty-selection counts agree across Song,
  scope, review and annotation coverage (4/7/0 in scope, 2/5/0 English
  queue, 5/8/3 mixed queue, 8/14/0 scoped positions, 6/12/0 unmastered),
  both languages independently; no early review or rating is written by
  lookup, import or scope preview.
- Full backup/restore matrix passed: full and reduced v3 packages, v1/v2
  packages, merge and replace, stale previews, invalid content, injected
  failures and reopen. A restored library remains usable and allows later
  dictionary updates/removal.

### Release readiness

Final integrated run on the restored 450 dp / 1.0× / light configuration:

```text
./gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest
BUILD SUCCESSFUL in 20m 48s
unit: 1,314 tests, 0 failures, 0 skipped
device: 1,022 tests, 0 failures, 3 skipped
```

`./gradlew.bat :app:lintDebug` passed on the same tree. No prototype controls,
simulated data or network dependency appear in the Android build
(`T19GuardrailsTest`, `T20MvpAcceptanceTest`,
`ExternalAnnotationDeviceTest` package-permission check). Remaining gaps:
large-dictionary UI responsiveness was not instrumented separately; MuMu
screenshots omit IME pixels; real audio playback was exercised with a test
recording, not a commercial music file. Subject to those gaps, the integrated
candidate is ready to release.
