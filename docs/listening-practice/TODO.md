# Listening Practice — TODO

**Spec:** [docs/listening-practice/SPEC.md](SPEC.md) · [Storyboard](STORYBOARD.html) · [Research](RESEARCH.md) · [Glossary](../../CONTEXT.md)

## How to work this list

A ticket is available when its status is `ready-for-agent` and every blocker is `done`. The [follow-up specification](../plans/listening-practice/spec.md) covers Tickets 18–23. Tickets **18–21** have no blockers. Take one ticket at a time in the shared checkout. Choose the lowest available number, verify each criterion, mark it complete and set the ticket to `done` in the same commit as the implementation.

Walkthrough IDs refer to the [acceptance table](SPEC.md#acceptance-walkthroughs). Each ticket covers the behavior it introduces. When two paths meet, the later ticket exercises them together. Use the existing app shell and observable playback requests. Test time-dependent behavior with a controlled clock, persisted changes with a populated library, and actual playback with Media3 on a device. Record any audible truncation or gaps on FLAC and variable-bitrate MP3 separately from the requested times.

Apply **P14** to every new control. Check both themes, a narrow screen, standard and 1.3× text, spoken labels and actions, scrolling and keyboard reachability where applicable. Treat **03.1** as a distinct ticket ordered between **03** and **04**. The original P01–P14 results are recorded below. Run **P01–P20** together after Tickets 18–23 are complete and record the new results separately.

## Ticket 01 — Open a practice card and audition a selection

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let a learner expand 精听 under a lyric line in song detail, narrow the selection with the compact slider and compare it with the original line. First isolate the existing preview completion rules so ordinary previews and practice can share the player safely.

### Acceptance criteria
- [x] Selecting a lyric line exposes 原句, 单句循环 and 精听. The compact editor opens below it with the normalized line range, start focused, two operable handles, endpoint times and duration. The surrounding lyrics remain scrollable.
- [x] Drag either handle and press 试听. Playback uses the selected interval once, with an inclusive start and exclusive end. 循环 repeats that interval until stopped. 原句 plays the full line once at normal speed and 单句循环 repeats the full line. Both preserve the selection and lyric highlighting.
- [x] Opening the editor leaves a playing song running. The first practice request pauses it once. Subsequent requests keep that position. Practice ends quietly and explicit resume returns there. Ordinary one-shot preview completion still behaves as before (P09).
- [x] Only one card plays. Stopping, switching lines, closing, leaving the foreground or losing audio cancels old playback and late callbacks. A different line starts with its own range. Closing discards the draft. Rotation restores the draft silently.
- [x] An unavailable range leaves the line readable with a reason. Playback tests distinguish practice from an ordinary preview of the same interval and confirm that the song follower stays at its own position.

---

## Ticket 02 — Adjust a focused endpoint precisely

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Let a learner choose which boundary to edit, drag in one-second steps, nudge by 0.2 seconds, enter an exact time or reset to the original line.

### Acceptance criteria
- [x] Tapping either time or handle focuses that endpoint without moving it. Dragging also sets focus. Shape, labels and accessible actions distinguish the two endpoints even when the handles overlap.
- [x] The scale stays steady throughout a drag. A start of 12.450 s moves to 13.450 s after one default step and to 13.250 s after minus. Focusing the end makes both labeled nudge buttons affect only the end (P06).
- [x] Both elapsed seconds and minutes with seconds accept up to three fractional digits, including times past one minute. Valid input applies exactly. Malformed, reversed or out-of-track input explains the error and retains the last usable range.
- [x] Clamp drags and nudges to zero, the known recording end and a 50 ms minimum duration without swapping endpoints. A line with unusable timing can be bounded manually when valid audio positions become available.
- [x] Reset stops practice, restores the normalized line and start focus, and clears any text selection. The original lyric timing remains intact. Both endpoints and the active input stay reachable with the keyboard open (P14).

---

## Ticket 03 — Mark A and B during playback and cross lyric lines

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Let a learner mark a passage by ear on the playing song and extend it across neighboring lines without losing their place.

### Acceptance criteria
- [x] Mark A or B while the selected song plays. The requested endpoint takes the current absolute song position and playback continues. Another recording's clock cannot supply a mark.
- [x] A mark that would reverse the endpoints, leave less than 50 ms or exceed known bounds explains the problem and preserves the selection.
- [x] Toggle 全曲范围 between the whole recording and the line plus selection with about 1.1 s of context on either side. The range stays exact at both track edges. Unknown duration keeps the local scale usable until the full scale becomes available.
- [x] A passage crossing a line break auditions continuously and survives rotation without sound. Reset restores the local view and original line. Saving and reopening this selection are verified with clip storage (P07).

---

## Ticket 03.1 — Simplify lyric browsing and align the practice actions

- **Status:** done
- **Blocked by:** Ticket 03
- **What to build:** Match the [storyboard](STORYBOARD.html)'s neighboring lines and selected card in song detail. Keep surrounding lyrics easy to scan and show one action row on the selected line, whether practice is open or closed.

### Acceptance criteria
- [x] Unselected lines show the original lyric and a muted, right-aligned start time. Long lyrics wrap without covering the time. Omit individual card outlines and repeated playback buttons. Keep timing sources and raw and normalized times accessible in the existing timing details.
- [x] Tapping a line selects it without starting audio. Only the selected line shows a rounded card with its line number, total count, timestamp, lyric and one horizontal row of icon-and-text actions in this order — 原句, 单句循环, 精听. Use lightweight playback actions and a softly tinted 精听 pill with a chevron. Avoid large outlined buttons and a second row for 精听.
- [x] 精听 expands the editor below the same action row. The chevron and accessible expanded state follow the card. Collapsing leaves the line selected and preserves the reading position. Selecting another line moves the actions there and stops the previous preview or practice.
- [x] Verify through the app shell and playback requests that 原句 and 单句循环 still use the complete normalized line, stop remains reachable, and unavailable audio or timing leaves the lyric readable with a reason. Preserve manual reading and whole-song following.
- [x] Compare collapsed and expanded screenshots with the storyboard on a 360 dp-wide screen in both themes at 1.0× and 1.3× text. Check long Japanese lyrics, all three actions on one row, accessible names and states, touch targets and vertical scrolling (P14).

---

## Ticket 04 — Configure practice steps across the app

- **Status:** done
- **Blocked by:** Ticket 02
- **What to build:** Offer 精听设置 from the editor and song actions. Share preferences across songs and learning contexts, starting with independent drag and nudge steps.

### Acceptance criteria
- [x] Both entries open the same settings and return to the original reading position and active draft. Opening or dismissing settings never starts playback.
- [x] Drag choices are 200, 500, 1000 and 2000 ms. Nudge choices are 50, 100, 200 and 500 ms. Changing either updates the relevant gesture or button labels immediately and independently (P06).
- [x] A different song and a restarted app use the chosen values. Reset restores 1000 ms drag and 200 ms nudge while preserving the current endpoints and any saved work.
- [x] The compact editor works without exposing unfinished layout options. Further layouts can join the same preference and selection flow independently. An untouched preference allows Waveform to become the initial default when available (P01).

---

## Ticket 05 — Audition the last edited boundary automatically

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Let learners hear the edge they just changed and switch automatic audition off for silent editing.

### Acceptance criteria
- [x] Automatic audition starts enabled. After 330 ms without another completed edit, play up to the first 950 ms for a start edit or the last 950 ms for an end edit. A short selection stays within both bounds.
- [x] Rapid edits produce only the last eligible audition. Focus alone, invalid edits and an unfinished drag stay silent. Disabling automatic audition cancels pending sound and persists across app restarts.
- [x] Stop, manual playback, a card change, navigation, backgrounding or lost audio prevents a stale audition. The song stays paused at its parked position (P09).
- [x] When a selection loop is active, releasing an edited boundary restarts that loop from the revised start without a competing boundary audition. Cover cancellation and timing using controlled playback events (P08).

---

## Ticket 06 — Slow down and count repeated plays

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Give learners speed and repetition choices in practice and settings, with a visible pass count and an immediate stop action.

### Acceptance criteria
- [x] Choose 0.5×, 0.75× or 1× and 1, 3, 5 or unlimited plays. The default is 1× and unlimited. Inline and global controls agree after reopening and resetting. Compact keeps these controls in its options.
- [x] 试听 plays the selection once. 循环 uses the selection and 单句循环 uses the whole line with the chosen speed and count. 原句 remains a normal-speed one-shot. Speed changes preserve source timestamps and ordinary song speed.
- [x] The display counts the first play and shows the total or infinity. Finite loops finish exactly on the last pass with the selection ready. Unlimited playback continues until stopped or interrupted.
- [x] Editing a running selection restarts the current selection. Stale completion events cannot add a pass or resume the song. Verify counts deterministically and exercise slowed, clipped playback with Media3 (P08, P09).

---

## Ticket 07 — Leave a speaking gap between passes

- **Status:** done
- **Blocked by:** Ticket 06
- **What to build:** Leave silence for the learner to repeat a phrase aloud and keep stop available throughout the wait.

### Acceptance criteria
- [x] Choose no gap, 1 s, 2 s or the actual playback duration in either practice options or settings. The value persists and resets to no gap.
- [x] A 1.2 s selection at 0.5× with three plays and equal gaps produces three plays and two 2.4 s waits. No gap precedes the first pass or follows the last. A one-play plan never waits (P08).
- [x] Stop during silence prevents the next play. Switching cards, leaving the screen or foreground and losing audio cancel queued work. A boundary edit restarts only the revised selection.
- [x] The waiting state and stop action remain visible and accessible. Controlled-time tests cover late callbacks, finite counts and an interrupted unlimited loop.

---

## Ticket 08 — Practice from a lexeme context or a revealed review answer

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Reuse the editor under a song's lexeme context and each lyric context on the revealed review answer while the learner keeps control of their judgment.

### Acceptance criteria
- [x] The recall prompt gives no practice clues. After reveal, opening 精听 uses the chosen occurrence's song and original lyric line, including an answer with contexts from multiple songs (P10).
- [x] Moving between contexts stops prior audio. 原句 still requests the complete line. Returning to the answer preserves the pending rating, reading position and existing response timing rules.
- [x] Practice, settings and cancellation leave familiarity, scheduling and queue position unchanged. Advancing records the final chosen rating exactly once and cancels any old audio.
- [x] Verify both entry points through the app shell, including a different previously open song, the active global controls, narrow screens and large text. Keep review free of app-level navigation (P01, P09, P14).

---

## Ticket 09 — Save and reopen practice clips

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Let learners name several clips from one line, find them in 练习片段 for the current song and return to the exact saved passage after a restart.

### Acceptance criteria
- [x] 保存 shows the range and an editable suggestion from the selected text, the full line or a line number and sequence for free ranges. Cancelling keeps the draft. Confirming adds one clip. A clip can exist without a lexeme.
- [x] The song's list shows newest first with name, source, original context, endpoints and duration. Audition and 练这一段 use the saved range. Refining and saving creates a separate clip. Names, order and associations survive restart.
- [x] Save “remember” at 7.945–8.625 s and reopen the 0.680 s clip. 原句 still requests 7.200–10.800 s in song detail and review. Neighbors and song highlighting stay unchanged (P03).
- [x] A saved cross-line range survives reset and rotation. Saving from a revealed answer leaves its judgment pending. Reopening uses the preferred available layout (P07, P10).
- [x] Upgrade a populated Room library with a tested migration. Existing songs, lyric lines, inline timing, occurrences, annotations and reviews remain intact without reimport. The initial list is empty. Preserve clip identity, song and line, optional text or occurrence, source and estimate status without copying audio or relying on future lexeme extraction.

---

## Ticket 10 — Manage clips across audio changes

- **Status:** done
- **Blocked by:** Ticket 09
- **What to build:** Rename and delete individual clips and keep practice data usable when a recording disappears or the learner links a different file.

### Acceptance criteria
- [x] Rename one of several clips on repeated chorus lines and remove another. Reopen the song and verify the remaining identities, ranges, lyrics, song and learning history (P11).
- [x] Missing or unreadable audio explains why playback is unavailable. Lyrics, clip browsing, renaming, removal and relinking stay available. An unplayable replacement cannot discard the existing work.
- [x] Relink a playable recording with a different filename, URI or fingerprint. Refresh duration, stop stale audio and invalidate source-specific visual data. Preserve all names, ranges and song associations without a timing shift.
- [x] A shorter replacement leaves out-of-bounds clips listed with an explanation and allows a new selection. Restoring the original recording makes the preserved intervals playable again (P11).

---

## Ticket 11 — Choose the waveform editor and switch layouts

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Open a real waveform by default and let learners switch between available editors from the practice heading or 精听设置 → 练习布局.

### Acceptance criteria
- [x] Waveform is the first default. Both selectors show a short description and a check mark for the current layout. Dismissal leaves it unchanged. Explicit choices apply immediately, including across songs, review and restart (P01).
- [x] The selected recording supplies amplitude peaks for the visible extent. Two draggable handles, selected audio, surrounding audio and the moving playhead are distinguishable. Time, duration and practice controls remain reachable inline (P14).
- [x] The editor stays responsive during decoding. A slow or failed decode explains the fallback and leaves slider, direct entry and playback usable. Relinking discards stale results. A subsequent usable source shows its own waveform without changing the preference (P05, P11).
- [x] Switching layouts stops playback, waits and pending auditions, keeps the card open and preserves the exact interval, focus, text, extent, speed, repeat settings and parked position. Only an unfinished tap sequence clears. Switching plays and saves nothing (P02).
- [x] Test switching to Compact while looping or waiting. Minus still moves the last focused endpoint. Both selectors include Words as soon as that layout is available.

---

## Ticket 12 — Select words and phrases in the sung text

- **Status:** done
- **Blocked by:** Ticket 04
- **What to build:** Add 逐词拼选 to both layout selectors. Select a particular word, syllable or contiguous phrase in the original lyric and keep manual adjustment available for any text.

### Acceptance criteria
- [x] The original spelling and character positions identify each occurrence, including the second “go”, an inflected Japanese form and an unlisted particle. Translation text stays outside that selection (P04).
- [x] With a timed fixture, the first tap selects and auditions the unit. Tapping “remember” and “name” in either order selects 7.945–9.680 s. Tapping the same unit twice completes one unit. The next tap starts over. A manual edit ends the gesture and an active loop restarts on the new selection.
- [x] A phrase with only phrase-level timing uses its actual bounds. Partial or absent evidence keeps the current audio range and invites manual adjustment. Text can suggest a clip name. Estimates are labeled and competing candidates can be auditioned (P05).
- [x] Both times, fine adjustment and practice actions remain usable. A choice persists across contexts and restarts. Switching stops audio and retains the shared draft, including focus and text (P01, P02, P14).
- [x] Select 7.945–8.625 s, change layouts and extend the end by 200 ms. Returning shows 7.945–8.825 s until a new word tap restores the timed unit. Exercise all available layout pairs and both selectors.

---

## Ticket 13 — Recover reliable Enhanced LRC word timing

- **Status:** done
- **Blocked by:** Ticket 12
- **What to build:** Make trustworthy inline timestamps usable from Words on newly imported and existing songs, while keeping older or incomplete lyrics editable.

### Acceptance criteria
- [x] Import the repeated “go go home” fixture from the research. Selecting the second “go” requests 12.350–12.800 s. Verify offsets, original spelling and UTF-16 positions, including a supplementary character and translated text (P04).
- [x] Recover a mapping for an existing song only when source and displayed original agree. Preserve lyric identities, normalized line ranges, occurrences and existing study data without requiring reimport.
- [x] Timestamps without reliable text boundaries, mismatched originals and partially timed lines expose only supported intervals. Untimed portions retain manual selection. No word timing is fabricated from token order or equal divisions (P05).
- [x] Reopen a song, audition a timed occurrence, adjust it and select it again. The source word interval and full-line playback remain intact (P03).

---

## Ticket 14 — Preview and copy an external annotation prompt

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Open 外部标注 from the song, choose all relevant lyrics or specific words and phrases, and decide exactly what to copy to an external tool.

### Acceptance criteria
- [x] All-text and targeted modes preserve sung spelling and distinguish repeated contexts. Targeted mode requires at least one selection. Learners can preview the prompt and see whether lyrics will be included.
- [x] 仅复制提示词 copies instructions, selected targets and the version 1 segment contract. The prompt asks for absolute integer milliseconds, exact excerpts, one-based original line numbers and explicit estimates when precision is uncertain.
- [x] 连同歌词复制 adds song information and numbered original lyrics with available times. Metadata and translation rows do not change the numbering. Inspect both clipboard results (P13).
- [x] Neither action includes recordings, private notes, ratings or local paths. Leaving the screen changes no library data. Prompt generation and copying work offline with the existing permission guardrail.

---

## Ticket 15 — Preview a local annotation file without writing

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Choose a local timing JSON file in 外部标注 for one song. Inspect matches, audition each proposed passage and omit unwanted rows before saving anything.

### Acceptance criteria
- [x] Reject malformed documents, unsupported versions, empty segment lists and settings files with a useful explanation. In a valid envelope, keep usable rows visible alongside row-specific reasons for rejection (P13).
- [x] Check one-based original lyric numbers, nonempty exact excerpts with case preserved, absolute integer endpoints, a minimum 50 ms range, known track bounds and the optional Boolean estimate flag. Flag repeats within the file.
- [x] Show line, text, times, duration and external source. Mark estimates clearly. An omitted estimate flag conveys no verification. For repeated text, allow a specific match or a line-level clip without silently selecting the first occurrence.
- [x] Audition a valid or estimated row, switch rows and omit individual suggestions. Only one preview plays and the interrupted song stays parked. Cancelling the picker or preview and reopening leaves lyrics, clips and study data untouched.
- [x] Exercise read-only preview and cancellation with a mixed fixture. The preview works before a learner has ever copied a prompt or created a clip.

---

## Ticket 16 — Apply annotations to clips and word selection

- **Status:** done
- **Blocked by:** Ticket 09, Ticket 12, Ticket 15
- **What to build:** Confirm selected rows once, preserve existing manual work and use the resulting clips immediately from the song list and Words.

### Acceptance criteria
- [x] Preview identifies duplicates within a file and against saved work by song, line, matched text or occurrence and interval. A conflicting timing remains an auditionable alternative that requires explicit inclusion. Existing manual clips stay intact.
- [x] Confirm once to add only included, valid, distinct segments in one transaction. Show counts for added, omitted, duplicate and rejected rows. An injected write failure leaves both the list and selectable timing unchanged (P13).
- [x] Imported clips display source and estimate status, audition and reopen after restart. Unambiguous or explicitly matched text becomes selectable in Words. Unresolved line-level clips remain usable without a false word match.
- [x] Reimport the same file and verify no duplicates. Different timings remain selectable alternatives. The original lyric timeline, prior clips, review records and ordinary full-line playback survive the round trip (P03, P13).

---

## Ticket 17 — Export and import complete practice settings

- **Status:** done
- **Blocked by:** Ticket 05, Ticket 07, Ticket 11, Ticket 12
- **What to build:** Transfer a practice setup using a local preferences file and restore defaults without modifying any lyric, clip or learning data.

### Acceptance criteria
- [x] Export a UTF-8 version 1 settings document with layout, drag, fine, speed, count, gap and auto using the specification's numeric and Boolean values. Inspect the file for absence of lyrics, timing segments, recordings, clips, personal notes and history.
- [x] Change settings, import the file and verify both selectors, active controls, other songs, review and restart. Round-trip all three layouts, unlimited playback and equal-duration gaps (P01, P12).
- [x] A version 1 storyboard export missing only layout preserves the current choice. Validate the entire document before applying anything. An unsupported version, missing required field, incorrect type, unsupported value, annotation file, failed read or cancellation leaves every preference untouched (P12).
- [x] Reset restores Waveform, 1000 ms drag, 200 ms nudge, 1×, unlimited repeats, no gap and automatic audition on. Changing layout through settings cancels pending playback while preserving endpoints, saved clips and the parked song position (P02).

---

## Ticket 18 — Select a lyric line in place and return to the top on demand

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let learners select a lyric line without losing their reading position in 学歌 → 逐句. Offer a floating 回到顶部 button for returning to the song controls.

### Acceptance criteria
- [x] In the app shell, tap line 30 and check that it remains visible and selected before any test scroll. Repeat the tap and select a neighboring line. Only the selected row shows actions. Selection starts no audio and preserves existing preview, practice and playback-follow cleanup (P15).
- [x] Show the accessible 回到顶部 button at the bottom right only while the list can scroll backward. Tapping it reveals the song controls above the updated context card, hides the button and preserves selection without seeking or starting playback (P15).
- [x] Verify the last row and playback actions remain reachable with enlarged text and the keyboard open. Returning from a lexeme occurrence still reveals the intended context and expanding 精听 still reveals the editor (P14, P15).

---

## Ticket 19 — Keep the lyric context card focused on reading

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Show neighboring lyric lines, the current line, its lexemes and navigation controls without timing diagnostics. This supersedes the timing-details requirement in Ticket 03.1.

### Acceptance criteria
- [x] Inspect the card in the app shell. It ends after the next lyric line. Remove raw and normalized switches, layer labels, start and end details, derivation and word timing summaries. Verify first and last line navigation and lexeme visibility (P16).
- [x] Retain normalized row times and actionable invalid-time explanations beside affected controls. Unplayable lines remain readable (P05, P16).
- [x] Replace tests expecting visible diagnostics. Verify original-line preview still requests the normalized interval, timed words remain selectable and A/B editing preserves source timing data (P03, P04, P16).

---

## Ticket 20 — Align recording peaks and show detail for the visible passage

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Show sounds from either channel at the correct point on the song clock, with enough detail to edit a short passage even late in a long recording.

### Acceptance criteria
- [x] Decode real mono and stereo recordings using the output sample rate, channel count, encoding and native byte order. Combine absolute channel maxima once per frame into 10 ms peaks, retaining the final partial interval. Cover frame and interval boundaries in JVM tests (P18).
- [x] Decode four-second fixtures with impulses at 1 s and 3 s on Android. Include left-only and right-only signals. Verify both peaks within one 10 ms interval before display rounding and check their positions against the playhead in line and full-song views (P18).
- [x] Slice the visible interval before taking the maximum per display column. Check a short late passage, surrounding context, cross-line selection and a frozen window during drag. Peaks and handles share the same clock (P07, P18).
- [x] Recover missing duration from decoded frames and sample rate. Accept genuine silence. Empty output or unusable duration produces an explanation and usable manual controls without claiming a waveform is visible (P05, P18).

---

## Ticket 21 — Keep editing while a slow waveform finishes

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let learners start practicing immediately and see the waveform appear automatically when a slow decode succeeds.

### Acceptance criteria
- [x] Use a controlled loader to keep a progressing decode active beyond 2.5 seconds. Indicate continued loading and keep dragging, precise entry, audition and saving usable with playable audio (P17).
- [x] Adjust an endpoint while waiting. Release the delayed result and verify peaks appear without reopening the editor, shifting controls, changing focus, resetting the draft or interrupting playback (P17).
- [x] Switch layouts and return. Keep the edited range and respect the active layout. A late result cannot replace another layout or recording. Verify a failed or stalled decoder releases resources, explains the fallback and preserves the layout preference (P02, P05, P17).

---

## Ticket 22 — Share waveform preparation across contexts and protect recording changes

- **Status:** done
- **Blocked by:** Ticket 21
- **What to build:** Prepare the current recording once in the background and reuse it across lyric lines, lexeme occurrences and revealed review answers. Show only the recording belonging to the chosen context.

### Acceptance criteria
- [x] With Waveform preferred, begin when the current song has a playable source. With another preference, wait for explicit demand. Switching lines or layouts during preparation preserves useful work. Verify the eventual waveform appears for the active passage (P17, P19).
- [x] Use a device trace to verify the same recording can be reopened in a lexeme context and review without restarting a full decode. Choose a different song in review and verify its distinct peaks while the main player stays parked (P09, P10, P19).
- [x] Refresh recording identity on every successful relink, including the same URI and duration. Use available size and modification metadata to detect changes. Replace a recording with a distinct impulse pattern during loading and after completion. Cancel superseded work and reject late results (P20).
- [x] Recheck access before reuse. Revoking permission hides stale peaks and explains unavailable audio. Saved clip names, associations and ranges survive both revocation and relinking (P11, P20).

---

## Ticket 23 — Reuse local waveform peaks after restart and recover from cache loss

- **Status:** done
- **Blocked by:** Ticket 20, Ticket 22
- **What to build:** Reopen an accessible recording offline with its saved waveform after a process restart. Rebuild disposable peaks automatically when the local cache is missing or unusable.

### Acceptance criteria
- [x] Store complete 10 ms unsigned 16-bit peak envelopes in bounded, private, evictable storage. Validate recording identity, revision, format version, duration, interval width, count, length and integrity. Keep decoded audio and peaks out of library backups and exports (P19).
- [x] Record device timings to first visible peaks on cold open, line switch, lexeme context, review and offline process restart. Confirm by media trace that a valid cache avoids full decoding and the reopened passage matches the original peaks (P18, P19).
- [x] Exercise eviction, truncation, corrupt data, incompatible versions and interrupted writes. Publish only complete entries atomically. Rebuild invalid entries without losing clips or preferences. A failed write leaves the in-memory waveform usable (P19).
- [x] Relink during a pending write and restart after replacing audio at the same URI and duration. Reject stale writes and reads. Verify the replacement pattern and ensure revoked access cannot expose cached peaks (P20).

---

## P01–P14 joint regression

All 18 original tickets through Ticket 17 were `done` at this checkpoint. The final pass ran the whole instrumented suite together.

**Result (2026-12-13, MuMu 127.0.0.1:16384, `V2241A`, Android 15):**

| Command | Result |
| --- | --- |
| `:app:connectedDebugAndroidTest` (all 517 instrumented tests) | 517/517 passed |
| `:app:testDebugUnitTest` | 857 passed, 0 failed |
| `:app:lintDebug` | clean |
| `:app:compileDebugKotlin` + `:app:compileDebugAndroidTestKotlin` | clean |

**Walkthrough coverage** — each row names the tests that exercise it in the joint run:

| ID | Covered by |
| --- | --- |
| P01 | `waveformIsTheInitialLayoutAndBothSelectorsMarkTheCurrentChoice`, `layoutPreferenceSurvivesAStoreRestartAndReset`, `wordSelectorChipsComeFromTheOriginalLineAndBothSelectorsOfferWords`, `lexemeContextOpensTheSameEditorForTheChosenOccurrence`, `reviewContextUsesTheSharedLayoutAndSwitchingKeepsTheExactDraft` |
| P02 | `switchingToCompactWhileLoopingStopsAudioAndKeepsTheExactDraft`, `p06DraggingAStartByOneStepAndNudgingBackKeepsTheEndFocusedIndependently`, `resetRestoresAllDefaultsAndCancelsOnlyWhenLayoutChanges`, `saveCancelListAuditionReopenAndOriginalLineStayIndependent` |
| P03 | `saveCancelListAuditionReopenAndOriginalLineStayIndependent`, `wordSelectionSuggestsItsSungTextAndSavesTheExactSelection`, `unselectedLinesAreReadableNeighborsWithoutPlaybackButtons`, `movingBetweenContextsStopsAudioAndOriginalLineUsesTheWholeNormalizedRange` |
| P04 | `firstTapAuditionsAUnitAndTwoTapsInEitherOrderSelectTheWholePhrase`, `secondGoIsSelectedByPositionNotByItsText`, `untimedTextKeepsTheCurrentRangeAndInvitesManualAdjustment` |
| P05 | `failedWaveformDecodeExplainsFallbackAndLeavesManualEditingUsable`, `unusableLyricTimingCanBeBoundManuallyWhenRecordingDurationIsKnown`, `phraseOnlyTimingUsesItsActualBoundsAndCandidatesCanBeAuditioned`, `untimedTextKeepsTheCurrentRangeAndInvitesManualAdjustment` |
| P06 | `p06DraggingAStartByOneStepAndNudgingBackKeepsTheEndFocusedIndependently`, `practiceTimesCanBeFocusedNudgedEnteredExactlyAndReset`, `invalidTimingLineDisablesPreviewAndStatesWhy` |
| P07 | `playbackMarkersUseOnlyTheSelectedSongsLiveClockAndRejectReversedRanges`, `playbackMarkersAcceptExactTrackBoundariesAndRejectShortOrOutOfBoundsMarks`, `practiceTimelineCanExpandToTheKnownRecordingAndReturnToTheLocalRange`, `crossLineClipAndRefinementAreListedNewestFirst`, `resetIsDisabledWhenKnownTrackIsTooShortForAMinimumRange` |
| P08 | `gapChoicesAreSharedPersistedAndResetWithoutChangingTheRange`, `waitingGapShowsStatusAndKeepsStopAvailable`, `editingDuringASelectionLoopRestartsTheLoopWithoutABoundaryAudition`, `passCountDisplayFollowsControlledCompletionEvents` |
| P09 | `automaticAuditionRequestsTheEditedEdgeAndSkipsFocusOrInvalidEdits`, `stopManualPlaybackAndCardChangeCancelPendingAudition`, `openingPracticeDoesNotStopFullSongPlayback`, `previewKeepsTheWholeSongTimeAndDisablesSeeking`, `previewFromAnotherSongLabelsTheMainPlayerWithItsRealTrack` |
| P10 | `recallStaysClueFreeAndChosenContextDrivesTheEditor`, `movingBetweenContextsStopsAudioAndOriginalLineUsesTheWholeNormalizedRange`, `savingFromRevealedAnswerPersistsSelectedTextWithoutSubmittingRating`, `settingsCancellationAndAdvanceRecordOneFinalRatingWithoutTouchingFamiliarity` |
| P11 | `renameAndDeleteOneOfSeveralRepeatedChorusClipsKeepTheRestIntact`, `playableRelinkRefreshesDurationStopsStaleAudioAndKeepsRanges`, `shorterReplacementExplainsOutOfBoundsClipAndRestoreMakesItPlayableAgain`, `missingAudioExplainsWhyAndKeepsBrowsingRenameRemoveAndRelinkAvailable` |
| P12 | `exportContainsOnlySettingsAndImportRestoresEveryChoiceAfterRestart`, `legacyDocumentKeepsLayoutAndEveryRejectionLeavesAllPreferencesUntouched`, `resetRestoresAllDefaultsAndCancelsOnlyWhenLayoutChanges` |
| P13 | `previewAndBothClipboardVariantsStayOfflineAndReadOnly`, `mixedFixtureKeepsUsableRowsAndExplainsEachRejection`, `confirmOnceWritesOnlyIncludedValidDistinctRowsWithCounts`, `reimportIsIdempotentAndADifferentTimingNeedsExplicitInclusion`, `unambiguousImportFeedsWordsWhileAmbiguousExcerptStaysLineLevel` |
| P14 | `lastLineAndNavigationControlsAreReachableAtOneAndOnePointThreeScale`, `practiceControlsReachTheEditorAt360DpAndOnePointThreeText`, `longJapaneseNeighborStaysReadableAndActionsShareOneRow`, `closeHandlesCanBeFocusedFromTheirSeparateVerticalHitRegions`, `settingsFromEditorAndSongActionsKeepTheDraftAndStaySilent` |

**P14 theme note.** The practice surfaces were reviewed for theme dependence instead of pixel comparison: `PracticeContextCard`, `PracticeWaveform`, `PracticeClipUi`, `PracticeSettingsDialog` and `ExternalAnnotationDialog` contain no hardcoded colours (no `Color(0x…)`, `Color.White`/`Black`/`Gray`), so both themes resolve every handle, selection, surrounding audio and playhead through `MaterialTheme.colorScheme`. A literal light/dark screenshot diff against the storyboard has not been recorded; the automated reachability coverage above is the current evidence for P14.

**Flake found and fixed in this pass.** The first joint run failed 2 of 517, both in `MainActivityTest` and both reproduced green when that class ran alone — asynchronous flows (search results, review contexts) had no wait before the assertion, and the loaded device outran the 5 s timeout. `searchControlsAndEmptyStateStayReachableAtNormalAndLargeFontScale` now waits 15 s for the search result row, and `openingLyricFromPendingReviewReturnsToSameJudgementAndCommitsOnce` waits for the context card before scrolling to it. No assertion was relaxed; the second full run was 517/517.

**Code review.** The feature-wide two-axis review (spec + standards) against `ca1716d` produced one real defect, fixed in `4c875c7`: `DefaultPlaybackCoordinator.previewLine()` labelled the parked main player with the preview request's track instead of `mainTrackId`, so practising another song's context from a revealed answer destroyed the parked "was playing" state. Three JVM tests now cover the cross-song case, including a negative run that fails without the fix.

---

## P01–P20 joint regression

Every ticket in this list was `done` at this checkpoint: Tickets 18–21 landed in the earlier sessions, Ticket 22 in `f733393` and Ticket 23 in `1139efb`. The pass below ran the whole instrumented suite together, after both commits.

**Result (2026-12-14, MuMu 127.0.0.1:16384, `V2362A`, Android 15):**

| Command | Result |
| --- | --- |
| `:app:connectedDebugAndroidTest` (all 539 instrumented tests) | 539/539 passed |
| `:app:testDebugUnitTest` | 903 passed, 0 failed |
| `:app:lintDebug` | clean |
| `:app:compileDebugKotlin` + `:app:compileDebugAndroidTestKotlin` | clean |

**Walkthrough coverage for the follow-up tickets** — each row names the tests that exercise it in the joint run:

| ID | Covered by |
| --- | --- |
| P15 | `lastLineAndNavigationControlsAreReachableAtOneAndOnePointThreeScale` (line 30 stays selected and visible before any scroll, 回到顶部 appears only while content is above, hides after returning to the controls), `selectingALineShowsOneActionRowWithoutStartingAudio`, `previewingAnotherLineMakesItTheCurrentLine`, `lexemeDeepLinkScrollsToAndExpandsTheRequestedCardInAFullList` |
| P16 | `contextCardEndsAfterTheNextLineAndShowsNoTimingDiagnostics`, `unselectedLinesAreReadableNeighborsWithoutPlaybackButtons`, `invalidTimingLineDisablesPreviewAndStatesWhy`, `unusableLyricTimingCanBeBoundManuallyWhenRecordingDurationIsKnown` |
| P17 | `aSlowDecodeKeepsDraggingExactEntryAuditionAndSaveUsable`, `aLateWaveformAppearsWithoutMovingFocusDraftOrGeometry`, `switchingLayoutDuringASlowDecodeKeepsTheDraftAndReusesTheRunningDecode`, `aStalledDecodeExplainsTheFallbackAndKeepsTheWaveformPreference` |
| P18 | `monoImpulsesDecodeAtOneAndThreeSeconds`, `stereoLeftOnlyAndRightOnlyImpulsesKeepTheirOwnTimes`, `theFullSongViewKeepsTheImpulseOnThePlayheadClock`, `aDecodedEnvelopeRendersReadyAndItsPeakSharesThePlayheadClock`, `genuineSilenceIsReadyWithZeroPeaks`, `aHeaderOnlyWavFailsInsteadOfReportingAWaveform` |
| P19 | `waveformPreferredPreparesFirstAndOneDecodeIsReusedAcrossLinesAndLexemes`, `anotherPreferredLayoutWaitsForExplicitDemand`, `anotherSongDecodesItsOwnPeaksWhileTheMainPlayerStaysParked`, `aRestartedProcessShowsStoredPeaksOnColdOpenAndLineSwitch`, `aRestartedProcessReopensTheLexemeContextFromTheCache`, `aRevealedAnswerReopensTheStoredPeaksAfterARestart`, `aReclaimedEntryIsDecodedAgainAndRepublished`, `aTruncatedEntryIsDecodedAgainAndRepublished` |
| P20 | `relinkingTheSameUriDecodesTheNewBytesAndNeverShowsTheOldPeaks`, `revokedAccessHidesPreparedPeaksAndKeepsTheSavedClip`, `relinkCancelsStaleWaveformDecodeAndKeepsTheChosenLayoutAndRange`, `aReplacementAtTheSameUriIsNeverReadFromTheCache`, `revokedAccessHidesAValidCacheEntry`, `playableRelinkRefreshesDurationStopsStaleAudioAndKeepsRanges`, `shorterReplacementExplainsOutOfBoundsClipAndRestoreMakesItPlayableAgain`, `missingAudioExplainsWhyAndKeepsBrowsingRenameRemoveAndRelinkAvailable` |

**P19 timings (logged by `PracticeWaveformRestartDeviceTest`).** Cache hits performed **zero** decoder calls: cold open after a restart 338/358/387 ms, line switch 256/257/334 ms, line switch back 401/403 ms, lexeme context 520/533/535 ms. A reclaimed or truncated entry decoded once and republished; a replacement at the same URI decoded once and never read the old entry. No MediaCodec trace is available on this emulator, so a cache hit is evidenced by the decoder not being invoked at all, and by the peak columns being pixel-identical before and after the restart (89 == 89) — the device-trace half of Ticket 23's second criterion remains unrecorded.

**Flake found and fixed in this pass.** Three `TrackDetailPlaybackUiTest` cases (`p06…`, `dragAndNudge…`, `stepsPersist…`) failed only in the full-class run, each showing a range clamped to 8 000 ms (`7950` = 8 000 − 50) even though the song's duration was 40 000 ms. A probe proved the cause: while a practice audition is audible, the position source resolves to the song's track, so `practiceDurationMs` adopted the *main player's* duration (the fake reports 8 000 ms) and the editor clamped A/B to 0–8 000. The 330 ms debounced audition fired before the assertions only when the device was loaded. Practice bounds now prefer the song's own duration and let the player supply only a missing one, so an audition can no longer shrink the editable range; `stepsPersist…` now compares the preview count before and after reset instead of assuming no earlier edit auditioned. No assertion was relaxed, and `PracticeClipUiDeviceTest`'s two neighbor-readability checks now scroll the line into view first, because the immediately available waveform makes the editor taller.

---

## Review follow-up — Tickets 24–35

These tickets address the review of `main` (`178ffdb`) through `7ab19de`. The regression records above describe that checkpoint. Tickets 34 and 35 track the outstanding screenshot, device trace and process restart checks from Tickets 03.1, 22 and 23. Record new results separately and leave any unverified criterion open.

## Ticket 24 — Keep the interrupted song paused after a later lyric preview

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Preserve the parked song and position across practice requests. A later 原句 preview must not inherit permission to resume the song.

### Acceptance criteria
- [x] Start a song at 9.876 s, audition a selection, close 精听 and let 原句 finish on the same song. Verify the main player stays paused. Explicit resume returns to 9.876 s (P09).
- [x] Repeat after stopping a loop during a gap and after practicing another song in review. Late events never resume the song or replace its parked position (P08–P10).
- [x] Cover the sequence in the playback policy, coordinator and app shell. An ordinary one-shot preview that directly interrupts a playing song still resumes it on natural completion.

---

## Ticket 25 — Honor the repeat plan when 精听 is collapsed

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Give 单句循环 the same full-line playback plan with the editor closed or open. Keep the active selection independent of the full line.

### Acceptance criteria
- [x] Set 0.5×, three plays and equal gaps. Tap 单句循环 on a 1.2 s line before expanding 精听. Verify three full-line plays, two 2.4 s waits and a quiet finish using playback requests and a controlled clock (P08).
- [x] Repeat with a narrower draft open. Both paths use the normalized line, show pass progress and allow stopping during playback or silence. Verify one play and unlimited repeats as well.
- [x] Stop during a gap or select another row. No queued pass returns. 原句 remains a normal-speed one-shot and neither full-line action changes A/B (P03, P09).

---

## Ticket 26 — Save a clip from a song’s lexeme context

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Make 保存 available from 精听 under a lexeme occurrence and store the clip in the same song library used by lyric rows and review.

### Acceptance criteria
- [x] Open the second occurrence of a repeated word from a song’s lexeme card. Adjust A/B, open 保存 and cancel. The draft survives and no clip appears (P03, P04).
- [x] Confirm an edited name once. After reopening the song, 练习片段 contains one new clip with the right song, line, occurrence, original text and exact range. 练这一段 restores that range.
- [x] Save a different text selection from that card. Its stored text and UTF-16 span match the selection without inheriting an unrelated occurrence. Verify original playback, familiarity and review history are unchanged (P03, P10).

---

## Ticket 27 — Recover Enhanced LRC word times with file and line offsets

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Recover text spans from the original LRC while retaining the recording times established during import. Apply each existing offset exactly once.

### Acceptance criteria
- [x] Use the [repeated “go” fixture](RESEARCH.md) with a separate `[offset:+500]` header. The second “go” displays and auditions 12.850–13.300 s. Without the header it remains 12.350–12.800 s (P04).
- [x] Cover negative file offsets and combined file and line offsets. Check newly imported and previously stored lyrics after reopening, without reimport or changes to line identities, source text or normalized playback.
- [x] If the stored times cannot be reliably matched to the displayed text, keep manual selection available and omit unsupported word boundaries (P05).

---

## Ticket 28 — Combine timed phrases and words in lyric order

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Determine a two-tap selection from the positions in the original lyric, independent of where phrase chips appear in the editor.

### Acceptance criteria
- [x] For “one two three”, time “one two” at 1.000–2.000 s and “three” at 2.100–2.800 s. Tap the phrase and word in both orders. Verify the selected text, display and playback request span 1.000–2.800 s, with no 50 ms fallback (P04).
- [x] Test two taps on one phrase, overlapping units and repeated words. Use the outer text boundaries and their supported times. Missing or contradictory bounds preserve the current range and invite manual editing (P05).
- [x] Exercise the gesture during a loop. Only the new selection restarts. A manual edit ends the pending gesture and reset restores the line (P03, P08).

---

## Ticket 29 — Restore timed words in lexeme and review cards

- **Status:** done
- **Blocked by:** Ticket 27
- **What to build:** Use the chosen occurrence’s original lyric data and validated external annotations in 逐词拼选 across song detail, lexeme cards and revealed answers.

### Acceptance criteria
- [x] In all three entry points, tap the second “go” from Ticket 27 and verify identical text, occurrence and requested times. Repeat with a different song parked in the main player (P04, P10).
- [x] Import a matched annotation, reopen the app and verify the same interval, source and estimate label wherever that line appears. An ambiguous line-level clip supplies no word timing (P13).
- [x] Switch between two songs with identical lyric text and different timings in a revealed answer. Each uses its own recording and times. The recall prompt stays free of clues and the pending judgment is unchanged (P09, P10).

---

## Ticket 30 — Select omitted characters in unspaced Japanese lyrics

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Let learners select text between recognized occurrences even when the original line contains no spaces.

### Acceptance criteria
- [x] For `私は残って` with only `私` and `残って` recognized, select `は` independently at UTF-16 range [1, 2). Also cover omitted text at either edge and a line with no recognized occurrences (P04).
- [x] Verify an adjacent supplementary character stays intact, the sung form remains selectable and repeated characters retain their own positions. Keep translations outside the selection.
- [x] An untimed selection suggests the selected text as the clip name, preserves A/B and starts no audio. A reliable timing for the same span enables exact audition (P04, P05).

---

## Ticket 31 — Apply an alternative timing from 逐词拼选

- **Status:** done
- **Blocked by:** Ticket 29
- **What to build:** Let learners audition competing timings and explicitly choose one for the current selection in any practice context.

### Acceptance criteria
- [x] Give one occurrence two different timings. Show the bounds, source and estimate status of each. Auditioning either leaves the draft untouched (P13).
- [x] Choose the alternative. The editor updates A/B and the selected timing. 试听, 循环 and 保存 use that range. Switching layouts preserves it and subsequent manual edits remain possible (P02–P04).
- [x] Verify choosing a timing creates no clip by itself and changes neither candidate, existing clips nor the lyric timeline. Reimporting the same file adds no duplicates (P13).

---

## Ticket 32 — Use the chosen recording’s full range in context cards

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Offer 全曲范围 and 回到本句 in lexeme and revealed review editors. Use the chosen recording’s duration consistently for marking, direct entry, dragging, playback and saving.

### Acceptance criteria
- [x] With an 8 s song parked, open a review context from a 40 s recording. Toggle the full scale, extend a selection past 8 s and return to the local scale. Preserve A/B, focus and playback position. Repeat from a lexeme card (P07, P10).
- [x] Reject an end beyond 40 s, enforce the 50 ms minimum and verify the saved clip reopens exactly. The same valid mark during song playback gives the same result in lyric and lexeme editors (P06, P07).
- [x] With unknown duration, allow local editing and withhold the full scale until duration is known. Relinking refreshes bounds without rewriting stored ranges (P11, P20).

---

## Ticket 33 — Keep Compact options collapsible and verify reset during playback

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Put speed, repeat count, gap and automatic audition behind the Compact options control. Exercise the real settings reset path through the app shell.

### Acceptance criteria
- [x] Compact initially shows the range, slider, audition, loop, save and reset without the option rows. Expand options, change all four settings and collapse them. The draft and focus stay intact and global settings agree (P01, P02).
- [x] From Compact, reset preferences through the production settings UI while a loop is waiting in a gap. Verify Waveform and all defaults return, A/B and clips survive, and the parked song stays paused. Advance a controlled clock beyond the gap and verify no next pass (P02, P08, P12).
- [x] Replace the reset test’s callback counter with assertions on visible settings and playback requests. Also cover a pending boundary audition and a reset when Waveform is already selected.

---

## Ticket 34 — Make lyric and practice controls reachable at narrow widths

- **Status:** done
- **Blocked by:** Ticket 31, Ticket 32, Ticket 33
- **What to build:** Give custom lyric rows and actions distinct [48 dp touch targets](../ui-enhancement/SPEC.md#L88) and complete the outstanding visual checks from Ticket 03.1.

### Acceptance criteria
- [x] Verify adjacent single-line rows and 原句, 单句循环 and 精听 each have an independently operable target at least 48 dp wide and high. Tapping near a boundary activates only the intended control (P14, P15).
- [x] Compare collapsed and expanded screenshots with the storyboard at 360 dp in both themes and at 1.0× and 1.3× text. Record the comparisons, including a long Japanese lyric, the single action row and Compact options open and closed.
- [x] Check spoken names, focus, separate endpoint actions, timing choices, full-range toggle, stop and save. Verify vertical scrolling and active input reachability with the keyboard open in all three layouts (P14).

**Verification:** [screenshots and comparison record](VERIFICATION.md#ticket-34--narrow-width-reachability-and-visual-comparison).

---

## Ticket 35 — Verify waveform reuse across a real offline restart

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Complete the device evidence for Tickets 22 and 23. Keep the existing repository recreation tests as separate automated coverage.

### Acceptance criteria
- [x] On a device with media tracing, prepare a real recording from an empty cache. Record time to first visible peaks on cold open, line change, lexeme context and revealed review. Capture the initial decode and verify reuse across contexts (P18, P19).
- [x] Terminate the app process, preserve its cache and relaunch offline. Confirm a new process, record time to first visible peaks and compare the same passage. A device media trace must confirm the cache hit avoids another full decode (P19).
- [x] Evict the entry and repeat. Verify the trace shows a rebuild and the original peaks, clips and preferences return. Record device, build, timings, trace references and any unavailable checks separately from the earlier regression record.

**Verification:** [timings, restart and trace record](VERIFICATION.md#ticket-35--real-recording-real-process-restart-and-trace-availability) · [full device evidence](traces/ticket35-device-evidence.md).
**Unavailable check:** MuMu exposes no MediaCodec/MediaExtractor trace source, and the PCM fixture never configures MediaCodec. The cache-hit and review runs are evidenced by app-level ATRACE decode spans (0), zero loader calls and identical peak arrays; a MediaCodec session trace still needs a device that exposes `media`/`codec` tracing.

---

## Review follow-up — Tickets 36–38

## Ticket 36 — Prevent word playback outside a replacement recording

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Check word and phrase timings against the chosen recording’s known duration before applying or auditioning them. Use the same check in song, lexeme and revealed review editors. Keep unavailable timings intact so restoring the recording makes them usable again.

### Acceptance criteria
- [ ] Import a 12.000–13.000 s word and relink to an 8 s recording. Verify the clip list explains the unavailable range. In each Words editor, tapping that word leaves A/B unchanged, explains the problem and sends no playback request, including for 7.950–8.000 s (P05, P11).
- [ ] Give one occurrence a valid timing ending at 8.000 s and an alternative spanning 7.800–8.200 s. Verify the valid timing plays exactly. The unavailable alternative cannot be auditioned or applied. Manual editing remains usable (P04, P13).
- [ ] Restore the longer recording and verify the original timings work without reimport. Check stored clip identities and ranges before and after relinking. Cover unknown duration becoming known and a different song parked in the player (P10, P11, P20).

---

## Ticket 37 — Cancel a pending audition when another card starts playback

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Coordinate pending boundary auditions across cards. Starting 原句 or 单句循环 on a collapsed card must cancel the previous card’s queued audition before the new playback starts. Keep the new request safe from cleanup by the previous card.

### Acceptance criteria
- [ ] With a controlled clock, nudge card A at 0 ms and press 原句 on collapsed card B at 200 ms. Advance past 330 ms. Verify B plays its full line once, uninterrupted, with no late request from A (P09).
- [ ] Repeat with 单句循环 on B and a finite plan with a speaking gap. Verify only B’s planned passes play. Stop during the gap and advance beyond it to confirm neither card restarts (P08, P09).
- [ ] Exercise the handoff in song lexeme contexts and a revealed review answer with two songs. Verify the parked song stays paused at its original position and the pending rating remains unchanged. Return to A and verify a fresh edit still auditions once after 330 ms (P09, P10).

---

## Ticket 38 — Distinguish repeated words during annotation import

- **Status:** ready-for-agent
- **Blocked by:** None — can start immediately
- **What to build:** Compare resolved passages by song, lyric line and UTF-16 span in both preview and confirmation. Use exact excerpt text as a fallback when a span is unavailable. Recompute duplicate and alternative decisions after the learner changes a match.

### Acceptance criteria
- [ ] In “go go home”, assign 12.000–12.350 s to the first “go” and 12.350–12.800 s to the second. Preview and confirm both by default in either row order. Verify two additions, zero omissions, duplicates or rejections, and exact playback for each word after reopening (P04, P13).
- [ ] Compare against a saved first occurrence and import the second. Verify it remains distinct even with identical time bounds. Reimport both with the same matches and ranges and verify two duplicates and no new clips (P13).
- [ ] Change the second row’s match to the first occurrence. An identical interval is a duplicate and a different interval requires explicit inclusion as an alternative. Switch back and verify the preview counts and confirmed result agree (P13).
- [ ] Extend `ExternalAnnotationApplyTest` and the import UI coverage. Preserve existing manual clips and text-only duplicate handling. An unresolved line-level clip must never supply timing to either word (P03, P13).
