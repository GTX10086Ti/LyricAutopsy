# Waveform legibility and background playback of the current line — TODO

**Spec:** `docs/plans/waveform-background/spec.md`

Work any ticket whose blockers are done. Tickets 01–06 are complete. Start the review follow-up with Tickets 07 and 08 (P1). See [the runbook](RUNBOOK.md) for the full execution order.

---

## Ticket 01 — Waveform columns read as detail instead of one thick band

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** In the 波形选段 layout, neighbouring waveform bars no longer overlap, the selection track no longer flattens the middle of the amplitude, the waveform area is tall enough to read, and the number of columns follows the width of the editor. The learner can see where a sound rises and falls inside the passage, in song detail, in a lexeme context card and in a revealed review answer alike. Decoding, the 10 ms envelope, the shared preparation and peak cache, the window slicing, the single time-to-pixel mapping, the compact slider, the word-selection layout and the practice timeline all stay exactly as they are — only drawing changes.

### Acceptance criteria
- [x] A bar is always strictly narrower than the column pitch, so adjacent bars leave a visible gap at every editor width.
- [x] The column count is derived from the canvas width and the pitch, is never below one, and stays inside a raised but still bounded cap that a wide canvas no longer hits at the old limit.
- [x] The selection track and the inactive baseline are clearly thinner than the drawn bars, or are drawn underneath the waveform, so the amplitude inside the selection remains readable.
- [x] The waveform area is taller than before, within the agreed 64–72 dp range, and the amplitude scale still uses the canvas height.
- [x] Drawing geometry (pitch, bar width, track thickness, canvas height, column count) is exposed as pure functions beside the existing projection functions and locked by JVM tests, including the new cap.
- [x] The existing projection tests keep passing unchanged, proving slicing and the shared time-to-pixel mapping were not touched.
- [x] A device test reads the drawn columns from the editor's own bitmap and confirms a known impulse is visible with distinguishable neighbours, in both the line window and the full-song view.
- [x] Waveform sharing, restart and relink device tests stay green; fallback messages, loading states and the layout preference behave as before.
- [x] The compact slider, the word-selection layout, the drag gesture, overlapping-handle hit-testing and the playhead are unchanged.

