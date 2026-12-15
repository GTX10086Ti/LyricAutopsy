# Listening practice follow-up

This supplement extends the [listening practice specification](../../listening-practice/SPEC.md). The story and walkthrough numbers below refer to that specification.

## Problem Statement

Tapping a lyric line in a late verse moves the learner to the top card. The card spends much of its space explaining timing data. In practice, the waveform can time out, look sparse or place a sound far from where it is heard.

## Solution

Keep reading position under the learner's control. Simplify the card and let the learner work immediately while the app prepares a reusable local waveform. Show the portion that matches the current editing window.

## User Stories

The [numbered stories 46–55](../../listening-practice/SPEC.md#reading-and-revisiting-a-passage) define this change. Stories 1–45 continue to apply, including the rules for clip ownership, layout changes and review.

## Implementation Decisions

### Lyric navigation and context

- In **学歌 → 逐句**, selecting a row keeps it visible and updates the current lyric line, adjacent lines, lexemes and inline actions. Preserve existing selection behavior for playback following, preview cancellation and closing the previous editor. Repeated taps never request a return to the top.
- Show **回到顶部** at the bottom right only when there is content above the viewport. Give it the same accessible name. Allow enough space for the final row and system insets. Scroll to the first song controls on activation without selecting the first line, seeking or starting playback.
- Keep previous and next navigation, including disabled states at the boundaries. A return from a lexeme occurrence may still reveal the corresponding card. Opening 精听 may scroll enough to reveal its controls.
- End the context card after the next lyric line. Remove the raw and normalized switches and timing diagnostics. Retain normalized row timestamps and explain invalid times beside affected actions. Preserve raw, normalized and word timing data, ordinary preview ranges and editable practice boundaries.

### Recording waveform

1. When Waveform is preferred, begin preparation when the current song has a playable recording. Otherwise begin on first demand. Share one preparation per recording revision across lyric lines, lexeme occurrences and revealed review contexts. Resolve the chosen context's recording independently of the main player. Switching lines or layouts must allow useful work to finish.
2. Check access before reuse. Identify the recording by source identity, revision and cache format version. Refresh the revision on every successful relink, including a same-URI replacement. Use available size and modification metadata to detect changes. Cancel superseded work and reject stale writes and late display updates.
3. Decode the entire recording off the UI thread. Read the decoder output format and native sample order. For each audio frame take the largest absolute sample across channels and advance the clock once. Accumulate maxima in 10 ms intervals, retaining the final partial interval. When duration metadata is unavailable, derive elapsed time from decoded frames and sample rate. Silence is valid. Empty output or unusable duration cannot report success.
4. Store a versioned envelope of unsigned 16-bit peaks in private, size-bounded, evictable app cache storage. Include duration, interval width and count. Publish complete entries atomically. Check identity, header, length and integrity on read. Rebuild missing, incompatible or corrupt entries. A failed cache write leaves usable in-memory peaks available. Exclude derived data from backups, exports, lyric records and saved clips.
5. Slice the active window before drawing. Include the surrounding lyric context, any extended A/B selection and the full recording when requested. Freeze the window during drag. Round the first interval down and the exclusive end up, clamp to available peaks and take the maximum per display column. Map peaks, playhead and handles to the same song clock.
6. Keep the slider, direct entry, audition and save usable during preparation for playable audio. After 2.5 seconds indicate continued loading. A progressing decode may finish later. Show peaks automatically in the active Waveform editor without changing focus, geometry, playback, draft or preferences. On failure or a stalled decoder, release resources and explain the fallback. Never display another recording's peaks.

## Testing Decisions

Use the [acceptance walkthroughs P15–P20](../../listening-practice/SPEC.md#acceptance-walkthroughs) through the existing Android app shell. Assert what learners see, hear and can reopen. Use real audio and device traces to verify behavior that screenshots alone cannot establish.

| Coverage | Procedure and evidence |
| --- | --- |
| P15–P16 · Song detail | Extend track detail reachability and playback tests. Tap line 30 and check selection and visibility **before any test scroll**. Activate the accessible button, verify the header and selected context, then check first and last lines, lexeme return, editor reveal, narrow screens, enlarged fonts and the keyboard. Replace assertions that expect visible timing diagnostics. |
| P17 · Slow preparation | Reuse the controllable waveform loader for delayed success and failure. Nudge and audition while waiting, switch layouts and return. Verify the edited interval and focused endpoint survive completion. Confirm fallback leaves manual editing available. |
| P18 · Audio alignment | Run the Android decoder with real mono and stereo PCM fixtures containing isolated impulses at 1 s and 3 s in a 4 s recording, including left-only and right-only signals. Verify each peak falls within one 10 ms interval of the known time before display rounding. Compare line and full-song views. Include silence, missing duration metadata and a long recording with a short late passage. Extend peak arithmetic tests for frame boundaries. |
| P19 · Reuse and recovery | Record time to first visible peaks on cold open, line change, lexeme context, review and offline process restart. Use a device media trace to distinguish a cache hit from a new full decode. Exercise eviction, truncated data, incompatible versions and interrupted writes. Check that rebuilding preserves clips and preferences. |
| P20 · Source changes | Extend the practice relink test using equal-length recordings with distinct impulses. Replace the source while loading and after caching, including the same URI. Let the original job finish late. Verify only the replacement pattern appears. Revoke access and confirm saved clips remain listed without stale peaks. |

## Out of Scope

Audio slicing into separate files, storing decoded PCM, automatic lyric alignment, permanent timing changes, redesigning review navigation and preparing every song in the library eagerly.

## Further Notes

The [source review and JVM experiment](../../research/learn-song-navigation-and-waveform.md) document the stereo error. Four minutes at 10 ms per peak requires 24,000 peaks or 48,000 bytes before headers. This estimate covers storage only. Device timings remain to be measured.
