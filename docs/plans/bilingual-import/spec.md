# V1.2 · File selection, bilingual lyrics and lyric versions

## Problem Statement

I keep my recordings and lyrics in folders I manage myself. I want to choose them with familiar tools, including MT Manager, even when the two files come from different apps. When access expires or I move a recording, I still need my lyrics, notes, reviews and saved practice clips.

My LRC files use different conventions for translations. A translated phrase can become a Lexeme in my review queue or create a second line with unusable timing. I sometimes find a better translation or more precise timing after studying a Song. I want to try it and switch back without matching repeated choruses by hand or losing the work I did on the first version.

## Solution

Import one recording and one LRC. Keep the recording where I put it. Let me choose a single rule for the whole file, check the resulting original Lyric lines and translations in the existing preview, then confirm the language. While studying, I can show or hide translations for the Song or reveal one line.

Use **更换音频** to reconnect or change the recording. Use **歌词管理** in Song details to add, switch, rename, reparse or delete lyric versions. Each import keeps its own lines, Occurrences and annotations. Returning to a version restores its context immediately. My Lexeme knowledge follows me across versions and Songs. My clips keep their original times and text.

## User Stories

1. As a learner, I want to select one recording and one LRC separately, so that I can combine files from different folders and apps.
2. As a learner, I want to use Android's system picker, so that my existing workflow still works.
3. As a learner, I want to choose a compatible file manager such as MT Manager, so that I can use its bookmarks.
4. As a learner, I want the app to remember the picker route separately for audio and lyrics, so that repeated imports take fewer taps.
5. As a learner, I want a way back to the system picker, so that a missing file manager never blocks me.
6. As a learner, I want to back out of a picker without losing my draft, so that I can retry one step.
7. As a learner, I want a valid LRC accepted even with a generic file type, so that imperfect provider labels do not block import.
8. As a learner, I want an actionable explanation for an unreadable or invalid selection, so that I know which file to fix.
9. As a learner, I want audio to stay in its original location, so that I manage storage in one place.
10. As a learner, I want the app to retain read access when available, so that I can play the Song after restarting.
11. As a learner, I want to accept temporarily readable audio with a small warning, so that I can study immediately.
12. As a learner, I want to recognize the same recording and lyrics across providers, so that I can open the existing Song.
13. As a learner, I want a choice when a known recording has different lyrics, so that I can add a version or deliberately create a separate Song.
14. As a learner, I want different recordings of the same title to remain distinct, so that a cover or live performance keeps its own timing.
15. As a learner, I want to preview the LRC before confirming language, so that I can see what will be studied.
16. As a learner, I want to keep a mixed-language original intact, so that sung words survive import.
17. As a learner, I want to choose a tab, repeated spaces or a custom separator, so that I can process a consistent file in one step.
18. As a learner, I want a single-space language boundary option, so that English word spaces can stay in the original.
19. As a learner, I want same-time translations paired with their originals, so that each pair plays as one line.
20. As a learner, I want a translation immediately below an original to work without its own timestamp, so that I can use the LRC I already have.
21. As a learner, I want unmatched timed lines to remain whole, so that partial translations are usable.
22. As a learner, I want line counts, translation counts and source line errors, so that I can inspect a rule and fix the file externally if needed.
23. As a learner, I want the last successfully used rule remembered, so that similar files need less setup.
24. As a learner, I want language detection, grammar matching and Lexeme extraction to use the sung original, so that a translation cannot create study material.
25. As a learner, I want reliable inline timing to stay attached to the correct text span, so that I can practice a specific repeated word.
26. As a learner, I want smaller translations below the originals, so that I can distinguish them at a glance.
27. As a learner, I want each Song to remember translation visibility, so that my listening preference survives reopening.
28. As a learner, I want to hide or reveal one translation, so that I can check one phrase without changing the entire Song.
29. As a learner, I want the recall prompt to stay free of translation clues, so that I can judge my memory fairly.
30. As a learner, I want to manage lyric versions from Song details, so that the reading area stays uncluttered.
31. As a learner, I want new lyrics to become active after import, so that I can start using them immediately.
32. As a learner, I want to keep an older version even when only the translation changes, so that I can return to it.
33. As a learner, I want to recognize versions by filename, date, language and line information, so that I can choose the right one.
34. As a learner, I want to rename a version, so that two similarly named files are easy to distinguish.
35. As a learner, I want a reminder about identical versions, so that I can reuse one already saved.
36. As a learner, I want to reparse saved source text into another version, so that I can correct a rule without damaging the current one.
37. As a learner, I want to reselect a legacy LRC when its original source is incomplete, so that missing text is never invented.
38. As a learner, I want to confirm language for each version, so that a revised original can have different language coverage.
39. As a learner, I want the active version to control reading, search and review contexts, so that a chorus does not appear once per stored version.
40. As a learner, I want a previous version's grammar and timed annotations restored when I switch back, so that repeated lines never inherit another version's work.
41. As a learner, I want to keep my Lexeme notes, ratings and schedule, so that changing lyrics never resets progress.
42. As a learner, I want to keep reviewing a Lexeme even without a current context, so that a change of lyrics cannot silently remove it from study.
43. As a learner, I want whole-song playback to continue when I switch lyrics, so that I can compare versions at the same instant.
44. As a learner, I want a line preview or practice session to stop on a switch, so that I cannot accidentally keep practicing stale timing.
45. As a learner, I want to confirm deletion of an inactive version, so that I understand which annotations will go away.
46. As a learner, I want my current and last remaining version protected, so that the Song always opens with lyrics.
47. As a learner, I want all saved clips available across versions, so that I can replay them with their original text even after a version is deleted.
48. As a learner, I want to change a working or missing recording without selecting lyrics again, so that my Song stays intact.
49. As a learner, I want to know when a shorter recording puts lines or clips out of range, so that I can decide whether to proceed.
50. As a learner, I want a restored recording to make the original ranges playable again, so that I never have to recreate them.
51. As a learner, I want playback controls disabled with an explanation when access fails, so that I can continue reading, looking up Lexemes, editing notes, reviewing and managing clips.
52. As a learner, I want cancellation or failure to leave my saved Song usable, so that I can retry safely.
53. As a learner, I want existing Songs upgraded without automatic splitting, so that my study records keep their original meaning.
54. As a learner, I want a complete backup of all lyric versions, their annotations and my practice clips, so that switching devices preserves my choices.

