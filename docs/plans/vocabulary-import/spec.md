# V1.3 · Vocabulary management and personalized learning

Draft for discussion

## Problem Statement

A learner encounters missing meanings, IPA or kana readings in a song. They may also have a personal list of lexemes to review. Importing every dictionary entry into the review queue would overwhelm it. A study list, on the other hand, needs to work even before a learner encounters those lexemes in a song.

The same learner may want advanced English vocabulary and elementary Japanese vocabulary. An exam list can overlap another list, and a simple word in a particular song may still deserve practice. Changing learning goals should preserve earlier progress.

## Solution

Offer a shared preview for reference dictionaries, group membership lists and personal study lists. Dictionaries supply lookup data. Groups filter the lexemes a learner encounters. A personal list explicitly adds selected lexemes for study, even without songs. Show exactly what will change before saving.

Let the learner choose groups separately for each language, then make exceptions from any song. Apply the same choices to study highlights, review selection, progress counts and optional external annotation targets. Keep the complete lyrics and lookup available throughout.

## User Stories

1. As a learner, I want to distinguish lookup data, group membership and personal study entries, so that I control what enters review.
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
17. As a learner, I want to enable IELTS for English and N5 and N4 for Japanese independently, so that each language matches my level.
18. As a learner, I want a lexeme shared by several groups to have one card and one history, so that switching goals never makes me start again.
19. As a learner, I want to mark an out-of-group word directly in a lyric, so that the next study session includes it.
20. As a learner, I want to mark a lexeme as mastered or ignored and later restore the default, so that I can change my mind without losing notes or ratings.
21. As a learner, I want to see why a word is highlighted or skipped and how many unique words I can study in a song, so that I can check my filters.
22. As a learner, I want to request annotation of just my learning targets, so that I can limit the external prompt without manually entering every word.
23. As a learner, I want to preview newly recognized Japanese words in an existing song, so that a better dictionary can improve my library without disturbing saved practice.

## Implementation Decisions

### V1.3.1 · Shared vocabulary, sources and groups

- Reuse local file selection and preview before applying changes. Start with UTF-8 CSV and TSV. Support quoted fields, headings, language, headword, meaning, kana reading, IPA, part of speech and tags where applicable.
- Keep reference entries separate from reviewable lexemes. Track the source and version. Prefer learner corrections and fill missing fields by default. Preview conflicting values before replacing anything.
- Preserve imported readings and meanings across song re-extraction. Removing a dictionary withdraws its contributions while retaining learner data.
- Match study entries by language and normalized headword using existing language rules. Reuse lexeme identity, review history, tags and occurrences. Show a clear empty context for a lexeme without a song.
- Apply the confirmed changes together. Report rejected rows and keep the previous library intact if saving fails.
- A lexeme can belong to several named groups in its own language. Offer exam labels such as CET-4, CET-6, IELTS, TOEFL and JLPT N5 through N1, plus custom groups. Let the learner map a group column or choose a destination group for the file. Show the source, matched entries and membership changes before confirming. Exam membership comes from supplied data.
- A group file can contain just headwords. Keep unmatched memberships available for future songs. Importing or enabling a group alone never creates thousands of review cards. A learner can explicitly select personal study entries for **强制学习**. Preview any existing personal choices before replacing them.
- Merge overlapping memberships by language and normalized headword. Keep one set of user edits, notes, ratings and review history across songs and groups. Removing a source withdraws only its contributions. Retain other memberships, explicit choices and learning records.

### V1.3.2 · Per-language learning scope and personal choices

For each language, start existing libraries in **全部词条** to preserve their current workflow. In **选定分组**, combine enabled groups by union. Show the matching count before applying. An empty selection must be explicit and explained. Keep an easy way back to all lexemes. Never infer one exam's membership from another exam's name.

Offer a single reversible choice per lexeme from the lyric and lexeme cards. A choice follows the lexeme across songs. Show its reason alongside group membership and let the learner return to **跟随分组**.

| Choice | Effect on subsequent study sessions |
| --- | --- |
| 跟随分组 | Apply the current language scope to encountered and explicitly imported study lexemes. |
| 强制学习 | Include the lexeme even outside the active groups. Keep the normal due date for a previously rated card. |
| 已掌握 | Skip introduction as a new word. Preserve existing scheduled reviews within scope and keep prior ratings. |
| 忽略 | Suppress automatic study recommendations and queue entries. Keep lookup, manual practice and history accessible. |

Refresh highlights and counts after a change. Apply queue changes when building the next session. Preserve the current question, pending judgment and scheduling data. Switching groups, removing a list, listening and resetting a choice never record a rating or erase a due date.

### V1.3.3 · Songs, external annotation and re-extraction

- Keep every lyric line visible. Highlight study targets separately from playback highlighting. Count distinct eligible lexemes once per song or language, even when several groups or occurrences match. Explain a zero count and offer to adjust the scope.
- Extend the V1.1 prompt preview with **当前学习范围** and **尚未掌握** alongside all text and manual selection. Use only targets present in this song. The first filter respects group membership and personal exceptions. The second further excludes mastered lexemes. Show matched passages before copying, preserve sung forms and repeated positions, and explain an empty match without silently exporting everything.
- Keep the existing two copy actions. Only the explicit lyrics option includes the complete numbered original. Never include group names, ratings, notes, local paths or recordings. Generation stays offline and leaves clip data and the annotation import contract unchanged.
- Separate filling missing dictionary data from recognizing new occurrences. Offer a deliberate re-extraction preview for selected existing songs using confirmed original lyrics and updated language data. Show additions, changed spans, ambiguous matches and affected links. Reuse reliable identities and protect previous notes, ratings, practice clips and annotations. Do not bind ambiguous text automatically. Allow cancellation and roll back failed updates.

## Testing Decisions

- Follow the existing import preview, search, review queue and user content restore tests. Verify visible results before and after confirming, reopening and repeating an import.
- Add a dictionary with a missing reading and a conflicting gloss. Verify that the reading appears, the correction survives and the review count stays fixed. Reopen the song and then remove the dictionary.
- Import a study list twice, find a lexeme without a song, rate it and later import a matching song. Expect one review card with its rating and a real occurrence.
- Try malformed rows, quoted commas, mixed languages, cancellation and an interrupted save. Verify the summary and unchanged prior data.
- Import overlapping CET-6 and IELTS memberships plus a Japanese N5 list. Verify no queue growth on membership import. Enable both English groups, switch to IELTS alone and back, then restart. Verify one card per shared lexeme, unchanged due dates and independent Japanese choices.
- Force an out-of-group lyric word, revisit it in another song and start a new session. Try mastered, ignored and follow-group choices. Check explanations, highlights, distinct counts, lookup, previously scheduled reviews and the current unanswered card.
- Preview all, scoped, unmastered and manual targets on a song with repeated words and an inflected form. Check empty results and both clipboard variants. Verify that only the explicit full-lyrics action includes complete lines and that study metadata stays private.
- Import a Japanese entry that reveals a previously skipped word. Compare a lookup-only update with cancelled and confirmed re-extraction. Verify the new occurrence after restart, original text and playback positions, existing study history, notes and clips. Repeat to check for duplicates.

## Out of Scope

Bundled third-party dictionaries or proprietary exam lists, arbitrary binary dictionary formats, replacing the entire Japanese tokenizer, new review scheduling algorithms, direct LLM calls and full Anki collection import.

## Further Notes

Use V1.2 file selection and confirmed original text. Extend the V1.1 external annotation target picker without changing its timing format. Supply verified readings and their provenance to V1.4 pronunciation. V1.5 importers can reuse the same selection rules for each confirmed original.