**Verification** — Raised `WAVEFORM_MAX_COLUMNS` to 1 200; added pure drawing geometry beside the projection functions in `WaveformPeakMath.kt` (column pitch 2 dp, bar width 1 dp, track thickness 0.5 dp, canvas height 68 dp) and consumed it in the 波形选段 canvas in `TrackDetailUi.kt` (track drawn underneath the bars, 1 dp bars at a 2 dp pitch, 68 dp canvas; compact slider and word-selection keep 48 dp and the original track). Added `WaveformDrawingGeometryTest` (6 JVM tests) and `WaveformColumnDrawingDeviceTest` (bitmap read of a known impulse and distinguishable neighbours in the line window and in the full-song view), plus a raised-cap test in `WaveformProjectionTest` (13 tests; existing methods unchanged). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` and the two JVM test classes passed; on emulator-5554 (ABR-AL80, API 35) `WaveformColumnDrawingDeviceTest` + `PracticeWaveformRestartDeviceTest` + `PracticeWaveformSharingDeviceTest` passed 11/11 and `PracticeWaveformDecodeDeviceTest` 9/9. Three existing device-test helpers now scroll the mode tab / slider into view before acting because the taller canvas can push them below the 720×1280 viewport. `Ticket35WaveformRestartDeviceTest` prepare method passed; its 3 cross-process methods remain skipped by the class's pre-existing `Assume` contract.

---

## Ticket 02 — The current line becomes its own playback purpose and can be paused and resumed

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** The reader's 原句 and 单句循环 are distinguishable from intensive-listening work at the playback layer, and a playing line can be paused and resumed without losing its place. A pause keeps the current pass, the loop plan and the parked full-song position; resuming continues from where the line stopped. Intensive-listening drafts, the speaking gap between passes, boundary auditions and revealed review auditions keep their existing purposes and behaviour, and ordinary one-shot lyric previews are unchanged. This ticket delivers the playback vocabulary the background work depends on; nothing yet continues in the background.

### Acceptance criteria
- [x] A new playback purpose identifies the reader's current line; 原句 and 单句循环 requests carry it, while intensive-listening drafts, boundary auditions and review auditions keep the practice and audition purposes.
- [x] The single-line loop and the intensive-listening draft loop are distinguishable by purpose alone, even when both loop a range.
- [x] A preview can be paused and resumed through the playback controller, keeping the current pass, the planned pass count, the speed, the gap setting and the parked full-song position.
- [x] Pausing and resuming never restarts the pass, never adds a pass, and never resumes the full song by itself.
- [x] A pause followed by a stop, a replacement request or a failure behaves exactly as a stop would today; a late completion from a paused pass cannot finish or advance a newer request.
- [x] The controller keeps its existing threading contract; no cross-thread messaging is introduced.
- [x] Coordinator tests using the existing fake engines cover the new purpose end to end, including pause/resume and the unchanged practice and audition paths.
- [x] Existing foreground behaviour — ordinary one-shot lyric previews, intensive-listening editing, review ratings and scheduling — stays green.

**Verification** — Added `PlaybackPurpose.CURRENT_LINE`; the reader's 原句 (collapsed and expanded 精听) and 单句循环 now carry it, while draft 试听/循环, boundary auditions, `ExternalAnnotationDialog`, `PracticeContextCard` (lexeme context + review) and lexeme-mode `onPlayLine` keep `PRACTICE`/`AUDITION`/`LYRIC_PREVIEW`. `PreviewPolicy` counts passes and gaps for `CURRENT_LINE` loops, lets `CURRENT_LINE` park the full song without auto-resume, and adds `pausePreview()`/`resumePreview()` (new `PlaybackState.Previewing.paused`, `PausePreview`/`ResumePreview` commands) that keep pass, pass plan, speed, gap and the parked snapshot; a paused pass ignores late end/gap events, and pause→stop/replacement/failure behaves like stop. Added 13 policy tests and 9 coordinator tests on the existing fake engines, and updated the existing device tests that assert the reader's 原句/单句循环 purpose (plus one scroll into view before the lexeme card audition because of the taller waveform canvas). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1344 tests with 0 failures; on emulator-5554 (ABR-AL80, API 35) `TrackDetailPlaybackUiTest` 92/92, `TrackDetailTranslationUiTest` 8/8 and `PlaybackCoordinatorInstrumentedTest` 9/9 passed. The 16 remaining failures in `PracticeClipUiDeviceTest` (4), `Ticket34TouchTargetDeviceTest` (2) and `ReviewPracticeUiTest` (10) are pre-existing on this 720×1280 viewport: they reproduce with the waveform canvas held at its old 48 dp height and at the pre-Ticket-02 tree, in lexeme/review-card tests untouched by this ticket (stale V1.3 reading-layout expectations and off-screen card taps).

---

## Ticket 03 — A background line queue with previous and next navigation

- **Status:** done
- **Blocked by:** Ticket 02
- **What to build:** The playback layer holds an in-memory queue of the lines the learner can step through while the screen is off, independent of whether any composition is alive. Song detail submits it whenever the song opens, the displayed lyric version changes or the recording changes. Stepping forward or back moves to the adjacent playable line, keeps the current line at either end, skips lines that cannot be played, and carries over whether the line was looping. The queue is in-memory only; it is not persisted and does not survive process death.

### Acceptance criteria
- [x] The queue holds the song, the audio locator and, for every playable line, the line identity with its start and end; it lives in the playback layer, not in a composable.
- [x] Song detail submits the queue when the song opens, when the displayed lyric version changes and when the recording changes; a stale queue for a previous version or recording is replaced, never merged.
- [x] A line is playable only when its timing is usable and its range lies within the known recording; unplayable lines are skipped by navigation.
- [x] Next and previous move to the adjacent playable line and carry over the loop flag of the request that was playing.
- [x] At the first and last playable line, next and previous keep the current line and leave playback untouched.
- [x] Navigation is a pure decision layer, unit tested without Android: adjacency, boundary behaviour, skipping and loop carry-over.
- [x] The queue is dropped when playback is released, so no stale line can be reached after leaving the song.

**Verification** — Added `BackgroundLineQueue.kt` in the playback package: `BackgroundLine(lineId, startMs, endMs)`, `BackgroundLineQueue` (song id, audio locator, ordered playable lines, optional displayed-version and recording-revision identity), pure `isBackgroundPlayableLine`/`buildBackgroundLineQueue` (reusing `isPracticeRange` and `isLyricRangeAvailable`) and `BackgroundLineQueuePolicy` (`submit` wholesale replace, `clear`, `navigate` returning the adjacent playable line's `CURRENT_LINE` request carrying the playing request's loop flag, speed, repeat count and gap, or null at a boundary). `PlaybackController` gained default `submitBackgroundQueue`/`playNextLine`/`playPreviousLine`; `DefaultPlaybackCoordinator` holds the queue, navigates only from a live preview, leaves the engines untouched at boundaries and drops the queue in `release()`. Song detail submits the queue from a `LaunchedEffect` keyed on the song, displayed version, recording locator/revision/duration and the displayed lines; a version or recording change replaces the queue wholesale and a missing recording drops it. Added `BackgroundLineQueueTest` (12 JVM tests), 8 coordinator tests and 2 device tests in `TrackDetailPlaybackUiTest`. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1364 tests with 0 failures; on emulator-5554 `TrackDetailPlaybackUiTest` 94/94 and `TrackDetailTranslationUiTest` + `PlaybackCoordinatorInstrumentedTest` + `PracticeWaveformRestartDeviceTest` 23/23 passed. `LyricVersionSwitchShellDeviceTest` has one pre-existing timeout (`openSongAndPlayAtSixSeconds`) that reproduces at the pre-Ticket-03 tree; the known 16 pre-existing lexeme/review failures are unchanged.

---

## Ticket 04 — Media session service, notification, audio focus and wake mode

- **Status:** done
- **Blocked by:** Ticket 02
- **What to build:** Playback becomes visible and controllable outside the app. A media session service hosts the existing single playback coordinator, and the system is handed whichever player is currently producing sound — the long-lived main player or the short-lived preview player. Locking the screen no longer stops audio, the notification names the song and the current line and offers play/pause, and the app asks for notification permission where the platform requires it. The service is a thin shell: the coordinator stays the only owner of the players.

### Acceptance criteria
- [x] A media session library is added at the same version as the existing ExoPlayer dependency, and a media session service hosts the existing coordinator without duplicating player ownership.
- [x] The session's player delegates to whichever engine is currently audible and follows a change of ownership between the main and preview engines.
- [x] The engine enables audio focus handling and a local wake mode, so playback does not stop when the screen turns off; focus loss follows the platform policy.
- [x] The manifest declares the media playback foreground service, the notification, the wake lock permission and the media-playback foreground service type.
- [x] On Android 13 and later the notification permission is requested before background playback is relied on.
- [x] The notification shows the song and the current line and offers play and pause; play/pause maps onto the resumable pause from Ticket 02.
- [x] Session callbacks arrive on the thread the coordinator already requires; the threading contract is unchanged.
- [x] Device tests cover the session service, the notification's content and its play/pause action.
- [x] Foreground behaviour is unchanged when the app is in front; no notification is shown for audio that is not playing.

**Verification** — Added `androidx.media3:media3-session:1.4.1`; `Media3PlaybackEngine` builds its ExoPlayer with media `AudioAttributes` and `handleAudioFocus = true` plus `C.WAKE_MODE_LOCAL`. `PlaybackSessionService` (Hilt `@AndroidEntryPoint` thin `MediaSessionService`) hosts one `MediaSession` around `PlaybackSessionPlayer`, a `SimpleBasePlayer` on the main looper that reads the coordinator state, follows the currently audible engine (preview while a line is previewed, held or paused; main while the song plays or is paused) through `activePlaybackEngine()` / `addActiveEngineListener`, and routes play/pause to `resumePreview`/`pausePreview` or `pauseMain`/`resumeMain`; it never owns the engines. `PlaybackSessionPresentation` is the pure state + metadata → title/artist/current-line mapping, and `TrackDetailScreen` submits `NowPlayingMetadata` (song title/artist and line texts) beside the background queue. The notification title is the song and its text is the current line (artist for the full song), offering only play/pause (previous/next belongs to Ticket 06); idle, parked and error states expose no item so no notification is shown for audio that is not playing. Manifest declares `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `POST_NOTIFICATIONS` and the non-exported `PlaybackSessionService` with `foregroundServiceType="mediaPlayback"` and the Media3 service action. `MainActivity` requests `POST_NOTIFICATIONS` on API 33+ at launch and starts the session service in `onStart`; the androidTest runner grants the permission before the suite so the system dialog cannot cover tests. Added 9 presentation JVM tests, 5 coordinator tests and `PlaybackSessionServiceDeviceTest` (notification content, notification play/pause action on a looping current line, and the session following main→preview→parked ownership with play/pause through `MediaController`). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1378 tests; on emulator-5554 `PlaybackSessionServiceDeviceTest` + `PlaybackCoordinatorInstrumentedTest` + `MainActivityTest` passed 25/25. Remaining gap: the audio-focus/wake-mode flags live on the private ExoPlayer builder and are verified by code review rather than a device assertion.

