# Listening practice

Implementation specification · Android · Local playback

[Research](RESEARCH.md) · [Interactive storyboard](STORYBOARD.html) · [Implementation tickets](TODO.md)

[Follow-up specification for lyric navigation and waveform caching](../plans/listening-practice/spec.md) covers stories 46–55 and acceptance scenarios P15–P20.

## Problem Statement

Selecting a lyric line far down a song takes the learner away from the passage. Timing diagnostics crowd the context card, and a waveform can disappear before the learner sees it or show peaks at the wrong time.

A learner may need to hear a single consonant, a fast phrase or the way two lyric lines run together. Looping a complete line makes the learner wait through words they already know. Shortening the lyric line itself would then cut off the context they need during ordinary listening and review.

The right control depends on the task. A waveform helps find a sound by ear, a compact slider leaves room for adjacent lyrics, and selecting words is faster when timing is available. A learner who switches between these approaches should keep the exact passage they were working on.

## Solution

Keep the selected line in view. Offer **回到顶部** for a deliberate return to the song controls. Keep the context card focused on lyrics and lexemes. Prepare the recording's waveform once in the background and reuse the relevant portion wherever the learner practices.

Expand **精听** directly beneath a lyric line in song detail or a revealed review answer. Start with the full line. Let the learner choose **波形选段**, **紧凑滑杆** or **逐词拼选** from the editor or global practice settings. All three edit the same range. Remember the choice across songs, review and app restarts.

The learner can play the selection once, loop it, slow it down, leave time to repeat it aloud and save it for later. **Saving a practice clip leaves the lyric line, whole-song highlighting and ordinary review playback unchanged.** A clip belongs to the song, so replacing the audio source preserves the learner's work.

## User Stories

### Entering practice and choosing a layout

1. As a learner, I want to open practice from the selected lyric line, so that I can keep reading the surrounding lyrics.
2. As a learner, I want the same controls under a lexeme's original context, so that I can practice the form that was sung.
3. As a learner, I want practice controls on the revealed review answer, so that I can listen after attempting recall.
4. As a learner, I want to choose a layout while practicing, so that I can use the best control for the passage.
5. As a learner, I want my preferred layout to follow me across songs and review sessions, so that I only need to choose it once.
6. As a learner, I want switching layouts to preserve my endpoints and focus, so that my next adjustment moves the intended boundary.
7. As a learner, I want a waveform of my own recording, so that I can see where a sound begins or fades.
8. As a learner, I want a compact editor, so that I can see more lyrics on a small screen.
9. As a learner, I want to tap one word and then another, so that I can practice a connected phrase.
10. As a learner, I want to select a particular repetition of a word, so that I hear the intended occurrence.
11. As a learner, I want to select words missing from my dictionary, so that I can practice particles, unfamiliar words and short sounds.
12. As a learner, I want a usable editor when waveform or word timing data is missing, so that an ordinary LRC song remains useful.

### Finding and repeating the sound

13. As a learner, I want to begin with the current lyric line, so that I can hear the context before narrowing the range.
14. As a learner, I want to drag either boundary, so that I can find a passage quickly.
15. As a learner, I want the minus and plus buttons to control the last endpoint I touched, so that I can make small adjustments with one hand.
16. As a learner, I want to enter an exact time, so that I can reuse a timestamp I already know.
17. As a learner, I want to mark the start and end during playback, so that I can select a passage by ear.
18. As a learner, I want to extend the range across lyric lines, so that I can practice a transition.
19. As a learner, I want to hear the boundary I just adjusted, so that I can check whether a syllable was cut off.
20. As a learner, I want to disable automatic audition, so that I can edit quietly.
21. As a learner, I want to compare the selection with the full lyric line, so that I can check the phrasing without losing my range.
22. As a learner, I want to slow down a clip, so that I can distinguish connected sounds.
23. As a learner, I want to choose a repeat count or continuous looping, so that I can practice hands-free.
24. As a learner, I want a pause between repetitions, so that I have time to repeat the sound aloud.
25. As a learner, I want to stop during a pause, so that the next repetition cannot start unexpectedly.
26. As a learner, I want to return to my place in the song explicitly, so that leaving practice stays quiet.
27. As a learner, I want to reset the current range, so that I can start again from the original line.
28. As a learner, I want an explanation when a range cannot play, so that I know which boundary or audio source needs attention.

