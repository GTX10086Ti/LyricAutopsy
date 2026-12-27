# V1.4 · Offline lexeme pronunciation — Execution Runbook

- **Baseline commit (`docs_commit_sha`):** `ca431f086b5cfed8514657fb75dc2a23d2290457`
- **Spec:** `docs/plans/lexeme-pronunciation/spec.md`
- **TODO:** `docs/plans/lexeme-pronunciation/TODO.md`
- **Total tickets:** `35`
- **Initial frontier:** `Tickets 01, 02, 11, 32, 33`
- **Batch policy:** Default `8–12` tickets per session (`5–8` for heavy tickets); `1 ticket = 1 commit`; sequential in shared working tree unless isolated worktrees are explicitly enabled.

## References & Standards

- **Domain glossary:** `CONTEXT.md`
- **ADRs:** `docs/adr/0001-separate-reference-data-from-study-records.md`, `docs/adr/0002-require-confirmation-for-lexeme-re-extraction.md`, `docs/adr/0003-use-local-audio-for-headword-pronunciation.md`, `docs/adr/0004-keep-same-headword-lexemes-independent.md`
- **Coding standards:** No tracked `AGENTS.md` or `CODING_STANDARDS.md` at baseline. Follow existing Kotlin/Compose patterns in `app/src/main` and the test precedents in `spec.md#testing-decisions`.
- **Prototype pointer:** `docs/plans/lexeme-pronunciation/STORYBOARD.html` — layout **A · 词条列表**, scenes `?variant=A&scene=1` through `?variant=A&scene=12`; archived on branch `codex/prototype-lexeme-pronunciation` at `958e479`. Supporting design docs: `docs/plans/lexeme-pronunciation/database.md`, `migration-15-16.sql`, `verify-migration.py`, `resource-packs.md`, `implementation.md`.
- **Playback integration baseline:** `fb0502e` (waveform and background playback merge) is already an ancestor of the baseline commit.
- **Stack:** Gradle 8.9 wrapper (Kotlin DSL), AGP 8.7.3, Kotlin 2.0.21, JVM 17, Android min/compile/target 26/35/35, Compose BOM 2024.10.00, Material 3, Room 2.6.1, KSP 2.0.21-1.0.27, Hilt 2.52, Media3 1.4.1; JUnit 4 and AndroidX instrumentation with `com.lyricautopsy.app.LyricAutopsyTestRunner`.

## Verification Commands

Run from the repository root (Windows / PowerShell).

- **Typecheck:** `.\gradlew.bat :app:compileDebugKotlin`
- **Lint:** `.\gradlew.bat :app:lintDebug`
- **Single test:** `.\gradlew.bat :app:testDebugUnitTest --tests "com.lyricautopsy.app.playback.DefaultPlaybackCoordinatorTest"`; device class: `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.playback.PlaybackCoordinatorInstrumentedTest"` (filter accepts `androidTest` class names only)
- **Full suite:** `.\gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest`
- **Migration check:** `python docs/plans/lexeme-pronunciation/verify-migration.py`

### Local host environment (Windows)

- **JDK:** `JAVA_HOME=C:\Program Files\Java\jdk-17\` (JVM target 17)
- **Android SDK:** `local.properties` sets `sdk.dir=D:\Code\AndroidSDK`; `adb` on PATH at `D:\Software\AS_SDK\platform-tools\adb.exe`
- **Gradle:** `GRADLE_USER_HOME=D:\Software\AS_SDK\Gradle`
- **Emulator:** MuMu manager at `D:\Software\MuMuPlayer\nx_main\MuMuManager.exe`. Only one ticket may drive the MuMu instance at a time (installs, connected tests, captures).
- **Python:** `C:\Python312\python.exe` (for `verify-migration.py`)

## Pre-Agreed Constraints

- **Testing seams:** Use the highest existing boundary that demonstrates behavior: Android user journeys (primary), the existing playback coordinator with controllable recording engines (delayed readiness, failed preparation, cancellation, loop gaps, repeated taps, out-of-order completion), and existing repositories with real Room and managed files (fresh install, upgrade, reassignment, deletion, import, rollback, restore). Verify reopening and backup round trips for every persistent change, including merge with existing data. Real Room databases for migration and restore; deterministic coordinator tests for races; Android for user interactions and decoding. Seed a small shared library per `spec.md#test-boundaries` (two 生 occurrences in one line with a clip on the second, an inactive version, two readings plus an identical-looking lexeme, 残って/残る, competing 明日 readings, an English homograph, a dictionary-only head, a lexeme without lyrics, shared personal media, overlapping packs, distinguishable fixture recordings). No arbitrary sleeps for ordering races.
- **Visual acceptance:** Follow Storyboard A exactly and compare only the phone content; keep prototype switcher, inspector, guided steps and simulated system controls out of the app. Capture reference and MuMu screens into a temporary directory outside every Git worktree, delete all captures/crops/overlays/diffs after each comparison (including failures), and keep only a text record. Missing MuMu evidence leaves a UI check open.
- **Offline and safety:** App ships without Internet permission; no automatic network request or speech. Listening never creates a learning record or changes scope, marker, familiarity, ratings or schedule.
- **Out of scope:** Automatic pronunciation or synthesis, occurrence-specific readings, sung comparisons, new timing/practice-clip editing tools; online translation, cloud TTS, direct downloads, desktop audio generator, speech-engine installation, plugin management, on-device synthesis; in-app microphone recording, trimming, speech recognition, automatic content identification or disambiguation; automatic enrollment from dictionary/group lists, moving history by spelling, bulk reassignment of old lyrics, reversing a merged dictionary source's contribution; prototype layout switcher, mock system controls or extra reader variants.