---

## Ticket 05 — Leaving the foreground keeps the current line and the full song, and stops everything else

- **Status:** done
- **Blocked by:** Ticket 02, Ticket 04
- **What to build:** Locking the screen or switching to another app keeps the current line, the single-line loop and the full song playing. Everything that only makes sense on screen still stops: intensive-listening passes, the speaking gap between passes, boundary auditions, and the short auditions of a practice context card or a revealed review answer. Going back to the library still ends the session: playback stops, players are released and the notification disappears. If the app cannot show a notification or run its playback service, nothing continues in the background — the behaviour stays exactly as it is today.

### Acceptance criteria
- [x] Song detail on leaving the foreground keeps current-line playback, the single-line loop and full-song playback running.
- [x] Intensive-listening passes, the speaking gap between passes and pending boundary auditions stop on leaving the foreground, and a delayed callback from an interrupted pass cannot start a new pass.
- [x] Practice context cards and review screens keep stopping their short auditions when the app leaves the foreground, so a card that is no longer on screen can never sound.
- [x] Returning to the library stops playback, releases the players and removes the notification.
- [x] When the notification cannot be shown or the playback service cannot run, no audio continues in the background.
- [x] The background decision is a pure policy keyed on playback purpose, unit tested for each purpose and for the unavailable case; it never guesses from the caller.
- [x] Existing song-detail tests that assert leaving the screen stops a preview are narrowed to intensive listening and review auditions; current-line purposes are asserted to continue.
- [x] A parked full-song position survives background line playback, so an explicit resume still returns to where the song was interrupted.
- [x] Draft range, focused endpoint, speed, repeat plan and saved clips are untouched by leaving and returning to the foreground.