### Saving, reviewing and configuring practice

29. As a learner, I want to save several clips from one lyric line, so that I can practice its difficult parts separately.
30. As a learner, I want a suggested clip name that I can edit, so that I can recognize the passage later.
31. As a learner, I want to browse and audition saved clips by song, so that I can resume a previous exercise quickly.
32. As a learner, I want to reopen a clip in any layout, so that I can refine it with a different control.
33. As a learner, I want to rename or remove a clip, so that I can organize practice without changing the song.
34. As a learner, I want my clips to survive relinking the audio, so that changing files preserves my work.
35. As a learner, I want to read lyrics and manage clips while audio is unavailable, so that I can still study.
36. As a learner, I want to practice without changing a pending rating or review schedule, so that I control when a review is recorded.
37. As a learner, I want to configure drag and nudge steps separately, so that each feels useful on my device.
38. As a learner, I want to export, import and reset practice preferences, so that I can reuse a setup without copying my library.

### External annotation

39. As a learner, I want to request all relevant passages or specify target words, so that I can control how much is annotated.
40. As a learner, I want to preview and copy a prompt with or without lyrics, so that I decide what leaves the app.
41. As a learner, I want to load a local timing file for one song, so that I can use an external tool of my choice.
42. As a learner, I want to distinguish estimates from other timings, so that I can check uncertain boundaries first.
43. As a learner, I want to audition suggestions and omit individual rows, so that I keep only useful clips.
44. As a learner, I want mismatches and duplicates explained before import, so that I can correct a file without losing manual work.
45. As a learner, I want imported passages available in the word selector and clip list, so that I can practice them immediately.

### Reading and revisiting a passage

46. As a learner, I want to select a lyric line in place, so that I can continue reading the verse.
47. As a learner, I want to return to the song controls in one tap, so that I can reach them from a late chorus.
48. As a learner, I want the context card to emphasize lyrics and lexemes, so that I can compare adjacent lines easily.
49. As a learner, I want invalid timing to remain clear, so that I understand why a line cannot play.
50. As a learner, I want to edit while the waveform loads, so that I can start practicing immediately.
51. As a learner, I want the waveform to appear when ready, so that I can use it without reopening the editor.
52. As a learner, I want the waveform to follow the visible passage, so that I can inspect short sounds and transitions.
53. As a learner, I want stereo peaks aligned with the song clock, so that I can locate sounds in either channel.
54. As a learner, I want to reuse the waveform across lines, review and restarts, so that I avoid waiting repeatedly.
55. As a learner, I want a replacement recording to show its own waveform, so that I can check my saved clips against it.

## Implementation Decisions

### Selecting a lyric line in 学歌 → 逐句

- A row tap updates selection, inline actions and the context card without scrolling to the card. Preserve existing playback and editor cleanup. Keep explicit navigation from a lexeme occurrence and the reveal of an expanded practice editor independent.
- Show a floating **回到顶部** button at the bottom right while the list can scroll backward. Return to the song controls above the card and preserve selection. Hide it at the top. Keep the last row, playback controls and keyboard actions reachable.
- Keep the previous, current and next lyric lines, current lexemes and navigation arrows. Remove timing mode chips, layer labels, start/end details, derivation and word timing summaries from the card. Keep normalized row times, actionable invalid-time warnings, source data and precision editing in 精听.

### One editor in the existing learning flow