## Cross-Ticket Notes

<!-- Append-only: at the end of each batch, record 1–5 concise cross-ticket conventions, gotchas, or helper discoveries so the next session inherits them without re-reading diffs. -->

- **Host/toolchain (batch 1):** run Gradle with `$env:JAVA_HOME="D:\Software\Java-jdk"` (JDK 21; the runbook's `C:\Program Files\Java\jdk-17` is absent) and `$env:GRADLE_USER_HOME="D:\Software\AS_SDK\Gradle"`. MuMu `emulator-5554` is API 35, 720×1280, 320 dpi, dark, font scale 1.0, with Chrome (`com.android.chromium`) and DocumentsUI. Pre-existing device failures on this emulator: the 16 lexeme/review viewport tests (`PracticeClipUiDeviceTest` 4, `Ticket34TouchTargetDeviceTest` 2, `ReviewPracticeUiTest` 10), `LyricVersionSwitchShellDeviceTest#openSongAndPlayAtSixSeconds`, `TrackDetailVersionSwitchUiTest` (2), `SearchActiveVersionTest#lookupRetainsMeaningWhenTheLastExampleBecomesInactive`, `VocabularyImportUiDeviceTest` `vocabulary_preview_reason_*` (2), `VocabularySceneWalkthroughDeviceTest#scene01SongReaderWithStudyMarkers`, `VocabularyCombinedImportUiDeviceTest#commuteCombinedImportReportsBothUsesAppliesAndUpdatesManagement`, `VocabularyDictionaryRemovalUiDeviceTest` back-dismiss; rerun a class on transient 30 s Compose wait timeout or `INSTRUMENTATION_ABORTED`.
- **Schema/identity invariants:** Room v16 + `16.json` are the base (adding DAOs does not change the schema). `recognitionDefault` is `1` or `NULL` only (never `0`): `LexemeDao.insertLexeme` requires first-in-group `1`, `MigrationImportDao.insertLexeme` requires `1`/`NULL`, and `LexemeEntity.recognitionDefault` defaults to `1`, so explicit peers must pass `null`. `LexemeDao.findLexeme` resolves the designated default and fails on a missing default; run `recognitionDefaultViolations()` after writes/restores. Occurrence identity is unique `(lyricLineId, utf16Start, utf16End, legacySpanSlot)`; ordinary writes use slot 0, legacy collision spans stay protected, and `manuallyAssigned` marks learner links.
- **Reusable seams:** `LexemeCreationPolicy`/`NewLexemeDraft`/`RoomLexemeLibraryRepository` + `NewLexemeDialog` (creation snapshot, FORCE/IGNORE, recall cue for any lexeme, prefill for selection/sense); `OccurrenceReassignment`/`OccurrenceReassignmentDao`/`OccurrenceReassignmentUi` (guarded in-place reassignment + recognition-default transfer); `SelectionText`/`SelectionUi`/`SelectionClipboard` (custom UTF-16 long-press selection, no selection before review reveal); `StandardPronunciationZip`/`PronunciationPackRepository`/`PronunciationPackEnvironment` (format-1 pronunciation ZIP, private `filesDir/pronunciation` generations, `(language, packageId)` + `sourceId` identity); `PronunciationResourceCatalog`/`ExternalLinkLauncher` (unreleased vs verified links). Backup v4 has six reserved optional pronunciation sections (`MigrationSections.OPTIONAL_V4`) that currently reject non-empty data — Ticket 28 must populate them and add media transfer.
- **UI entry points:** overflow `⋯` = 词库管理 / 发音库 / 数据与备份; 发音库 has installed counts, `导入资源包` (ZIP, Ticket 12) and `导入资源`/`导入本地资源` (CSV/TSV); 新建词条 lives in vocabulary management, the selection toolbar and per-sense `创建独立词条` in detail. Compare Storyboard A with headless Chrome into `$env:TEMP\la-ticketNN`, delete all captures immediately, keep only the text record in the ticket `**Verification**` paragraph.
- **Next frontier (batch 2):** Tickets 09, 10, 13, 14, 17, 26 are unblocked. Tickets 32/33 (Japanese/English resource candidates) were deliberately not started: they are content/licensing preparation with no approved source in the spec and need a product decision; 34/35 depend on them and on 11/13/17.