## Implementation Decisions

### Selection and recording access

- Keep the single-Song operation separate from picker callbacks. First import requires both files. Adding lyrics requires only an existing Song and its new LRC or saved source. Relinking requires only a Song and new recording. Future batch selection can submit a series of single-Song drafts.
- Offer Open Document and an openable Get Content chooser for each relevant selection. Use the platform's installed handlers. Store the last successful system or other-app route separately for each file kind. Keep both routes accessible, default to system, and fall back if a handler disappears.
- Validate stream content even for generic MIME types. Read the LRC while access lasts. Probe that audio opens and is playable. Verify a persisted grant where possible. Accept readable temporary access for first import and relinking. Show “仅临时可读，失效后可重新关联” near the filename without blocking progress. Ordinary import and relinking never copy audio.
- Stage a candidate separately. Closing a picker or rejecting its result preserves the previous selection and preview. Explicit cancellation discards the draft. Ignore results from superseded attempts. No external source file is modified.
- Screen for possible duplicates using metadata such as byte size and duration. Verify plausible matches with streamed byte digests as needed. Allow different URIs and filenames. Missing evidence never justifies merging. Same recording and same lyrics lead to the existing Song. For the same recording with different lyrics offer opening the Song, adding a version, saving independently or cancelling. Distinct encodings and performances may coexist. A deliberate relink never requires a matching fingerprint.

