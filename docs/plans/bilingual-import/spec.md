# V1.2 · File selection and bilingual lyric import

Draft for discussion

## Problem Statement

A learner keeps recordings and lyrics in a preferred file manager such as MT Manager. Files can be hard to select, and a temporary audio grant may expire after import. A translation written beside or below a lyric line can also become part of the sung text, distort language detection or create a second line with unusable timing.

## Solution

Offer the system picker and compatible file managers for each selection. Show how audio will remain available. Preview original lyrics and translations side by side before language confirmation, then let the learner show or hide translations while studying.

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

## Implementation Decisions

- Retain Android's Open Document flow. Add an Other apps chooser using Get Content for openable files. Offer installed handlers through Android and keep the system fallback available during import and relinking.
- Accept relevant MIME types and validate the selected content. Read lyrics while access is available. Verify durable audio access or offer a private copy or reselection. Clean up abandoned copies.
- Account for different providers returning different identifiers for the same recording. Avoid using a generated copy destination as evidence of a new song.
- Preserve original rows, whitespace and inline marker positions before cleanup. Support tabs, repeated spaces, a chosen separator and suggested single-space splits. For “Hold me close 抱紧我”, suggest a boundary after “close”. Keep ambiguous lines intact unless confirmed.
- Pair translations before deriving line ends and validating timestamps. Offer file-wide choices and individual corrections. Preserve the original text separately for line identity, grammar matching and lexeme extraction.
- Save the confirmed result atomically. Keep existing songs unchanged unless the learner requests reprocessing.

## Testing Decisions

- Follow the existing audio import, LRC preview and import state flow tests from selection through reopening the song. Judge the result by what is readable, playable and visible in review.
- Select audio in MT Manager and lyrics in the system picker, then reverse the choices. Test a restart, revoked access, cancellation, insufficient space and reselection. Verify actual MT availability and grants on a device.
- Preview single-space, same-time and untimed translations alongside a bilingual duet. Correct one suggestion and save. Check the line count, playable ranges, visibility toggle and extracted lexemes.

## Out of Scope

Automatic translation, broad storage access, a built-in file browser, automatic playback of individual occurrences and additional subtitle formats.

## Further Notes

This can proceed alongside V1.1. V1.3 uses the preserved text positions. V1.4 reuses file selection, and V1.5 extends the import preview.
