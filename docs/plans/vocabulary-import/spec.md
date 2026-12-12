# V1.4 · Reference dictionaries and personal study lists

Draft for discussion

## Problem Statement

A learner encounters missing meanings, IPA or kana readings in a song. They may also have a personal list of lexemes to review. Importing every dictionary entry into the review queue would overwhelm it. A study list, on the other hand, needs to work even before a learner encounters those lexemes in a song.

## Solution

Offer two import choices with a shared file preview. A reference dictionary supplies information when looking up lexemes. A personal study list adds selected lexemes to review. Show exactly what will change before saving.

## User Stories

1. As a learner, I want to choose a reference dictionary or study list, so that I control what enters review.
2. As a learner, I want to import CSV and TSV through my preferred picker, so that I can reuse files from other tools.
3. As a learner, I want to preview rows and change the delimiter, so that I can spot misread columns.
4. As a learner, I want to map columns and choose a default language, so that I can use my existing layout.
5. As a learner, I want row-specific errors, so that I can fix invalid entries before saving.
6. As a learner, I want counts of additions, matches, conflicts and skipped rows, so that I can check the impact.
7. As a learner, I want to cancel before saving, so that I can experiment with column mapping safely.
8. As a learner, I want dictionary data to fill gaps on existing cards, so that I can improve songs already in my library.
9. As a learner, I want to see where a reading or meaning came from, so that I can assess conflicting entries.
10. As a learner, I want my corrections and notes preserved, so that importing another source keeps my own work intact.
11. As a learner, I want to remove a dictionary, so that I can replace a poor source without losing progress.
12. As a learner, I want imported study lexemes to appear in search and review, so that I can practice them before finding a song.
13. As a learner, I want a later song occurrence linked to an existing study lexeme, so that its review history continues.
14. As a learner, I want repeated imports to avoid duplicate cards, so that I can update a list over time.
15. As a learner, I want to keep separate languages distinct, so that similar spellings do not merge unrelated lexemes.
16. As a learner, I want a failed import to leave my current library usable, so that I can correct the file and retry.

## Implementation Decisions

- Reuse local file selection and preview before applying changes. Start with UTF-8 CSV and TSV. Support quoted fields, headings, language, headword, meaning, kana reading, IPA, part of speech and tags where applicable.
- Keep reference entries separate from reviewable lexemes. Track the source and version. Prefer learner corrections and fill missing fields by default. Preview conflicting values before replacing anything.
- Preserve imported readings and meanings across song re-extraction. Removing a dictionary withdraws its contributions while retaining learner data.
- Match study entries by language and normalized headword using existing language rules. Reuse lexeme identity, review history, tags and occurrences. Show a clear empty context for a lexeme without a song.
- Apply the confirmed changes together. Report rejected rows and keep the previous library intact if saving fails.

## Testing Decisions

- Follow the existing import preview, search, review queue and user content restore tests. Verify visible results before and after confirming, reopening and repeating an import.
- Add a dictionary with a missing reading and a conflicting gloss. Verify that the reading appears, the correction survives and the review count stays fixed. Reopen the song and then remove the dictionary.
- Import a study list twice, find a lexeme without a song, rate it and later import a matching song. Expect one review card with its rating and a real occurrence.
- Try malformed rows, quoted commas, mixed languages, cancellation and an interrupted save. Verify the summary and unchanged prior data.

## Out of Scope

Bundled third-party dictionaries, arbitrary binary dictionary formats, an entire new Japanese tokenizer, new review scheduling algorithms and full Anki collection import.

## Further Notes

Start with reference lookup and then add study-list behavior. V1.3 can use verified readings as they become available. Recognizing unfamiliar Japanese words during segmentation is a separate follow-up from enriching known lexemes.
