# Lyric selection, context card and recording waveforms

Source review of `test/hy4-flash-aibook` at `21d7807`. No device trace was collected. The code explains several ways the waveform can disappear, but it cannot establish which one occurred on the reported device.

## Keep selection local

The row and the previous/next buttons share `selectAndShowContext`, which selects and then animates to item 1 (the context card). Item 0 holds the header controls. Opening a linked context and expanding the practice editor have separate scroll effects. [List and callbacks][list]

Let a row tap call only `onSelectIndex`. This preserves the existing playback and editor cleanup on a selection change. Keep the explicit open and editor reveal paths independent. Use a bottom-end 回到顶部 button when the list can scroll back, with room below the last row and above playback controls. Animate to item 0 on press. Keep the scrollable test tag on the list. [Selection handler][handler] · [Compose scroll controls](https://developer.android.com/develop/ui/compose/lists#controlling-the-scroll-position)

## Simplify the context card

Keep the neighboring lyrics, current line, vocabulary and previous/next controls. Remove the always-visible timing block and its two mode chips from the main reading flow. If diagnostics remain useful, group them behind a collapsed 时间详情 control. The raw/normalized switch also affects row start labels. If removed entirely, keep those labels normalized and retire the unused switch state. Leave editable practice boundaries and source timing data intact. [Card][card] · [Diagnostics and row times][times] · [Practice controls][spec]

## Decode once per recording and slice by time

The loader **already decodes the whole recording** on an IO dispatcher. It returns only after draining the decoder and has a 2.5-second timeout. The editor holds results in composition with no disk cache. Switching layouts or disposing the editor can cancel the job, so re-entry can start another full pass. [Loader][loader] · [Editor effect][effect] · [Compose effect lifecycle](https://developer.android.com/develop/ui/compose/side-effects#launchedeffect)

Three issues remain even if decoding completes quickly.

- **Resolution.** With 512 buckets, a four-minute recording gets 468.75 ms per bucket. The renderer strides over the entire array before checking the window. Increasing the array size alone still skips local detail. [Peak math][math] · [Drawing loop][draw]
- **Stereo alignment.** The denominator counts frames, while the fold advances for every channel sample. For stereo, the second half collapses into the last bucket. Read the decoder's output sample rate, encoding and channel count, use native byte order, and combine absolute channel maxima once per frame. [Decoder][loader] · [Fold][math] · [Android raw audio buffers](https://developer.android.com/reference/android/media/MediaCodec#raw-audio-buffers)
- **Missing duration.** A missing duration can produce `Ready(durationMs = 0)`. The status then claims success while the canvas skips rendering. Derive duration from decoded frames and sample rate when needed, and require usable duration and peaks before reporting success. [Loader][loader] · [Status][status] · [Canvas][draw]

**Local JVM check.** Calling [`foldPcmIntoPeaks`][math] from JShell against `app/build/tmp/kotlin-classes/debug` reproduced the stereo error. For each run, start with 512 zero peaks, 192,000 total frames (4 seconds at 48 kHz), zero frames seen and a zeroed short array of `192000 × channels` samples. Set only `pcm[ms × 48 × channels]` to 32767. At 1,000 and 3,000 ms, mono produced bucket indices 128 and 384, while stereo produced 256 and 511. This isolates the arithmetic and does not measure Android decoding speed.

### Proposed design

1. Start a shared recording job when a playable source becomes available and Waveform is preferred, or on first explicit demand. Reuse it across lines, layouts and review. Keep controls live while it runs. Treat 2.5 seconds as a loading hint, allow late success and separately bound stalled work. A cold pass still costs time and eager preparation can waste work for unused recordings. [Practice requirements][spec] · [Review host][review]
2. Stream into 10 ms bins. Four minutes yields 24,000 unsigned 16-bit peaks, or 48,000 bytes before headers. Save only the envelope, duration, bin width, count and format version in private `cacheDir`. Bound total bytes, publish only completed files, validate lengths and rebuild missing or corrupt entries. Android may evict cached files. [Android internal cache](https://developer.android.com/training/data-storage/app-specific#create-cache-files)
3. Key results by recording identity and revision plus format version. [Relinking](../../app/src/main/java/com/lyricautopsy/app/library/TrackImportRepositoryImpl.kt#L118-L137) updates the existing source in place, preserving its ID and creation time. Invalidate on successful relink even when the URI and duration match. Use available size and modification metadata as hints. Check source access before reuse, cancel superseded work and reject stale results. Keep peaks out of backups, lyric records and saved ranges. [Relinking requirements][relink]
4. Slice the existing active window, including its surrounding context, frozen drag bounds or full-song view. For a half-open interval, clamp indices from `floor(startMs / 10)` to `ceil(endMs / 10)` exclusive. Aggregate the visible bins by maximum per display column and map handles and playhead through the same time axis. Cache that projection until the window, source or width changes. [Window calculation][window] · [Drawing loop][draw]

## Verification plan

- Tap a distant line and verify it stays visible and selected. Press 回到顶部 and verify the header and updated context. Check first/last navigation, editor reveal, and unobstructed last-row actions. Update tests that immediately query the offscreen card or assume visible diagnostics. [TrackDetailUiTest][tests]
- Use real mono and stereo files with known impulses early and late, including one channel only. Compare displayed positions in line and full range. Test unknown duration, silence, truncated cache, revoked access, and an equal-duration replacement during decode. Existing fake loaders cover UI states and stale results without exercising real PCM. [Playback tests][fake] · [Relink test][gate]
- Measure time to first visible peaks on a cold open, a line switch and a process restart. Include a decode longer than 2.5 seconds. Verify editing stays responsive, late peaks appear, a valid cache avoids decoding again and cache removal triggers recovery. [Fallback contract][spec]

[list]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L3134-L3219
[handler]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L1319-L1327
[card]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L3317-L3385
[times]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L3521-L3667
[spec]: ../listening-practice/SPEC.md#L90-L105
[loader]: ../../app/src/main/java/com/lyricautopsy/app/library/PracticeWaveform.kt#L42-L198
[effect]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L4106-L4141
[math]: ../../app/src/main/java/com/lyricautopsy/app/library/WaveformPeakMath.kt#L10-L52
[draw]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L4578-L4635
[status]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L4376-L4384
[review]: ../../app/src/main/java/com/lyricautopsy/app/review/ReviewDetailAnswer.kt#L331
[relink]: ../listening-practice/SPEC.md#L146
[window]: ../../app/src/main/java/com/lyricautopsy/app/library/TrackDetailUi.kt#L4149-L4163
[tests]: ../../app/src/androidTest/java/com/lyricautopsy/app/library/TrackDetailUiTest.kt#L82-L235
[fake]: ../../app/src/androidTest/java/com/lyricautopsy/app/library/TrackDetailPlaybackUiTest.kt#L80-L82
[gate]: ../../app/src/androidTest/java/com/lyricautopsy/app/library/PracticeClipUiDeviceTest.kt#L379-L403
