# Waveform legibility and background playback of the current line — Execution Runbook

- **Baseline commit (`docs_commit_sha`):** `24fbfd3991bd61cccf3d291c79e896ab2c37afd7`
- **Spec:** `docs/plans/waveform-background/spec.md`
- **TODO:** `docs/plans/waveform-background/TODO.md`
- **Total tickets:** 13 (01–13 done)
- **Ready now:** None — all tickets are complete and committed.
- **Batch policy:** Default `8–12` tickets per session (`5–8` for heavy tickets); `1 ticket = 1 commit`; sequential in a shared working tree unless isolated worktrees are explicitly enabled.

## Review follow-up

The static review compared `main` at `f8eaab7` with `526f9bb`. Tickets 07–10 address spec findings. Tickets 11–13 are suggested refactors with no intended behaviour change. Preserve the original verification records for Tickets 01–06.

| Order | Work | Verification focus |
| --- | --- | --- |
| 07, 08 | Fix focus reporting and off-screen resume first. Both touch session controls, so run them sequentially in the shared tree. | `DefaultPlaybackCoordinatorTest`, `PlaybackSessionServiceDeviceTest`, `BackgroundPlaybackPolicyTest`, `TrackDetailPlaybackUiTest` |
| 09, 10 | After 08, apply its resume guard to a blocked channel. Queue eligibility in 10 is independent. | Test channel blocking separately from app permission denial. Run `BackgroundLineQueueTest` and coordinator navigation tests with a 40 ms line. |
| 11, 12, 13 | Share the managed-loop rule before simplifying row state in 13. Notification identity in 12 is independent. | `PreviewPolicyTest`, `DefaultPlaybackCoordinatorTest`, `PlaybackSessionPresentationTest`, `PlaybackNotificationReturnDeviceTest`, `TrackDetailPlaybackUiTest` |

### Device checks for Tickets 07–09

- Exercise permanent focus loss using another focus owner. Check the session action and audible result of the first headset toggle. Test transient loss separately.
- The test runner grants notification permission at startup. For the denial case, verify the denied state before sending Play. Use a separate device check if revoking permission restarts the test process.
- For channel blocking, allow app notifications and create the playback channel by playing audio first. Block only that channel, then check both leaving the reader and sending a later Play command. Restore the original settings after each case.
- Record the device API, observed behaviour and any untested cases in the relevant ticket. Run the compilation, lint and JVM checks below and report connected results separately from the known baseline failures.

## References & Standards

- **Domain glossary:** `CONTEXT.md` (repository root)
- **ADRs:** `docs/adr/0001-separate-reference-data-from-study-records.md`, `docs/adr/0002-require-confirmation-for-lexeme-re-extraction.md`. Neither governs playback or waveform drawing; both must stay untouched by this work.
- **Coding standards:** None tracked — no `CODING_STANDARDS.md` and no `AGENTS.md` at baseline. Follow the existing Kotlin and Compose patterns in `app/src/main`, and the test precedents in `app/src/test` and `app/src/androidTest`.
- **Prototype pointer:** None. The design decisions live in the spec's *Implementation Decisions* and in the committed discovery record `docs/plans/waveform-background/discover.md`.
- **Related specifications:** `docs/listening-practice/SPEC.md` and `docs/plans/listening-practice/spec.md` define the waveform contract and the existing interruption rules this work amends.
- **Stack:** Android Kotlin, Jetpack Compose (BOM 2024.10.00, Material 3), Room 2.6.1, Hilt 2.52, KSP 2.0.21-1.0.27, Media3 ExoPlayer 1.4.1. Gradle 8.9 wrapper, Kotlin DSL, AGP 8.7.3, Kotlin 2.0.21, JVM 17, min/compile/target SDK 26/35/35. JUnit 4 for JVM tests; AndroidX instrumentation with `com.lyricautopsy.app.LyricAutopsyTestRunner` for device tests.
- **Branch:** `feat/waveform-and-background-playback`, branched from `feat/vocabulary-import` @ `29bc2eb` and now merged with `feat/vocabulary-import` @ `1a8bd8f`, so the V1.3 work closed on that branch is present here.

## Verification Commands

Run from the repository root in PowerShell.

- **Typecheck:** `.\gradlew.bat :app:compileDebugKotlin`
- **Lint:** `.\gradlew.bat :app:lintDebug`
- **Single JVM test class:** `.\gradlew.bat :app:testDebugUnitTest --tests "com.lyricautopsy.app.library.WaveformProjectionTest"`
- **Single device test class:** `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.library.TrackDetailPlaybackUiTest"`
- **Full suite:** `.\gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest`
- **Device-test compile only (no device needed):** `.\gradlew.bat :app:compileDebugAndroidTestKotlin`

### Host facts observed at baseline

- `local.properties` (untracked) sets `sdk.dir=D:\Code\AndroidSDK`; `ANDROID_HOME` is not set.
- The inherited `JAVA_HOME` points to `C:\Program Files\Java\jdk-17`, which does **not** exist on this host; `D:\Software\Java-jdk` does exist and the V1.3 runbook records it as the working JDK. Set `$env:JAVA_HOME` in each session before running Gradle.
- `GRADLE_USER_HOME=D:\Software\AS_SDK\Gradle`. `adb` resolves to `D:\Software\AS_SDK\platform-tools\adb.exe`.
- **No device or emulator was connected at baseline** (`adb devices` listed none), and the previously documented Nox instance is API 25, below the project's minSdk 26. Connected tests for this plan need an API 26+ device or emulator; JVM tests and compilation do not.
- `java -version` could not be executed in the planning session; confirm the JDK before the first build.

## Pre-Agreed Constraints

