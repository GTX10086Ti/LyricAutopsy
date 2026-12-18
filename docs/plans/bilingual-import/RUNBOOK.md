# V1.2 · File selection, bilingual lyrics and lyric versions — Execution Runbook

- **Baseline commit (`docs_commit_sha`)** — `a57423e33010ff900c306fa422c2b1169179281f`
- **Spec** — `docs/plans/bilingual-import/spec.md`
- **TODO** — `docs/plans/bilingual-import/TODO.md`
- **Total tickets** — 42, with 40 complete through 81a36b4. The original baseline had 36 tickets, 23 complete and 13 open.
- **Initial frontier** — 20a, 20c, 20d, 20f, 20g, 20h, 21, 22, 23, 25. Prioritize review fixes 20a–20h. Completing 20a unlocks 20b. Completing 20b and 20c unlocks 20e since 18 is done. Ticket 26 closes verification after all remaining dependencies.
- **Batch policy** — Default 8–12 tickets per session, 5–8 for heavy tickets. One commit per ticket. Work sequentially in the shared working tree unless isolated worktrees are explicitly enabled.

## References & Standards

- **Stack** — Android Kotlin, Jetpack Compose, Room v14, Hilt and KSP. Use the Gradle wrapper and Kotlin DSL in `app/build.gradle.kts`. Minimum SDK 26, compile and target SDK 35.
- **Domain glossary** — `CONTEXT.md`
- **ADRs** — No tracked `docs/adr/` files at baseline.
- **Coding standards** — No tracked `CODING_STANDARDS.md` or `AGENTS.md`. Follow the [implementation contract and evidence rules](TODO.md#implementation-contract), [database guide](database.md) and [reference SQL](migration-13-14.sql).
- **Prototype** — [STORYBOARD.html](STORYBOARD.html), variant A, archived on `codex/prototype-bilingual-import` at `44001f1`. Follow the spec’s Further Notes if the file is missing.

## Verification Commands

Run from the repository root in PowerShell. Device tests require a connected Android device or emulator.

- **Typecheck** — `.\gradlew.bat :app:compileDebugKotlin`
- **Lint** — `.\gradlew.bat :app:lintDebug`
- **Single JVM test class** — `.\gradlew.bat :app:testDebugUnitTest --tests "com.lyricautopsy.app.lyricimport.ReliableInlineSpansTest"`
- **Single device test class** — `.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.lyricautopsy.app.audioimport.ImportStateFlowTest"`
- **Full debug suite** — `.\gradlew.bat :app:testDebugUnitTest :app:connectedDebugAndroidTest`
- **Supplemental SQLite probes** — `.\docs\plans\bilingual-import\verify-migration.ps1`

## Pre-Agreed Constraints

- **Testing seams** — Follow the [seven testing decisions](spec.md#testing-decisions). Exercise import → Song details → review through real repositories with picker and playback substitutes at the app boundary. Cover both providers, all seven rules, duplicate decisions, version switches, retained learner data, deletion and audio recovery. Use populated Room databases, injected failures, reopen checks and v1/v2 round trips. Verify real provider availability, grant loss and audible playback on a device. Record requests and audible results separately.
- **Evidence** — Mark criteria complete only after recording commands, results, affected frames, stories, database sections and remaining gaps in the ticket. Keep labeled screenshots outside Git in `../LA_screenshot/`.
- **Persistence** — Probe, parse and hash before Room writes. Recheck ownership and freshness inside the transaction. Roll back on failure. Preserve Song, version, Lexeme and clip identities.
- **Out of scope** — Batch UI, incomplete initial Songs, managed audio copies during selection, broad storage access, built-in browsing, automatic translation, singer recognition, multiple translations per line, reversed ordering, combined rules, per-line editing, automatic sync correction or occurrence playback, extra subtitle formats, cross-version matching and undo.

## Cross-Ticket Notes

<!-- Append 1–5 notes after each batch. -->

- The baseline includes Ticket 24. Readable temporary audio should advance with a warning. Ticket 20h covers the stale retry assertion documented under Ticket 20.
- Batch 20a–20h complete through b1abe03. Tickets 21, 22, 23 and 25 are ready. Ticket 26 remains blocked. MuMu API 35 appears twice in adb. Set `$env:ANDROID_SERIAL='127.0.0.1:16384'` before running connected tests.
- For 21 and 23 reuse the eager reviewed digest, exact content comparison and shared LRC picker launcher. Keep the requested route until fallback is resolved. For split-line timing, undo translation offsets using the unclamped start. Use the reader’s recovered intervals for availability.
- REPLACE now compares the active selection with the preview snapshot. Preview again before a repeat restore. The v1/v2 restore tests cover failed guards, projection rollback and staged audio cleanup.
- Final batch checks passed compile, lint, 1,165 JVM tests and a combined 51 picker/media device tests. Screenshots are in `../LA_screenshot/LA20h/`. One earlier combined run lost focus in the exact-match UI test. Real providers, grant loss, audible playback, manual accessibility and the full connected suite remain for release verification.
- Tickets 21, 22 and 23 committed through f788e8e. Ticket 25 implementation committed at 95e6bff. MuMu and Windows output meters confirmed the tone signal, but the host was muted. Its TODO evidence lists the focused command and remaining audible check. Ticket 26 is blocked. Captures are under ../LA_screenshot/ticket-21 through ticket-23 and ticket-25.
- The reviewed import entry point is now decideReviewed. Fakes intercepting saves must intercept that method. Relink uses previewRelink and confirmRelink with a captured primary source. Match the old fixture duration to the generated WAV to exercise direct replacement without a warning.
- Before the final range explanation change, the full debug suite on MuMu API 35 ran 818 device tests with 3 skipped and 4 failures. The SQLite probes passed. After the change a 19-test rerun reproduced ExternalAnnotationApplyDeviceTest (2 added vs 1 added and 1 skipped), LyricVersionManagementShellDeviceTest (word timing marker at the end of the line) and TrackDetailReachabilityShellTest (mode_lexemes visibility at line 232). TrackDetailVersionSwitchUiTest passed on rerun after a closed connection pool. Resolve and rerun before release.
- Both audio picker intents resolve only to DocumentsUI on this emulator. No screen reader is enabled. System audio capture failed to initialize even after reset. Keep provider, grant loss, manual accessibility and listening checks separate from automated playback state.
- Four regression tickets 25a–25d bring the plan to 40 tickets. Each can proceed independently of the listening check. All four block final verification.
- Batch 0bb1d49 through 81a36b4 closed 25d–25f. All six regression tickets 25a–25f passed together. Close Room after the Compose rule disposes collectors. Wait for the selected version or seeded Song and configuration before tapping. Direct keyboard dismissal to the dialog window. See ../LA_screenshot/ticket-25f/ for S4.04.
- On MuMu V2241A API 35, serial 127.0.0.1:16384, .\gradlew.bat :app:compileDebugKotlin :app:lintDebug :app:testDebugUnitTest :app:connectedDebugAndroidTest passed at 81a36b4. XML reports show 1,177 JVM passes and 815 connected passes, 3 skipped, 0 failures. All 12 verify-migration.ps1 probes passed. An earlier run on the previous revision aborted after an Android system_server SIGSEGV. ReviewRecallUiTest passed in isolation with the screen tests and in the final suite.
- The three skips require app restarts. All four stages of Ticket35WaveformRestartDeviceTest passed separately using the [documented process restart sequence](../../listening-practice/traces/ticket35-device-evidence.md), preserving the installed APKs between stages. Use XML totals because Gradle counted skips again in the final progress line.
- Ticket 25 is complete at 517699d, including the user-confirmed audible repeat on MuMu. Ticket 26 remains open. Full tests and 12 SQLite probes passed, but only 36 of 54 Android storyboard frames have captures. MuMu resolves only DocumentsUI and has no enabled or installed screen reader, so third-party provider/grant-loss and screen-reader checks remain unavailable here.
- On 2026-12-19, RelinkAudioPlaybackDeviceTest passed on MuMu; Android player started/stopped on speaker. The user confirmed hearing the 700 ms tone on the repeat. Ticket 25 is done. Ticket 26 remains blocked on the 54-frame walkthrough and unavailable provider/screen-reader setup.