**Verification** — Added pure `BackgroundPlaybackPolicy` (`BackgroundPlaybackSubject.FullSong` / `Line(purpose)` → `CONTINUE` only for the full song and `CURRENT_LINE` when background is available; `STOP` for `PRACTICE`, `AUDITION`, `LYRIC_PREVIEW` and for everything when unavailable) with `BackgroundPlaybackPolicyTest` (7 JVM tests). `BackgroundPlaybackAvailability.canContinue(context)` requires notifications enabled and `PlaybackSessionService.isRunning`; production wiring in `LyricAutopsyApp` and `LexemeLookup` passes that probe via the new `backgroundPlaybackAvailable` seam. Song detail's `ON_STOP` now always cancels pending boundary auditions, stops practice, audition and ordinary-preview purposes through `stopPracticeAudio()` (which cancels queued gaps and invalidates their tokens), leaves current-line and full-song playback running when available, and pauses the full song when background is unavailable; `onBack`/dispose still stop, release players and drop queue/metadata so the notification disappears. `PracticeContextCard`'s `ON_STOP` now also stops a collapsed card's `PRACTICE`/`AUDITION` audition without ever stopping `CURRENT_LINE`. Narrowed `leavingTheScreenStopsPreviewAndReleasesPlayers` to intensive listening and added 9 lifecycle device tests in `TrackDetailPlaybackUiTest` (full song continues; 原句 and 单句循环 continue with draft range, focused endpoint, speed, repeat plan and saved clips intact; practice passes, speaking gap and pending boundary auditions stop; unavailable stops the line and pauses the song; parked position survives background line playback and explicit resume returns to it; back to library releases), plus `PracticeContextCardBackgroundDeviceTest` (2 tests), a coordinator parked-position test and a practice-gap late-callback test. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1387 tests; on emulator-5554 `TrackDetailPlaybackUiTest`, `PracticeContextCardBackgroundDeviceTest`, `PlaybackSessionServiceDeviceTest`, `PlaybackCoordinatorInstrumentedTest`, `MainActivityTest` and `TrackDetailTranslationUiTest` passed 138/138.

