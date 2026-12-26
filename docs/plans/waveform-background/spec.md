# Waveform legibility and background playback of the current line

Follow-up to the [discovery record](discover.md). Branch `feat/waveform-and-background-playback`, baseline `feat/vocabulary-import` @ `29bc2eb`.

## Problem Statement

When I practice a line with **波形选段**, the waveform is one thick band. I cannot see where a sound rises or falls inside the passage, so the waveform gives me nothing that the compact slider does not. The recording is decoded finely enough; the drawing is what throws the detail away.

When I lock the screen or switch to another app while a line is playing, the sound stops. My headphones cannot skip to the next line, and there is no way to pause from the lock screen or the notification shade. I can only keep a line playing by keeping the app in front of me, which is exactly what I do not want while I repeat a phrase aloud.

## Solution

Draw the waveform so that neighbouring columns no longer overlap, keep the selection track from flattening the middle of the amplitude, and give the waveform enough height to read.

Keep the current line — including the single-line loop — and the full song playing when the screen turns off or the app loses the foreground. Show a media notification with the song and the current line, with play/pause and previous/next line. Let the headphone keys move between playable lines and toggle playback. Tapping the notification returns to that song and line. Short listening work that only makes sense on screen — intensive listening passes, the speaking gap between passes, boundary auditions and revealed review auditions — still stops when the app leaves the foreground. Leaving the song back to the library still stops and releases playback.

## User Stories

### Reading the waveform

1. As a learner, I want neighbouring waveform columns to stay separate, so that I can see individual rises and falls instead of a solid band.
2. As a learner, I want the selection track to be visibly thinner than the waveform or drawn underneath it, so that the amplitude inside my selection is not flattened.
3. As a learner, I want a taller waveform area, so that a quiet syllable is still distinguishable from silence.
4. As a learner, I want the number of columns to follow the width of the editor, so that a wide screen shows more detail rather than the same coarse picture.
5. As a learner, I want a wide screen not to be capped at the current column limit, so that detail keeps scaling with the canvas.
6. As a learner, I want the waveform to keep using the same song clock as the handles and the playhead, so that a sound and a boundary at the same timestamp stay on the same pixel.
7. As a learner, I want the surrounding lyric context and the full-song view to keep their existing slicing behaviour, so that a short late passage still keeps its detail.
8. As a learner, I want the compact slider and the word-selection layout to be unaffected, so that only the waveform layout changes.
9. As a learner, I want the fallback messages, the loading states and the shared waveform preparation to behave exactly as before, so that a missing or slow recording is explained the same way.
10. As a learner, I want the same improved waveform in song detail, in a lexeme context card and in a revealed review answer, so that all three practice surfaces read the same.

### Keeping the current line playing

11. As a learner, I want the line I am playing to keep playing when I lock the screen, so that I can repeat it aloud without holding the phone awake.
12. As a learner, I want the line I am playing to keep playing when I switch to another app, so that I can look something up and come back.
13. As a learner, I want the single-line loop to keep looping in the background, so that hands-free repetition works with the screen off.
14. As a learner, I want the full song to keep playing in the background, so that ordinary listening is not interrupted by the lock screen.
15. As a learner, I want a media notification that names the song and the current line, so that I know what is playing without opening the app.
16. As a learner, I want to pause and resume from the notification, so that I can stop without unlocking the phone.
17. As a learner, I want to tap the notification and land on that song with that line selected, so that I return to the exact passage.
18. As a learner, I want the notification to disappear when playback stops for good, so that it never advertises audio that is not playing.
19. As a learner, I want playback to stop instead of continuing silently in the background when the app cannot show a notification or run its playback service, so that audio never plays where I cannot control it.
20. As a learner, I want the app to ask for notification permission on the versions that require it, so that background playback is actually visible and controllable.

### Headphones

21. As a learner, I want a single headphone click to pause or resume the current line, so that I can stop while speaking.
22. As a learner, I want the next-track headphone key to move to the next playable line, so that I can walk through a verse without touching the screen.
23. As a learner, I want the previous-track headphone key to move to the previous playable line, so that I can go back to a line I missed.
24. As a learner, I want the current line to stay selected at the first and last playable line, so that a key press at the boundary never plays something else or stops the audio.
25. As a learner, I want lines that cannot be played to be skipped by the queue, so that a key press never lands on a line with invalid timing or a range beyond the recording.

### What still stops