- In song detail, selecting a lyric line exposes **原句**, **单句循环** and **精听**. Expand practice in place, below the line's text and actions. Use the same editor on a song's lexeme context card and each lyric context in a revealed review answer. Keep the recall prompt free of clues.
- Only one card owns practice audio at a time. A review answer can contain occurrences from different songs. Resolve the recording and lyric line from the **chosen context**, even when another song was open earlier.
- Keep the existing app navigation. Expose **练习片段** and **外部标注** from the current song's actions and **精听设置** from the editor and song actions. Return to the same reading position and pending review judgment. Keep the review session free of app-level navigation.
- Opening the editor selects the line's existing normalized interval and focuses the start. Opening a saved clip selects its saved interval. A new line gets its own range. Closing the editor discards unsaved edits. Restoring a card after rotation preserves its draft and never starts audio by itself.
- The editor owns one draft containing the song, lyric line, optional occurrence or selected text range, start, end, focused endpoint and visible timeline extent. The playback coordinator owns the audio session. Each layout reads and edits that draft. There is one set of saved clips and preferences.

### Choosing a layout

**波形选段 is the initial default.** Put a control showing the current layout beside the practice heading. It opens a single-choice list with a short description and a check mark for the selected option. Use the same list under **精听设置 → 练习布局**. A selection takes effect immediately in both places and persists globally. Dismissing the list leaves the current choice untouched.

| Layout | Primary interaction | Other controls |
| --- | --- | --- |
| 波形选段 · Waveform | Drag two handles over the recording's amplitude waveform. Distinguish selected audio from surrounding audio and show the moving playhead. | Display times, duration, speeds, repeat options, reset, audition, loop and save inline. |
| 紧凑滑杆 · Compact | Show endpoint times and a plain dual-handle slider. Keep more neighboring lines visible. | Keep audition, loop, save and reset accessible. Put speed, repeats, gaps and auto-audition behind the compact options control. |
| 逐词拼选 · Words | Select one timed unit or a contiguous phrase in the original lyric. Show the duration where available. | Keep both times, a fine-adjustment slider, speed, repeat options, reset, audition, loop and save available below the text. |

- On a layout change, stop the current audition or loop and cancel pending repeats and delayed auditions. Keep the editor open on the same line with the same millisecond values, focused endpoint, selected text, visible extent, speed, repeat settings and parked full-song position. Clear only the unfinished second-tap gesture. Switching never snaps the range to a word, starts audio or saves a clip.
- For example, select “remember” in Words, switch to Waveform, then extend the end by 200 ms. Compact and Words must both show 7.945–8.825 s on return. The recorded end of “remember” remains 8.625 s. Only a new tap on the word selects that exact unit again.
- If data is missing, keep the chosen layout selected and explain the local fallback. Never overwrite the preference because a particular song lacks a waveform or timed text. The next eligible line uses the chosen layout automatically.
- Keep the existing light and dark themes. Make focus visible through labels and handle shape as well as color. Expose start and end as distinct accessible controls with spoken times and separate adjustment actions. Allow wrapping and vertical scrolling at larger font sizes. Keep stop, save and the active input reachable above navigation and the keyboard.

### Waveform and word selection