---

## Ticket 06 — Headphone keys, notification line controls and returning to the playing line

- **Status:** done
- **Blocked by:** Ticket 03, Ticket 04, Ticket 05
- **What to build:** The learner can move through the song without touching the screen. A single headphone click pauses or resumes the current line; the next and previous keys step through the playable lines from the background queue. The notification offers previous line and next line alongside play/pause, and tapping it opens the app on that song with that line selected. Coming back to the app, the reader shows the line that is playing — including a line reached from the notification or the headphones — so the screen and the audio always agree.

### Acceptance criteria
- [x] A single headphone click pauses and resumes the current line, including a looping line, without losing the pass or the parked full-song position.
- [x] The next and previous headphone keys move to the adjacent playable line from the background queue; at either end the current line stays selected and playback is untouched.
- [x] The notification offers previous line, play/pause and next line, and its actions reach the same queue navigation.
- [x] Tapping the notification opens the app on that song with that line selected, through an activity entry point that carries the song and line identity.
- [x] On return to the foreground the reader selects the line that is playing, including one reached from the notification or the headphones.
- [x] The notification never offers a control for audio that is not playing, and disappears once playback stops for good.
- [x] Device tests cover the headphone keys, the notification's line controls, the tap-to-return path and the selection on return.
- [x] Existing reader playback, intensive-listening editing, review rating and waveform suites stay green.