### One file-wide rule

- Integrate the rule selector, preview, counts and language confirmation into the existing import flow. First use defaults to **不拆分**. Remember the rule and any literal separator only after a successful lyric save. A change rebuilds the preview from the preserved source and invalidates stale language confirmation.
- Preserve original rows, spacing, source line numbers, timestamps, offsets and inline marker positions before text cleanup. Keep one original and at most one translation per timed Lyric line. Original always comes first. There is one rule per version.

| Rule | Behavior |
| --- | --- |
| No split | Keep each timed original intact. |
| Tab | Split at the first tab boundary with text on both sides. |
| Repeated spaces | Use the first run of at least two ordinary spaces with text on both sides. |
| Custom | Use a nonempty literal separator. Treat punctuation literally. |
| Single space at a language boundary | Only when selected, use a single clear script boundary. “Hold me close 抱紧我” splits after “close”. Preserve internal English spaces and ambiguous lines. |
| Same timestamp | Pair the first timed text and the second text at the same start, in source order. |
| Adjacent untimed line | Pair one untimed text row immediately following a timed original. |

- Keep an unmatched timed original whole. Report an unpaired untimed line with its source number. Unsupported extra translations require external cleanup. No singer detection, individual overrides or rule combinations. Equal starts outside the selected pairing rule remain separate originals. Derive their ends from the next strictly later start, preserving explicit ends and existing invalid-timing diagnostics.
- Pair first, derive and validate timing second, then detect languages from originals and ask for confirmation. Preserve per-line language and UTF-16 offsets. Exclude translation text from line keys, grammar, timed words and Lexeme extraction. Preserve repeated timestamps, metadata and offsets supported by the existing LRC reader.

### Reading, versions and learning records

- Present translations as smaller secondary text under the original. Start with translations visible. Persist the Song-wide preference. Tapping a visible translation hides just that line and leaves **查看译文**. In hidden mode use a compact **译** affordance on translated lines. Single-line exceptions reset on a global toggle, version change or leaving the Song. A translation occupies no playback interval. Keep recall free of clues.
- Keep version switching inside Song details under **⋮ → 歌词管理**. No version control or label in the reader, title bar or library list. The library can link into management through its overflow menu. Show the active choice, filename-based editable name, import date, language, line count, translation coverage and usable word timing in management.
- Import and **重新解析** share preview and language confirmation. Every accepted change creates and activates an independent version, including a translation-only edit. Reparse from complete stored source or request the LRC again. No impact report, comparison wizard, cross-version reassignment or version cap. For an exact duplicate, offer the stored version without writing a copy.
- Switching the active version preserves whole-song playback position and repositions highlighting. Stop stale previews, practice and pending auditions. Refresh the Song's language, lines, Occurrences, grammar and search results. Inactive versions remain available in management and backup.
- Keep a Lexeme and its learner data shared across Songs and versions. Review only current contexts across Songs. Continue scheduling a Lexeme with no active context and show the existing empty-context state after reveal. Keep grammar packs, hidden hints, line timing and Occurrences specific to their version.
- Allow deletion only for an inactive version, after a short confirmation about its lines and annotations. Retain shared learning records and Song-level clips with their saved interval, name and original context. A clip from an older or deleted version cannot supply word timing to another version.
- The storage contract uses an explicit active version per Song, immutable version contents, stable external identities and atomic writes. Upgrade existing Songs to one active legacy version without reparsing or changing keys. Include all versions, the active choice, visibility, annotations, source and clips in full backups. Continue reading older backups.

### Changing or losing audio