26. As a learner, I want an intensive-listening pass to stop when I leave the foreground, so that a draft range never keeps sounding off screen.
27. As a learner, I want the speaking gap between passes to be cancelled when I leave the foreground, so that the next pass never starts by itself while I am away.
28. As a learner, I want a boundary audition to stop when I leave the foreground, so that an automatic preview of an edited boundary never sounds off screen.
29. As a learner, I want a revealed review answer's short audition to stop when I leave the foreground, so that the next card's audio is never played in the background.
30. As a learner, I want playback to stop and be released when I go back to the library, so that leaving the song always ends the session.
31. As a learner, I want a queued or delayed sound from a card I already left to stay cancelled, so that a late timer can never restart an old clip.

### Returning to the app

32. As a learner, I want the line I was listening to in the background to be the selected line when I come back, so that the screen and the audio agree.
33. As a learner, I want a line change made from the notification or the headphones to be reflected in the reader on return, so that I do not have to find it again.
34. As a learner, I want my draft range, focused endpoint, speed, repeat plan and saved clips untouched by background playback, so that returning does not change what I was editing.
35. As a learner, I want a parked full-song position to survive background line playback, so that an explicit resume still returns to where the song was interrupted.
36. As a learner, I want existing foreground behaviour — ordinary one-shot lyric previews, intensive-listening editing, review ratings and scheduling — to be unchanged, so that the background session does not rewrite what already works.

## Implementation Decisions

### Waveform drawing

- The 10 ms envelope, the shared preparation and peak cache, the access probe, the revision identity, the window slicing and the single time-to-pixel mapping all stay as they are. Only drawing changes. No decode, no cache format and no practice timeline is touched.
- Column geometry becomes a pure, testable decision: a column pitch of 2 dp with a bar width of 1 dp, so a bar is always strictly narrower than the pitch and neighbouring bars leave a visible gap. The column count is derived from the canvas width and the pitch, not from a fixed 1 dp step.
- The column cap stays as a memory/drawing bound but is raised so that a wide canvas is not clamped at the current limit; the count function keeps returning at least one column and never exceeds the cap.
- The selection track is drawn underneath the waveform or reduced until it is clearly thinner than the drawn bars, so it can no longer cover the middle of the amplitude. The inactive baseline follows the same rule.
- The waveform canvas grows from its current height to roughly 64–72 dp. The amplitude scale keeps using the canvas height, so a taller canvas means a taller bar for the same peak.
- Drawing geometry is extracted into pure functions next to the existing projection functions, so that pitch, bar width, track thickness and canvas height can be asserted on the JVM without a device. The canvas composable only consumes those values.
- The compact slider, the word-selection layout, the drag gesture, the hit-testing of overlapping handles and the playhead rendering are unchanged. The waveform layout preference and its persistence are unchanged.

### Background playback

- A media session library is added at the same version as the existing ExoPlayer dependency. A media session service hosts the existing single playback coordinator; the coordinator remains the one owner of the main player and the preview player, and the service is a thin shell around it.
- The session layer must hand the system whichever player is currently producing sound. The coordinator owns two engines — the long-lived main engine and the short-lived preview engine — so the session's player is an adapter that delegates to the audible one and follows a change of ownership.
- The engine enables audio focus handling and a local wake mode so that playback does not stop when the screen turns off. Audio focus loss follows the platform's own policy.
- The manifest declares the media playback foreground service, the notification, the wake lock permission and the media-playback foreground service type. On Android 13 and later the notification permission is requested before background playback is relied on.
- The notification shows the song and the current line and offers play/pause, previous line and next line. Tapping it opens the app on that song with that line selected, through an activity entry point that carries the song and line identity.
- Preview playback gains a resumable pause. Today the controller can only stop a preview; the notification and a headphone click need pause and resume that keep the current pass, the loop plan and the parked full-song position intact.
- A new playback purpose distinguishes the current line from intensive-listening work. The reader's original-line playback and the single-line loop use it; the intensive-listening draft, the speaking gap, boundary auditions and revealed review auditions keep the existing practice and audition purposes. The background policy is decided by purpose, never by guessing from the caller.
- The single-line loop must not be confused with the intensive-listening draft loop. Both can loop a range; only the current-line purpose may continue in the background.
- Song detail on leaving the foreground keeps the current-line purpose and full-song playback running, and stops practice and audition purposes together with any queued speaking gap and any pending boundary audition. A delayed callback from an interrupted pass must not start a new pass.
- Practice context cards and the review screens keep stopping their short auditions when the app leaves the foreground, so a card that is no longer on screen can never sound.
- Returning to the library still stops and releases playback and removes the notification. Leaving the song is the end of the session.
- If the notification cannot be shown or the playback service cannot run, background continuation is not attempted: the current line and the full song stop when the app leaves the foreground, exactly as they do today.
- A background line queue is held by the playback layer, not by the composition. Song detail submits it whenever the song opens, the displayed lyric version changes or the recording changes. It contains the song, the audio locator and, for every playable line, the line identity, its start and end, and whether the current request loops. It is in-memory only.
- Previous/next navigation walks that queue: it moves to the adjacent playable line, keeps the current line at either boundary, and carries over the loop flag of the request that was playing. A line is playable when its timing is usable and its range lies within the known recording.
- When the app returns to the foreground, the reader selects the line that is playing, including a line reached from the notification or the headphones.
- Every controller method keeps its existing threading contract: the session's callbacks are delivered on the same thread the coordinator already requires, so no cross-thread messaging is introduced.