**Verification** — `PlaybackSessionPlayer` now advertises per-state commands: idle/parked/error offer only release (no control for silent audio), the full song offers play/pause, and a line preview adds `COMMAND_SEEK_TO_PREVIOUS`/`COMMAND_SEEK_TO_NEXT`; `handleSeek` routes previous/next to `coordinator.playPreviousLine()`/`playNextLine()` (the coordinator's queue navigation leaves state and engine untouched at either boundary). `PlaybackSessionService` sets a session activity from the pure `playbackSessionEntryPoint(state, nowPlaying)` mapping (refreshed on coordinator publishes), and a `MediaSession.Callback` routes a single `KEYCODE_HEADSETHOOK` through the player's play/pause path (`pausePreview`/`resumePreview` for a line, preserving pass, loop plan and parked song; `pauseMain`/`resumeMain` for the song). `PlaybackSessionEntry` builds the `MainActivity` PendingIntent/Intent carrying the song and line identity; `MainActivity` is `singleTop`, parses the entry intent on cold `onCreate` and `onNewIntent`, and `LyricAutopsyApp` opens `TrackDetailIdentity(trackId, initialLineId)` through its existing deep-link resolution. `TrackDetailScreen` selects the playing `CURRENT_LINE` line both while alive and on `ON_START` without touching playback, draft range, focus, speed, repeat plan or preferences; a reader freshly opened from a notification tap no longer stops the already-playing line on its first unresolved source/duration emission. Added 6 entry-point JVM tests (13 in `PlaybackSessionPresentationTest`), 5 new session device tests (headphone single click on a looping line; headphone next/previous through the queue and boundary; notification's three actions driving navigation; session activity; notification returning after release) and `PlaybackNotificationReturnDeviceTest` (2 tests: notification tap opens the song with that line selected and next-line updates it; intent round-trip), plus 3 reader device tests. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1393 tests; on emulator-5554 `PlaybackSessionServiceDeviceTest` + `PlaybackNotificationReturnDeviceTest` + `PlaybackCoordinatorInstrumentedTest` + `MainActivityTest` + `PracticeContextCardBackgroundDeviceTest` passed 34/34, `TrackDetailPlaybackUiTest` 106/106 and `TrackDetailTranslationUiTest` + `PracticeWaveformRestartDeviceTest` 14/14. The known pre-existing 16 lexeme/review viewport failures and `LyricVersionSwitchShellDeviceTest#openSongAndPlayAtSixSeconds` remain unchanged. Remaining gap: cold-start (`onCreate` with entry extras) is covered by parse round-trip and the same effect path, not an end-to-end fresh-process device test.

---

## Ticket 07 — Keep playback controls in sync after audio-focus loss

- **Status:** done
- **Priority:** P1 · Ticket 04
- **Blocked by:** Ticket 04
- **What to build:** When another app takes audio focus permanently, reflect the active engine’s pause in the coordinator, reader and media session. A single headphone click should resume when focus can be acquired again.

### Acceptance criteria
- [x] Permanent focus loss during a full song or current line changes the notification action to Play. The first toggle resumes at the held position, preserving the line’s pass, loop plan and parked song.
- [x] Transient suppression and ducking retain Media3’s focus behaviour. A user pause during an interruption stays paused after focus returns.
- [x] Events from a replaced engine cannot pause its successor. A scheduled gap still follows the existing pass rules.
- [x] Coordinator tests cover both engines and stale events. A device test exercises focus loss and one-click resume through the session.

**Verification** — Added `PlaybackEngineListener.onPermanentAudioFocusLoss` (interface default) and `Media3PlaybackEngine.onPlayWhenReadyChanged` firing only for `playWhenReady=false` with `PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS`, leaving transient suppression and ducking to Media3. `DefaultPlaybackCoordinator` reflects that pause via `policy.pausePreview()` or `policy.onMainPaused(...)` for the owned engine only (ignoring replaced engines and a parked main engine during a preview), so the reader, notification and session offer Play and the first headset toggle resumes at the held position. Added 6 coordinator tests (stale engine callbacks, both engines, gap pass rules) and 3 device tests in `PlaybackSessionServiceDeviceTest` using `AudioManager` focus owners (permanent loss → Play action + first headphone click resumes current line / full song; transient loss and user pause during interruption). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1400 tests with 0 failures; on MuMu V2241A (API 35, 900×1600) `PlaybackSessionServiceDeviceTest` passed 10/10, `TrackDetailPlaybackUiTest` 106/106, `PlaybackNotificationReturnDeviceTest,PlaybackCoordinatorInstrumentedTest` 11/11. Physical headphones and third-party focus owners were not tested; the known baseline device failures were not re-run.

---

## Ticket 08 — Prevent off-screen resume when background playback is unavailable

- **Status:** done
- **Priority:** P1 · Tickets 05 and 06
- **Blocked by:** Tickets 05 and 06
- **What to build:** Enforce the background decision when a session command arrives as well as when the reader stops. A paused song currently accepts Play after the unavailable fallback.

### Acceptance criteria
- [x] With notifications denied and the service running, leaving the reader pauses a playing song and stops a current line. An already paused song also stays silent.
- [x] While off screen and unavailable, the session withdraws Play and rejects headset toggles and late controller Play commands, preserving the parked position.
- [x] Returning to the foreground or restoring availability permits explicit resume without starting audio automatically. Normal background controls still work when available.
- [x] Policy and device tests cover denial, a command after ON_STOP, recovery and the available case.

**Verification** — Added `BackgroundPlaybackPolicy.subjectOf`/`decide(state, backgroundAvailable)`/`mayControlOffScreen` and `PlaybackController.setReaderOffScreen`/`isReaderOffScreen` interface defaults; `TrackDetailScreen` reports ON_START/ON_STOP and `DefaultPlaybackCoordinator` publishes on transition without touching engines or auto-starting. `PlaybackSessionPlayer` takes a `backgroundAvailable` probe, withdraws Play (`IDLE_COMMANDS`, empty idle playlist) and rejects `handleSetPlayWhenReady`/`handleSeek` when off screen and unavailable; `PlaybackSessionService` supplies `BackgroundPlaybackAvailability.canContinue` and refreshes session state when availability changes (1 s watcher, since permission/channel changes do not deliver a reliable broadcast). Added policy and coordinator JVM tests, `PlaybackSessionServiceDeniedDeviceTest` (external `pm revoke` + `keepNotificationsDenied=true` runner argument, restores permission in `@AfterClass`), and device tests for denial/post-ON_STOP commands, recovery and the available case. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1404 tests with 0 failures; on MuMu V2241A (API 35) `PlaybackSessionServiceDeviceTest` 11/11, `TrackDetailPlaybackUiTest` 107/107, `PlaybackNotificationReturnDeviceTest,PlaybackCoordinatorInstrumentedTest,PracticeContextCardBackgroundDeviceTest,RelinkAudioPlaybackDeviceTest` 14/14, `PlaybackSessionServiceDeniedDeviceTest` 1/1.

---

## Ticket 09 — Detect a blocked playback notification channel

- **Status:** done
- **Priority:** P2 · Ticket 05
- **Blocked by:** Ticket 08
- **What to build:** Extend `BackgroundPlaybackAvailability` to check the channel used by the Media3 notification provider. App-wide notification access alone cannot establish whether the playback channel is enabled.

### Acceptance criteria
- [x] On API 26+, an existing playback channel with `IMPORTANCE_NONE` triggers the unavailable fallback for both a song and a current line, including subsequent resume attempts.
- [x] A blocked unrelated channel has no effect. Distinguish a channel awaiting first creation from one the user disabled. Keep the app-wide and service checks.
- [x] JVM tests cover the channel states. A device check blocks only the playback channel with app notifications enabled, verifies silence off screen, then restores the channel and verifies normal playback.

**Verification** — Added `PlaybackNotificationChannelState` (`NOT_YET_CREATED`/`ENABLED`/`BLOCKED`), `PLAYBACK_CHANNEL_ID` from `DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID` (the provider `PlaybackNotificationProvider` extends without overriding the channel), pure `playbackChannelStateOf` and `canContinue(notificationsEnabled, serviceRunning, channelState)`. `canContinue(context)` now also reads the playback channel's importance, keeping app-wide and service checks; blocked unrelated channels and an uncreated channel stay available. Added 6 channel-state JVM tests in `BackgroundPlaybackPolicyTest` and `PlaybackSessionServiceBlockedChannelDeviceTest` (blocks only `default_channel_id` with app notifications enabled after playback creates the channel, verifies song and current-line silence off screen, withdrawn Play and silent late Play/headphone commands, then restores the channel for Media3 recreation and normal playback). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1410 tests with 0 failures; on MuMu V2241A (API 35) `PlaybackSessionServiceBlockedChannelDeviceTest` 1/1, `PlaybackSessionServiceDeviceTest,PlaybackNotificationReturnDeviceTest,PlaybackCoordinatorInstrumentedTest` 23/23 combined, library playback classes 110/110, `PlaybackSessionServiceDeniedDeviceTest` 1/1. Android can re-enable a blocked channel on foreground-service notification post, so the device test blocks after channel creation and restores by deleting the channel for recreation.

---

## Ticket 10 — Navigate every line the reader can preview

- **Status:** done
- **Priority:** P2 · Ticket 03
- **Blocked by:** Ticket 03
- **What to build:** Use the reader’s 原句 timing and recording checks for queue membership. Keep the 50 ms minimum confined to practice editing.

### Acceptance criteria
- [x] A valid 40 ms line between two playable neighbours can be reached from either side. Starting 原句 on that line allows both Previous and Next.
- [x] Invalid, empty, reversed and out-of-recording ranges remain excluded. Unknown duration follows the reader’s rule. Boundary behaviour and loop carry-over stay unchanged.
- [x] Update the short-range expectations in `BackgroundLineQueueTest`, cover navigation in both directions through the coordinator and retain the practice minimum tests.

**Verification** — `isBackgroundPlayableLine` now uses the reader's `isPreviewable` together with `isLyricRangeAvailable` instead of `isPracticeRange`, so the 50 ms minimum stays confined to practice editing while every line the reader can preview (including a valid 40 ms line) enters the queue. Updated the short-range expectations in `BackgroundLineQueueTest`, added 40 ms reachability from either side at policy and coordinator seams (`DefaultPlaybackCoordinatorTest`), retained the `isPracticeRange` 50 ms guard and invalid/empty/reversed/out-of-recording/unknown-duration/boundary/loop-carry-over tests, and updated the song-detail queue expectation in `TrackDetailPlaybackUiTest`. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1413 tests with 0 failures; on MuMu V2241A (API 35) `TrackDetailPlaybackUiTest` 107/107.

---

## Ticket 11 — Share the rule for counting loop passes

- **Status:** done
- **Category:** Maintainability · Ticket 02
- **Blocked by:** Ticket 02
- **What to build:** Give `PlaybackPurpose` one predicate for loops whose passes the policy counts. Use it in `PreviewPolicy`, `DefaultPlaybackCoordinator` and `TrackDetailUi`.

### Acceptance criteria
- [x] Only PRACTICE and CURRENT_LINE use policy-managed passes. The engine never repeats those clips independently, and the reader displays the same plan.
- [x] Tests cover all purposes, finite and unlimited loops, gaps and one-shot playback. Background eligibility remains a separate decision.

**Verification** — Added `PlaybackPurpose.usesManagedPasses()` (`PRACTICE` and `CURRENT_LINE` only) and replaced the three duplicated predicates in `PreviewPolicy`, `DefaultPlaybackCoordinator` (`engineLoop = request.loop && !purpose.usesManagedPasses()`) and `TrackDetailUi`'s `LyricLineBrowser` pass/total/gap display. Added 5 JVM tests across `PreviewPolicyTest` and `DefaultPlaybackCoordinatorTest` covering all four purposes, finite/unlimited loops, gaps, one-shot playback, fake-engine loop flags and the independence of `BackgroundPlaybackPolicy`. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1418 tests with 0 failures; on MuMu V2241A (API 35) `TrackDetailPlaybackUiTest` 107/107 and `PlaybackSessionServiceDeviceTest` 11/11.

---

## Ticket 12 — Derive notification content and tap destination together

- **Status:** done
- **Category:** Maintainability · Tickets 04 and 06
- **Blocked by:** Tickets 04 and 06
- **What to build:** Resolve the active song or line once in `PlaybackSessionPresentation.kt` and use that identity for both visible metadata and the activity entry point.

### Acceptance criteria
- [x] Playing, paused and waiting states keep their current actions and destination. A line change updates both the displayed text and the target line.
- [x] Missing metadata never sends a tap to a stale song. Idle, parked and error states expose no active item or destination.
- [x] Presentation tests check both outputs together. The notification return device tests still pass.

**Verification** — Added `ActivePlayback` and `playbackSessionSnapshot` in `PlaybackSessionPresentation.kt`, resolving the active song or line once and deriving both `PlaybackSessionPresentation` and `PlaybackSessionEntryPoint` from that identity; the existing `playbackSessionPresentation` and `playbackSessionEntryPoint` functions now delegate to the snapshot, so `PlaybackSessionPlayer` and `PlaybackSessionService` are unchanged. Missing/unusable metadata yields no tap destination, and idle/parked/error expose neither item nor destination. Updated all 12 `PlaybackSessionPresentationTest` cases to assert both outputs together, including a line change updating text and target line. `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1415 tests with 0 failures; on MuMu V2241A (API 35) `PlaybackNotificationReturnDeviceTest,PlaybackSessionServiceDeviceTest` 13/13 and `PlaybackNotificationReturnDeviceTest` 2/2.

---

## Ticket 13 — Read the displayed line’s pass plan once

- **Status:** todo
- **Category:** Maintainability · Ticket 02
- **Blocked by:** Ticket 11
- **What to build:** In `LyricLineBrowser`, match the preview to the row’s line and managed purpose once. Read the pass, total passes and waiting gap from that same match.

### Acceptance criteria
- [x] The matching row shows the active pass, total and gap for practice and current-line loops.
- [x] Other rows and unrelated previews retain the existing defaults of pass one, configured repeat count and zero wait.
- [x] Reader playback tests cover a line change and a waiting gap without changing draft or repeat settings.

**Verification** — `LyricLineBrowser` now computes `managedPassPreview` once per row (`preview.lineId == line.lyricLineId && preview.purpose.usesManagedPasses()`) and derives `practicePass`, `practiceTotalPasses` and `waitingGapMs` from that single match. Added `readerPlaybackShowsOneMatchedLinePassPlanAcrossLineChangesAndWaits` in `TrackDetailPlaybackUiTest` covering pass/total/gap on the matching row across a line change and a waiting gap, defaults on other rows and unrelated previews, and unchanged draft/repeat/speed/gap preferences (red-to-green against a deliberately dropped `usesManagedPasses` guard). `:app:compileDebugKotlin`, `:app:compileDebugAndroidTestKotlin`, `:app:lintDebug` passed; `:app:testDebugUnitTest` passed 1415 tests with 0 failures; on MuMu V2241A (API 35) `TrackDetailPlaybackUiTest` 108/108 after one known `INSTRUMENTATION_ABORTED: System has crashed` emulator abort on the first attempt.