- Offer **更换音频** in Song details and the library menu, plus direct recovery for unavailable audio. An ordinary validated relink finishes without an extra dialog. If ranges would become unavailable, show old and new duration and affected counts before committing. Warn about possible sync differences without applying a time shift.
- On success stop old playback, refresh duration, waveform and per-range availability, and keep every version and absolute clip interval intact. Show an explanation for each unavailable range. Restoring a longer recording restores playable ranges without another lyric import.
- Recheck real access on reopening and handle playback failures. Only actions requiring the unavailable recording are disabled. Preserve reading, lookup, notes, review, clip management, version management and relinking.

### Storyboard for Android implementation

Open the [interactive storyboard](STORYBOARD.html) locally in a browser. It starts at S1. Select S3 for the reading layout. Each of the 54 A frames has an action and an expected result. Use **分镜链接** to reference a preset, for example `?scene=S4&frame=2&variant=A` for the version list. A link resets the demo to that frame and does not capture edits.

**Implement A only.** Match the phone's hierarchy, Chinese labels, action placement, disabled states and transitions. Use **实现约束** and **Android 尺寸与交互规范** alongside the existing Compose theme. Check each affected frame in both themes and at 320 dp with 1.3× font scaling. Keep the original above the translation and version switching under **歌曲详情 → ⋮ → 歌词管理**. In S1 and S2, B compares a paired form and C explores a future batch queue. In S3, B and C compare reading layouts. Exclude the desktop controls, device frame, mock file providers and sample data from the app.

#### Guided single-Song import (S1 and S2, A)

Open **导入歌曲** from the library as a full-screen flow within Song Learning. Keep one draft across the three steps. Keep library rows, language pack management and the bottom destination bar outside the flow. Pin the back action, labeled progress and bottom action above system insets. Only the middle content scrolls. Reduce decorative artwork before reducing touch targets or hiding instructions.

| Step | Visible content | Primary action and transition |
| --- | --- | --- |
| 1 · 音频 | Accepted formats, audio stays in place, current picker route | **选择音频** launches the picker. After successful validation advance directly to step 2. |
| 2 · 歌词 | Selected audio, duration, **更换**, temporary grant warning when needed, LRC requirement | **选择 LRC 歌词** reads the candidate. On success advance directly to step 3. Show recoverable rule errors there. |
| 3 · 核对 | Both filenames, **换歌词**, a file-wide rule, counts and one continuous preview | Keep **原文语言** and the main button visible even at the end of the preview. The language row opens a sheet for language and mixed status. **确认语言** changes the button to **确认导入**. Only the latter initiates the duplicate check and save. |

- The arrow beside the file action changes the provider for that file kind. While validating, show progress in place and prevent repeat launches. A cancelled picker, unreadable file or stale result cannot replace the last valid draft or advance the step.
- Back dismisses the open sheet or returns one step with selections intact. Offer **继续选择歌词** and **继续核对** when revisiting completed steps. A replacement must revalidate affected data before saving. Close or Back from the first step asks before discarding a nonempty draft. An empty draft exits immediately.
- If detection is inconclusive, show **选择原文语言** with a reason. A required separator or parsing error replaces the save action with the relevant recovery action. Rule changes recompute counts and invalidate language confirmation. Add-version and reparse start with lyrics or review. Relinking remains audio-only.
- Verify that both file pickers can be reached without scrolling and that confirmation remains visible during preview scrolling. Verify Back, cancelled replacement, explicit discard, manual language selection and returning to the same draft after a failed save.

#### Future batch direction (C, design only)

Keep single import as the direct default. A future separate multi-select entry can build one draft per recording. Suggest unique filename matches for review, leave missing or ambiguous matches unresolved, and reuse the single-Song rule, language, permission and duplicate checks. Show the selected language and rule for each ready item before explicit group confirmation. Submit each independently. Retain pending items and retry failures without resubmitting successful Songs. The four-item demo simulates this queue. V1.2 adds no batch entry, queue storage or batch writes.

#### Scene coverage

The demo runs in memory. Use the product rules above and the [database guide](database.md) for persistence, permissions, migration and failure handling. Report the scene and frame numbers checked when handing off an implementation.