### Shapes that carry decisions

The purpose list and the queue entry are the two shapes the rest of the design depends on:

```kotlin
// Why a clipped player owns audio; the background policy reads this, nothing else.
enum class PlaybackPurpose {
    LYRIC_PREVIEW,   // ordinary one-shot lyric preview
    PRACTICE,        // intensive-listening draft, passes and gaps
    AUDITION,        // automatic audition of an edited boundary
    CURRENT_LINE,    // the reader's original line and single-line loop
}

// One playable line of the song the learner is listening to.
data class BackgroundLine(
    val lineId: Long,
    val startMs: Long,
    val endMs: Long,
)
```

## Testing Decisions

A good test here asserts what the learner can see, hear or reopen: the drawn columns, the state of the player after a lifecycle change, the requested line after a key press, the presence and content of the notification. Tests do not assert composable structure, internal call counts or private fields.

### Waveform

- The existing projection test keeps locking the slice-then-reduce behaviour and the shared time-to-pixel mapping; it is extended for the new column-count bound.
- A new JVM test locks the pure drawing geometry: bar width strictly less than column pitch, selection track thinner than the bar, canvas height inside the agreed range, and a column count that scales with canvas width and stays inside the cap.
- Device tests read the drawn columns from the editor's own bitmap, following the existing peak-column helpers, and assert that a known impulse is visible and that neighbouring columns are distinguishable in a line window and in the full-song view.
- The shared-preparation, restart and relink device tests must keep passing unchanged, which proves the drawing change did not touch decoding or caching.

### Background playback

- The pure background policy is unit tested: which purposes survive leaving the foreground, which are stopped, that a queued gap and a pending boundary audition are cancelled, and that nothing continues when background playback is unavailable.
- The queue navigation is unit tested: next and previous move to the adjacent playable line, unplayable lines are skipped, both boundaries keep the current line, and the loop flag is carried over.
- The coordinator tests, using the existing fake engines, cover the new purpose end to end: preview pause and resume keep the pass and the parked song position, a current-line request continues after a simulated foreground loss, and a practice request does not.
- Device tests cover the parts a JVM test cannot prove: the media session service and its notification, play/pause and previous/next from the notification, the headphone keys, returning to the app on the tapped line, and the notification disappearing after returning to the library.
- The existing song-detail tests that assert leaving the screen stops a preview are narrowed to intensive listening and review auditions; the current-line purposes must be asserted to continue instead.
- Existing foreground suites — reader playback, intensive-listening editing, review rating and scheduling, waveform sharing and restart — must stay green.

## Out of Scope

- Reading lyrics embedded in the audio file's tags. External LRC import stays the only lyric source.
- Any change to the V1.3 vocabulary import scope, and merging this work into `feat/vocabulary-import` or `feat/lyric-formats`.
- Re-decoding, changing the envelope interval, changing the cache format or changing the practice timeline.
- Persisting the background queue across process death, and resuming playback after the process is killed.
- Changing the compact slider, the word-selection layout, the drag and nudge steps, or the practice preferences format.
- Changing review ratings, familiarity, scheduling or the review queue.
- External media clients such as Android Auto, and any network or casting capability.

## Further Notes

Implementation order: finish the V1.3 vocabulary tickets first, then implement on `feat/waveform-and-background-playback`. The discovery record keeps the problem statement and the confirmed product rules; this specification is the plan.

The waveform fix is small and independent; it can land before the playback work. The playback work is best split into the system layer (session, service, notification, manifest, engine flags) and the playback and interface layer (purpose, pause/resume, queue, lifecycle rules, return-to-foreground selection).

Read the [domain glossary](../../../CONTEXT.md) alongside this specification. The [listening practice specification](../../listening-practice/SPEC.md) and its [follow-up](../../plans/listening-practice/spec.md) define the waveform contract and the existing interruption rules this change amends.