- Prepare the selected recording once off the UI thread. Share in-flight work and a rebuildable local peak cache across lyric lines, lexeme contexts, review and restarts. After 2.5 seconds keep showing progress while decoding continues. Allow late success without disturbing editing or playback. Explain failures and keep manual controls usable.
- Combine channels per audio frame into 10 ms peaks. Slice the visible interval before reducing peaks to display width. Use the same clock for peaks, handles and playhead. Invalidate on relink and reject results from superseded recordings. See the [waveform contract](../plans/listening-practice/spec.md#recording-waveform) for storage, recovery and alignment.
- Word selection uses the original lyric line, including the form as sung. A **lexeme** can span songs. An **occurrence** addresses a particular text range in a particular lyric line. Match text by position, including duplicate words, using the same UTF-16 coordinates as lyric highlighting. Keep translations outside these coordinates.
- Use timed text from validated imported annotations and from enhanced LRC when the original text-to-time mapping can be recovered reliably. A legacy list of timestamps alone cannot identify text ranges. Reconstruct only when the displayed original and source agree. Leave existing lyrics and line identities intact.
- A first tap on a timed unit selects and auditions it. A second tap selects from the earlier unit's start through the later unit's end, in either tap order. A second tap on the same unit completes a single-unit selection. The next tap starts afresh. Manual boundary edits end the tap sequence. During a loop, restart the loop on the new selection.
- Allow words, syllables and coarser phrases. Use a phrase's actual bounds when only that phrase is timed. Label estimates explicitly. Show a precise selection only when both boundaries are supported. A learner can choose between conflicting candidates by auditioning them.
- For untimed text, allow selecting the original characters as a practice target, including text omitted by a language pack. Keep the current audio range, initially the whole line, and invite manual adjustment. A text selection alone supplies a suggested name. Never invent times by dividing the line evenly. This makes word selection usable with existing English and Japanese songs before any dictionary expansion.

### Editing the range

Use absolute integer milliseconds from the start of the recording. The start is inclusive and the end is exclusive. Display both endpoints to millisecond precision and show the selected duration. Support real song lengths, including beyond the first minute.

| Action | Required result |
| --- | --- |
| Tap a handle or its time | Focus that endpoint and highlight the corresponding handle and time. A tap alone leaves both times unchanged. |
| Drag a handle | Move the focused endpoint by configured increments relative to its value at drag start. Keep the time scale steady through the gesture. Starting at 12.450 s, one default step forward gives 13.450 s. |
| Tap minus or plus | Move only the last focused endpoint. Show the configured step on both buttons. One default minus step from 13.450 s gives 13.250 s. |
| Enter a time | Accept minutes and seconds with up to three fractional digits, or elapsed seconds. Apply a valid value exactly. On invalid input, keep the last valid value and explain how to correct it. |
| Mark A or B | While this song is playing, capture its current absolute playhead for the selected endpoint. Keep playback running. Reject a mark that would cross the other endpoint. |
| Toggle 全曲范围 | Switch between a timeline around the line and selection, with about 1.1 s of context on each side, and the full known recording. Preserve the range. Allow a saved clip to span neighboring lines. |
| Reset | Stop practice, restore the original line range, focus the start, clear the word selection and return to the local timeline. Keep saved clips and preferences intact. |

- Keep editable ranges at least 50 ms long, as in the storyboard. Stay at or after zero and within the known recording duration. Clamp a drag or nudge at the nearest valid boundary. Never swap endpoints. Keep both handles individually operable when they overlap visually.
- If the duration is unknown, allow valid local ranges and wait for duration before offering the full-song scale. If a line has no playable range, keep it readable, explain why and allow a manually bounded clip once valid audio positions are available. Never write a repaired time into the lyric line.
- With automatic audition enabled, wait 330 ms after the last completed change. Play up to the first 950 ms for a start adjustment or the last 950 ms for an end adjustment, limited to the selection. Combine rapid nudges into one audition. Focus changes alone stay silent. A running selection loop takes precedence and restarts at the revised start on release.

### Playback and interruption

- Extend the existing playback controller, preview policy and Media3 clipped player. Carry the playback purpose, absolute interval, speed and repeat plan through the same coordinator. A practice request must remain distinguishable from an ordinary lyric preview even when the two intervals coincide.
- **原句** plays the complete original line once at normal speed. **单句循环** uses the same full line with the selected speed, repeat count and gap. **试听** and **循环** use the current practice range. The original-line actions leave the draft untouched. Speed changes apply to practice audio without shifting timestamps or changing normal song speed.
- Expanding a card alone leaves full-song playback available for marking. When practice first takes over the audio, pause the song and remember its position once. Changing the clip or repeating it preserves that position. Practice playback, saved-clip auditions and import auditions are mutually exclusive.
- End a one-shot practice audition quietly. On stop, loop completion or leaving practice, keep an interrupted song paused until explicit resume. Existing ordinary one-shot previews outside practice retain their current completion behavior. A parked practice position must never resume between successive clips.
- Count actual plays, including the first. Show the current pass and total, or infinity. A gap occurs only between passes. For equal-duration gaps, divide the selected source duration by playback speed. A 1.2 s clip at 0.5× leaves 2.4 s for speaking. End a finite loop on the last pass with the selection still ready.
- Stop remains available during both playback and silence. Stopping, changing line or review card, changing layouts, navigating away, losing playback availability or leaving the foreground cancels delayed auditions, queued passes and old completion callbacks. A late event cannot restart a previous clip or advance review.
- Preserve existing reading versus follow-playback behavior. Full-song progress represents the song position. Practice progress represents the clip. A clip cannot drive the whole-song lyric follower. Preserve the current review judgment, response timing and scheduling rules. Practice actions alone never record ratings, alter familiarity or move the review queue.

### Saved clips and audio replacement

- **保存** opens a naming sheet with the range. Suggest the selected original text, the whole line for a full-line selection or a line number and sequence for a free range. Allow editing the suggested name. Confirm to save. Cancelling leaves the draft available.
- **练习片段** lists the current song's clips newest first, with name, source, original context, endpoints and duration. Allow audition, **练这一段**, rename and remove. Reopening restores the selected interval in the preferred layout. Refining a clip and saving creates another clip. Removing one leaves the other clips, song, lyrics and learning history intact.
- Persist clips locally in Room with a stable clip identity, song association, originating lyric line, optional occurrence or text range, selected text where available, name, start and end, creation order, source and estimate status. Keep the original text and range usable if lexeme extraction changes. Allow multiple clips per line and ranges with no lexeme. Do not duplicate audio files.
- Migrate existing libraries without rewriting songs, lyric lines, inline timing, occurrences, annotations or review records. Existing users start with an empty clip list and default preferences. No reimport is required.
- A recording can be relinked independently of the song. Check that audio can be opened and played. Preserve every saved range, name and association without requiring a matching filename, URI or audio fingerprint. Refresh the playback duration and waveform for the new source. Never shift or erase saved times automatically.
- If the file is missing, keep reading, clip management and relinking available. If a stored interval cannot play on a shorter replacement, explain this on that clip and allow a new selection. Keep the stored interval available if the original recording returns.

### Global preferences

Apply changes immediately in both learning contexts and persist them across app restarts. The inline controls and **精听设置** use the same preference values. Resetting preferences restores the table defaults and leaves clips and the current range intact.

| Setting | JSON field | Supported values | Default |
| --- | --- | --- | --- |
| Layout | `layout` | `waveform`, `compact`, `words` | `waveform` |
| Drag step in ms | `drag` | 200, 500, 1000, 2000 | 1000 |
| Nudge step in ms | `fine` | 50, 100, 200, 500 | 200 |
| Playback speed | `speed` | 0.5×, 0.75×, 1× as numeric multipliers | 1 |
| Plays per loop | `count` | 1, 3, 5, or 0 for unlimited | 0 |
| Gap in ms | `gap` | 0, 1000, 2000, or −1 for equal duration | 0 |
| Automatic boundary audition | `auto` | Boolean | True |

- Export UTF-8 JSON with integer `version` 1 and a `settings` object containing the table fields. Offer local document selection for import and export. Preferences carry no lyrics, timing annotations, recordings, clips, personal notes or review history.
- Validate the entire document before applying it once. A version 1 export from the storyboard lacks `layout`. Preserve the current layout in that case. Reject unsupported versions, missing required fields, invalid types and unsupported values with a useful explanation. Cancellation and failed imports leave current settings intact.

### External timing annotations

1. Open **外部标注** for a song. Choose all relevant lyric text or specific target words and phrases. Preserve the sung spelling and each occurrence's context. Require at least one target for the targeted option.
2. Preview the generated prompt. **仅复制提示词** includes instructions, selected targets and the file contract. **连同歌词复制** also includes song information, numbered original lyric lines and their available times. Make the inclusion of lyrics explicit before copying. Neither action includes audio, private notes, ratings or local file locations.
3. The learner supplies the prompt and any chosen material to an external tool. The app makes no network request. Ask for estimates to be marked when precise timing evidence is unavailable. A timestamp written to three decimal places carries no guarantee of accuracy.
4. Choose the returned JSON from local storage. Preview the proposed matches with text, line, time range, duration and provenance. Make estimates visibly distinct and playable. Allow individual auditions, omissions and cancellation before any write.
5. Confirm once to add the included segments as practice clips in a single transaction. Keep usable text associations available to the word layout. Show counts for added, omitted, duplicate and rejected segments. Failed writes leave the existing list intact.

| Version 1 annotation field | Meaning |
| --- | --- |
| `version` and `segments` | Integer 1 and a nonempty array scoped to the song selected for import. This is a separate format from preferences. |
| `line` | One-based number of the original lyric line in the prompt, independent of source file line numbers, metadata and translation rows. |
| `text` | Nonempty exact excerpt of that line, with its sung form and case preserved. |
| `startMs` and `endMs` | Absolute integer milliseconds from the beginning of the recording. Use the same range rules as the editor. |
| `estimated` | Optional Boolean. True indicates an estimate. When omitted, show the external source without claiming that the timing was verified. |

- Reject a malformed envelope or unsupported version. For a valid file, identify invalid rows individually. Verify the referenced line and excerpt before linking text. If a word repeats within a line and the position is ambiguous, let the learner select the intended match or keep it as a line-level clip. Never silently bind to the first match.
- Collapse exact duplicates within a file and across repeated imports using song, line, matched text or occurrence and range. A different timing for an existing passage is an alternative. Preserve manual work by default and let the learner audition and explicitly add the alternative separately. A file cannot overwrite the lyric timeline.

## Testing Decisions

Drive the feature primarily through the existing Android app shell. Select a song or reveal a review answer, interact with the card and inspect what the learner can read, hear and reopen. Assert the audible request and visible outcome. Avoid assertions about composable structure, internal call counts, waveform bar counts or private state.

### Acceptance walkthroughs

| ID | Learner action | Observable result |
| --- | --- | --- |
| P01 | With default settings, expand 精听, select Compact in the card, open another song, reveal a review answer and restart the app. Change to Words in settings. | Waveform is the first default. Both selectors and all subsequent cards reflect each explicit choice, including after restart. |
| P02 | In each layout, focus the end, adjust it and switch through the other two layouts during a loop or gap. Tap minus. | The old loop stays stopped. The same line, range, focus, speed and repeat choices remain. Only the end moves by the configured step. No clip is created. |
| P03 | On the storyboard's third line, select “remember” at 7.945–8.625 s, save it, reopen it and then play 原句 from song detail and review. | The saved clip lasts 0.680 s. Both full-line actions still request 7.200–10.800 s. The neighboring lines and full-song highlighting remain unchanged. |
| P04 | Tap “remember” then “name”, reverse the tap order, and choose the second “go” in a repeated-word fixture. Try an inflected Japanese occurrence and an unlisted particle. | The phrase spans 7.945–9.680 s in either order. Repeated and inflected forms target the intended text. Untimed text allows manual selection without a fabricated interval. |
| P05 | Load an ordinary LRC, an older song with timestamps but no reliable text mapping, a partially annotated song and a recording whose waveform fails to decode. | Each layout remains reachable. Missing detail is explained. Manual selection still works with playable audio. The preference survives the fallback. |
| P06 | Drag a 12.450 s start one step, nudge it back, focus the end and nudge again. Enter a time beyond one minute, a reversed range and an out-of-track value. | The start becomes 13.450 s then 13.250 s and stays there when the end moves. Valid direct input is exact. Invalid input leaves the previous range usable. |
| P07 | Mark endpoints during playback, expand to the full recording, cross a line break, save, reset and reopen. Try both recording boundaries and a very short interval. | Markers use the song clock. The saved range survives reset, reopening and rotation. The editor prevents reversed or empty clips. |
| P08 | Repeat 1.2 s at 0.5× three times with equal gaps. Stop during a gap, then repeat without interruption. Change a boundary during a loop. | Stopping prevents another pass. A completed run has three plays and two 2.4 s gaps. Editing restarts only the current selection. No old pass returns. |
| P09 | Start a song, practice, issue rapid nudges, switch cards, then leave and resume the song. Separately play an ordinary one-shot lyric preview. | Only the last eligible boundary is auditioned. No audio leaks to another card. The interrupted song resumes only on request from its parked position. Ordinary preview behavior is preserved. |
| P10 | Reveal a review answer, practice a context from another song, save a clip, change the rating and advance. | Recall contained no clues. Practice neither submitted the answer nor moved the queue. Advancing records the final rating once. |
| P11 | Save, rename and remove clips on repeated chorus lines. Relink to a playable file with another URI, a shorter file and then the original. | Clips remain tied to the right song and line. Ranges beyond the replacement duration stay listed with an explanation. Restoring the recording restores playback. |
| P12 | Export settings, change values and import the export. Try a storyboard export without layout, a timing file, invalid preferences and a cancelled picker. | A valid transfer restores all supplied preferences. Legacy settings preserve the chosen layout. Failed or cancelled operations change nothing. |
| P13 | Copy both prompt variants. Preview an annotation file containing estimated, repeated, conflicting, malformed and valid rows. Omit a row, cancel, retry, confirm and reimport. | Only 连同歌词复制 includes full lyrics. Preview is read-only. Confirmed valid additions appear in the clip list and unambiguous text matches become selectable in Words. Reimport creates no duplicates and preserves manual clips. |
| P14 | Use both themes, standard and 1.3× fonts, a narrow device, screen-reader controls and an open keyboard across all three layouts. | Both endpoints, focused state, layout selector, preview, stop and save are discernible and reachable. Vertical scrolling remains available around the horizontal editor. |
| P15 | Select a distant lyric line, then tap 回到顶部. | The selected row stays visible until the explicit return. Song controls appear, the button hides and the card reflects the selected line. |
| P16 | Read the card, navigate neighbors, inspect an invalid line and open 精听 on a valid line. | Timing diagnostics are absent. Lexemes, navigation, invalid-line guidance and editable A/B times remain available. |
| P17 | Edit a range during a decode lasting over 2.5 seconds. Switch layouts and return. | Editing and playback remain usable. Peaks appear automatically without moving the range or focus. |
| P18 | Inspect known sounds in real mono and stereo recordings in line and full-song views. | Early and late sounds in either channel align with the song clock and remain visible at the appropriate scale. |
| P19 | Change lines, open the same recording in review, restart offline, then evict or corrupt its cache. | A valid cache avoids another decode. Missing or damaged data rebuilds without losing clips or settings. |
| P20 | Relink during preparation, including a replacement with the same URI and duration. Revoke access separately. | Only the current accessible recording supplies peaks. Saved ranges survive and unavailable audio is explained. |

### Existing coverage to extend

- Use the track detail reachability shell, playback UI, review recall, context and advance suites for end-to-end behavior. Reuse the existing playback controller test double to observe requested ranges even on a silent emulator.
- Use the preview policy and coordinator tests for cancellation, count, gap and resume behavior that would otherwise require timed waits. Follow the existing Media3 instrumented playback tests for audio boundaries, speed and repeated playback. Listen on a device with FLAC and variable-bitrate MP3. Record audible truncation or loop gaps separately from the requested millisecond values.
- Follow existing Room migration and user content restore tests for upgrades from a populated library, retained identity and durable clips. Follow the grammar pack preview isolation and atomic import tests for read-only previews and rollback. Keep the offline permission guardrail passing.

## Out of Scope

- Permanent lyric timing correction, whole-song offsets, shifting subsequent lines, rewriting source lyrics or editing the audio file.
- Automatic alignment inside the app, direct calls to an LLM, uploading audio, speech synthesis, pronunciation scoring and sample-accurate playback guarantees.
- Vocabulary groups, exam lists, forced inclusion rules, ratings derived from listening activity and changes to review scheduling. A future vocabulary group can supply another target choice.
- New lyric file formats and an overhaul of the existing navigation. The prototype's desktop frame, scene rail, layout comparison bar, example audio, demo data and design notes are preview aids only.

## Further Notes

The [listening practice storyboard](STORYBOARD.html) is the design reference, preserved from commit `f5b9182` on `codex/prototype-listening-practice`. The review selected **all three layouts**. Decision B keeps saved clips independent of lyric timing in every layout.

Use the storyboard's three editors and five scenes as the interaction baseline. The app adds a persistent layout selector, real song data and durable storage. The initial waveform default and switching behavior follow the first view and comparison behavior of the storyboard. The production editor must also work without the sample's complete word timings.