- **Testing seams:** Existing JVM seams plus new pure objects. Waveform: keep locking the existing projection functions and extend them for the new column cap; extract drawing geometry (pitch, bar width, track thickness, canvas height, column count) into pure functions beside them. Playback: keep the existing policy and coordinator tests with their fake engines; add a pure background policy keyed on playback purpose and a pure queue-navigation policy. The media session service stays a thin shell around the existing coordinator. Device tests read drawn columns from the editor's own bitmap and exercise the session, notification and headphone keys.
- **Confirmed product decisions:** The full song continues in the background alongside the current line. A new playback purpose distinguishes the reader's current line from intensive-listening work; the background policy reads purpose only. The background line queue is submitted by song detail to the playback layer and is in-memory only.
- **Implementation order:** The discovery record asks for V1.3 vocabulary tickets 23 and 24 to finish before implementation. Both are marked done on `feat/vocabulary-import`, and that branch is merged into this one, so the original prerequisite is satisfied.
- **Out of scope:** Reading lyrics embedded in audio tags; any change to V1.3 vocabulary import scope; merging this work into `feat/vocabulary-import` or `feat/lyric-formats`; re-decoding, changing the envelope interval, cache format or practice timeline; persisting the background queue or resuming after process death; changing the compact slider, word-selection layout, drag/nudge steps or the practice preferences format; changing review ratings, familiarity, scheduling or the review queue; external media clients such as Android Auto; any network or casting capability.
- **Evidence:** Record commands, results and remaining gaps in the ticket before marking a criterion complete. Keep screenshots and device captures outside the repository.

## Cross-Ticket Notes

<!-- Append-only: at the end of each batch, record 1–5 concise cross-ticket conventions, gotchas, or helper discoveries so the next session inherits them without re-reading diffs. -->

- Waveform drawing geometry lives beside the projection functions in `WaveformPeakMath.kt` (pitch 2 dp, bar 1 dp, track 0.5 dp, canvas 68 dp, column cap 1 200); only `PracticeLayout.WAVEFORM` consumes it — compact and word-selection layouts keep 48 dp and their original track.
- `PlaybackPurpose.CURRENT_LINE` is the only preview purpose that continues in the background (`BackgroundPlaybackPolicy`) and the only one the queue navigation steps through: `DefaultPlaybackCoordinator.playNextLine()/playPreviousLine()` and the session's previous/next commands ignore `PRACTICE`/`AUDITION`/`LYRIC_PREVIEW` previews.
- New `PlaybackController` seams are interface defaults (no-op) so every test fake keeps compiling; the real implementations live in `DefaultPlaybackCoordinator`, which remains the only owner of the main and preview engines.
- `PlaybackSessionPlayer` is a `SimpleBasePlayer` on the main looper with per-state commands: idle/parked/error → release only (empty playlist, no notification), full song → play/pause, current-line preview → play/pause plus previous/next; the notification and headphone keys all reach the coordinator's own methods.
- Host gotchas: run Gradle with `$env:JAVA_HOME="D:\Software\Java-jdk"`; the androidTest runner pre-grants `POST_NOTIFICATIONS`; on the 720×1280 emulator (API 35) the taller waveform canvas can push controls off screen, so device tests may need `performScrollTo()`; 16 lexeme/review viewport tests (`PracticeClipUiDeviceTest` 4, `Ticket34TouchTargetDeviceTest` 2, `ReviewPracticeUiTest` 10) plus `LyricVersionSwitchShellDeviceTest#openSongAndPlayAtSixSeconds` fail pre-existing at this baseline on this emulator; long emulator runs can abort once with `INSTRUMENTATION_ABORTED: System has crashed` — verify the device and re-run the class.
- Tickets 07–13 verified on MuMu on `127.0.0.1:16384` (V2241A, API 35, 900×1600) with `JAVA_HOME=C:/LAENV/jdk-17`, `ANDROID_HOME=C:/LAENV/android-sdk`, `GRADLE_USER_HOME=C:/LAENV/gradle`, `local.properties sdk.dir=C:/LAENV/android-sdk`. `INSTRUMENTATION_ABORTED` still recurs occasionally on long `TrackDetailPlaybackUiTest` runs; verify `adb devices` and re-run the class.
- Availability is one probe: `BackgroundPlaybackAvailability.canContinue(context)` now checks app-wide notifications, `PlaybackSessionService.isRunning` and the Media3 `default_channel_id` importance (awaiting creation ≠ blocked); `PlaybackSessionService` polls it every second, applies the ON_STOP unavailable fallback on a true→false transition while off screen, and `PlaybackSessionPlayer` uses it to withdraw Play and reject commands when off screen. `PlaybackController.setReaderOffScreen` is the lifecycle seam feeding `BackgroundPlaybackPolicy.mayControlOffScreen`.
- Focus and pass rules: `PlaybackEngineListener.onPermanentAudioFocusLoss` fires only for Media3's permanent `AUDIO_FOCUS_LOSS` (transient/ducking stay with Media3); `PlaybackPurpose.usesManagedPasses()` (`PRACTICE`, `CURRENT_LINE`) is the single pass-counting rule in `PreviewPolicy`, `DefaultPlaybackCoordinator` and `TrackDetailUi`, separate from background eligibility. `PlaybackSessionSnapshot` derives notification content and tap destination from one resolved active song/line.
- Queue and denial device checks: `isBackgroundPlayableLine` uses `isPreviewable` + `isLyricRangeAvailable` (50 ms minimum stays in practice editing). Denied-permission checks require `pm revoke ... POST_NOTIFICATIONS` and `-Pandroid.testInstrumentationRunnerArguments.keepNotificationsDenied=true`; blocked-channel checks must block `default_channel_id` only after playback creates it, and restore by deleting the channel for Media3 recreation.