| Scene | Required states and transitions |
| --- | --- |
| S1 · Selection | Separate audio and LRC routes, remembered choice, fallback, temporary warning, rejected file, back versus discard. |
| S2 · Preview | Rule selector, custom input, live original and translation counts, errors, language reconfirmation, duplicate choices. |
| S3 · Reading | Originals and translations, single hide and reveal, global hide and reveal, no version badge, no recall hints. |
| S4 · Management | Song overflow, active list item, add, rename, reparse, missing source, reuse duplicate, switch, protected and deletable rows. |
| S5 · Audio | Unavailable recording, accessible study actions, direct relink, normal success, shorter recording warning, individual unavailable ranges and recovery. |
| S6 · Continuity | Preserved clip context, review without an active example, cancelled or failed writes, restored library with multiple versions. |

## Testing Decisions

Use the existing import → Song details → review flow as the primary acceptance boundary. Check what the learner can read, hear, change and recover after reopening. Use a populated Room database for migration, integrity, rollback and backup round trips. Prefer real repositories and existing picker and playback substitutes at the app boundary. Avoid assertions about internal component structure.

1. Extend AudioImportUiTest and ImportStateFlowTest. Mix the two picker routes in both directions. Cancel each, retry a bad selection, deliver a late result and restart. Verify actual MT availability, grants, revocation and audible playback on a device. Confirm that normal import creates no audio copy.
2. Extend LrcImportUiTest, LrcParserTest and LyricLineImportMapperTest with all seven rules, mixed scripts, missing translations, repeated choruses, equal starts, offsets, repeated words and a supplementary character. Assert counts, ranges, original-only learning data and source-based reparse.
3. Exercise duplicate import across two providers, uncertain metadata, different recordings and the same recording with different lyrics. Confirm that duplicate handling never silently merges or overwrites saved work.
4. Extend TrackDetailPlaybackUiTest, TrackDetailLexemeUiTest and ReviewDetailContextsUiTest. Add versions A and B with identical line keys and different translations and grammar. Switch mid-song and mid-practice. Verify visibility, highlighting, search, review and no cross-version annotation leakage. Restore A and check its original records.
5. Save two clips, rate a Lexeme, hide a grammar hint and write a note. Delete an inactive version. Verify the protected current version, retained clips and notes, unaffected review schedule and no stale timed links. Reject a deletion if its target became active during confirmation.
6. Revoke audio access, edit a note, attempt an unreadable replacement, cancel a shorter recording, accept it, then restore the original. Check duration, refreshed waveform, unchanged intervals and playback after restart.
7. Follow LineKeyMigrationTest, GrammarPackMigrationTest, PracticeClipMigrationTest, ImportInterruptionDaoTest and MigrationImportDeviceContractTest. Upgrade populated libraries with and without clips. Inject failures midway through writes and verify old state after reopening. Restore legacy and multi-version packages into fresh and populated libraries. Check identities, version isolation, annotations, clips and history.

## Out of Scope

Batch import UI, audio-only or lyric-only initial Songs, managed audio copies during selection, broad storage access, a built-in browser, automatic translation, singer recognition, multiple translations per line, reversed ordering, combining rules, per-line editing, automatic sync correction, automatic occurrence playback, additional subtitle formats, cross-version matching and an undo stack.

## Further Notes

The standalone prototype is archived on local branch `codex/prototype-bilingual-import` at `44001f1`. If the HTML is absent, retrieve only the prototype with `git restore --source=44001f1 -- docs/plans/bilingual-import/STORYBOARD.html` from the repository root. Use the specification and database guide from the feature branch.

The listening-practice schema supplies saved clips and external timing annotations. The companion database implementation guide defines the upgrade sequence and portable identities. Future vocabulary import can reuse selection and confirmed originals. Sung playback can use preserved Occurrence positions. Future format adapters can create versions through the same confirmation flow.
