# V1.2 · File selection, song management and bilingual lyrics

Draft for discussion

## Problem Statement

A learner keeps recordings and lyrics in a preferred file manager such as MT Manager. Files can be hard to select, and a temporary audio grant may expire after import. A translation written beside or below a lyric line can also become part of the sung text, distort language detection or create a second line with unusable timing.

## Solution

Offer the system picker and compatible file managers for each selection. Show how audio will remain available. Preview original lyrics and translations side by side before language confirmation, then let the learner show or hide translations while studying.

Give an existing song two independent actions, **更换音频** and **更换歌词**. Show which file is changing and what will be preserved. A learner who moves a recording can resume practice without importing a duplicate song. A learner who finds better lyrics can inspect the effect on saved work before accepting them.

## User Stories

1. As a learner, I want to keep using the system picker, so that my current import workflow continues to work.
2. As a learner, I want to choose MT Manager when available, so that I can use my familiar folders and bookmarks.
3. As a learner, I want to choose audio and lyrics from different apps, so that I can combine files from different locations.
4. As a learner, I want to cancel a picker without losing earlier choices, so that I can retry a single step.
5. As a learner, I want valid LRC files with generic file types to be selectable, so that my file manager's labels do not prevent import.
6. As a learner, I want an explanation when a file is unreadable or unsuitable, so that I can replace it.
7. As a learner, I want to know when audio access will expire, so that I can choose a durable option.
8. As a learner, I want to see the size of an optional local audio copy, so that I can decide whether to use storage.
9. As a learner, I want to play an imported song after restarting, so that I can study offline.
10. As a learner, I want to recognize a song I already imported through another picker, so that I can avoid duplicates.
11. As a learner, I want a translation following the original on the same line to appear separately, so that I can read both.
12. As a learner, I want same-time and adjacent translation lines paired with the original, so that I hear only one lyric line.
13. As a learner, I want to preview a separator across the file, so that I can check a batch of proposed splits.
14. As a learner, I want to keep a mixed-language line intact, so that genuine sung words stay in the original.
15. As a learner, I want to keep simultaneous singers separate, so that their lyrics survive import.
16. As a learner, I want language detection and lexeme extraction to use the original, so that translations stay out of my review queue.
17. As a learner, I want to hide translations, so that I can test my understanding before revealing them.
18. As a learner, I want to replace the recording without selecting lyrics again, so that I can keep using the same song and practice clips.
19. As a learner, I want to read lyrics, review vocabulary and edit notes when a recording goes missing, so that I can continue studying until I find it.
20. As a learner, I want to preview replacement lyrics against my current song, so that I can spot lost lines, repeated choruses and mismatched annotations.
21. As a learner, I want to cancel a replacement or retry a failed one, so that my previous files and study records stay usable.

## Implementation Decisions

### File selection and bilingual preview

- Retain Android's Open Document flow. Add an Other apps chooser using Get Content for openable files. Offer installed handlers through Android and keep the system fallback available during import and relinking.
- Accept relevant MIME types and validate the selected content. Read lyrics while access is available. Verify durable audio access or offer a private copy or reselection. Clean up abandoned copies.
- Account for different providers returning different identifiers for the same recording. Avoid using a generated copy destination as evidence of a new song.
- Preserve original rows, whitespace and inline marker positions before cleanup. Support tabs, repeated spaces, a chosen separator and suggested single-space splits. For “Hold me close 抱紧我”, suggest a boundary after “close”. Keep ambiguous lines intact unless confirmed.
- Pair translations before deriving line ends and validating timestamps. Offer file-wide choices and individual corrections. Preserve the original text separately for line identity, grammar matching and lexeme extraction.
- Save the confirmed result atomically. Keep existing songs unchanged unless the learner requests reprocessing.

### Replace a recording

- Make both pickers available for relinking. Preserve the song identity and validate that the candidate can be opened and played. A different path, provider, filename or fingerprint is acceptable. Explain temporary access and offer the same durable options as first import.
- On success, stop old playback and refresh duration, waveform and playback availability. Keep lyrics, translations, occurrences, notes, ratings, review history, annotations and saved clips. Retain absolute clip times even if the new recording is shorter. Explain unavailable ranges individually. Restoring the original recording makes those ranges playable again.
- If access is lost, disable only actions requiring that audio. Keep reading, lookup, review, notes, clip management and relinking available. An unreadable candidate or cancelled picker leaves the previous association intact.

### Replace lyrics

- Keep the recording selected and use the same original/translation preview as first import. Before confirmation, compare the proposed lines with the current originals and show counts and examples of retained, changed, ambiguous and unmatched contexts. Include affected notes, timed text and clips in the impact preview.
- Preserve reliable links to unchanged originals, including translation-only updates. Repeated or reordered lines require disambiguation. Never attach annotations by line number alone. Let the learner inspect the old and proposed contexts side by side and cancel without writing.
- Keep the song identity, lexeme history and saved clip intervals. Do not silently discard or reassign unresolved work. Until a safe match is available, keep the prior context recoverable or block the affected replacement with an explanation. Apply confirmed changes together and retain the previous library on failure.

## Testing Decisions

- Follow the existing audio import, LRC preview and import state flow tests from selection through reopening the song. Judge the result by what is readable, playable and visible in review.
- Select audio in MT Manager and lyrics in the system picker, then reverse the choices. Test a restart, revoked access, cancellation, insufficient space and reselection. Verify actual MT availability and grants on a device.
- Preview single-space, same-time and untimed translations alongside a bilingual duet. Correct one suggestion and save. Check the line count, playable ranges, visibility toggle and extracted lexemes.
- Save two practice clips, rate a lexeme and add a note. Revoke audio access and reopen the song. Read, review and edit the note. Try an unreadable file, a shorter playable recording from another provider and then the original. Verify one song, unchanged clips and history, and restored playback after restart.
- Replace only translations, then try revised lyrics containing an inserted verse, two identical choruses and a deleted annotated line. Inspect affected links before saving. Verify that ambiguous work never moves silently, the recording stays selected and cancelling or interrupting the write preserves the prior song.

## Out of Scope

Automatic translation, broad storage access, a built-in file browser, automatic playback of individual occurrences and additional subtitle formats.

## Further Notes

Reuse V1.1 practice clip and audio relinking behavior. V1.3 reuses file selection and the confirmed original text for vocabulary. V1.4 uses the preserved occurrence positions for sung playback. V1.5 extends the same preview and replacement flow to additional formats.

Open design question for the replacement preview — how should learners resolve a large set of ambiguous matches and retrieve unlinked annotations? Validate the interaction with repeated choruses before committing to a bulk action.
