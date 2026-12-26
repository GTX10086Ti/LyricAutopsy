# V1.3 · Vocabulary management and personalized learning

Approved product scope · Android interaction specification

## Problem Statement

I learn through songs and already use a separate vocabulary app. When I type “ha”, I want to find the line where I heard “happy” before I browse words with no song. While listening, I want to tell which words deserve attention, look one up and return to the same passage.

I want IELTS vocabulary in English and elementary vocabulary in Japanese. Lists overlap, some dictionary readings are missing and a familiar word can still be worth practicing. I need to change these choices without flooding my review queue, losing my corrections or disturbing clips I have timed by hand.

## Solution

Let me import a local file for lookup, group membership or both. Preview the changes before saving. When I open a Song, mark the words in my Learning scope that I have yet to master. Let me tap any recognized word in the current line, hear its other examples and change how I study it across Songs.

Use my choices consistently in the reader, review and external annotation. Let me improve dictionary data immediately and preview any proposed change to existing lyric positions separately. Keep the complete lyrics, my learning history and saved practice available throughout.

## User Stories

### Core learning flow

1. As a learner, I want to distinguish lookup data from group membership, so that I control what enters review.
2. As a learner, I want to import CSV and TSV through my preferred picker, so that I can reuse files from other tools.
3. As a learner, I want to preview rows and change the delimiter, so that I can spot misread columns.
4. As a learner, I want to map columns and choose a default language, so that I can use my existing layout.
5. As a learner, I want row-specific errors, so that I can fix invalid entries before saving.
6. As a learner, I want counts of additions, matches, conflicts and skipped rows, so that I can check the impact.
7. As a learner, I want to cancel before saving, so that I can experiment with column mapping safely.
8. As a learner, I want dictionary data to fill gaps on existing cards, so that I can improve songs already in my library.
9. As a learner, I want to see where a reading or meaning came from, so that I can assess conflicting entries.
10. As a learner, I want my corrections and notes preserved when I update a dictionary, so that I can refresh its contents safely.
11. As a learner, I want to remove a dictionary, so that I can replace a poor source without losing progress.
12. As a learner, I want prefix search to show words with lyric examples first and quieter results for words without songs, so that I can find the song I remember.
13. As a learner, I want a later song occurrence linked to an existing study lexeme, so that its review history continues.
14. As a learner, I want to update a list in place, so that I can use a revised file without managing duplicate sources or cards.
15. As a learner, I want to keep separate languages distinct, so that similar spellings do not merge unrelated lexemes.
16. As a learner, I want a failed import to leave my current library usable, so that I can correct the file and retry.
17. As a learner, I want to enable IELTS for English and N5 and N4 for Japanese independently, so that each language matches my level.
18. As a learner, I want a lexeme shared by several groups to have one card and one history, so that switching goals never makes me start again.
19. As a learner, I want to include an out-of-group lexeme from a song, so that I can study it when it is new or due.
20. As a learner, I want to change my study preference independently of familiarity and visibility, so that I can keep my assessments, notes and ratings.
21. As a learner, I want to see why a word is highlighted or skipped and how many unique words I can study in a song, so that I can check my filters.
22. As a learner, I want to request annotation of just my learning targets, so that I can limit the external prompt without manually entering every word.
23. As a learner, I want to preview newly recognized Japanese words in an existing song, so that a better dictionary can improve my library without disturbing saved practice.
24. As a learner, I want to turn off study markers while listening, so that I can follow playback without changing my study choices.
25. As a learner, I want to back up my study choices and optionally leave out large reference dictionaries, so that I can move my library to another device.
26. As a learner, I want to correct English IPA or Japanese kana and restore the dictionary value later, so that a wrong reading does not follow me across songs.
27. As a learner, I want to look up a word in the current line, so that I can check its meaning without changing how I select a line or practice it.

### Navigation, lookup and study

28. As a learner, I want to open vocabulary management from either main destination, so that I can update a list without changing modes.
29. As a learner, I want to distinguish a Song's full vocabulary from my study targets, so that I can see what my filters leave out.
30. As a learner, I want to see the current and proposed totals before applying a scope, so that I can assess the effect of overlapping groups.
31. As a learner, I want to deliberately select no groups and return to all lexemes later, so that I can temporarily study only my exceptions.
32. As a learner, I want to open a result without a Song and read its dictionary information, so that a lookup never obliges me to review it.
33. As a learner, I want to jump from a lexeme to any of its current lyric examples, so that I can compare how different singers use it.
34. As a learner, I want repeated words in one line to keep their individual positions, so that I can practice the second repetition.
35. As a learner, I want to see alternative senses and readings on one card, so that multiple dictionary rows do not split my learning history.
36. As a learner, I want to mark a word as mastered without losing scheduled reviews, so that my self-assessment and my review record remain independent.
37. As a learner, I want the new and due totals to predict my next single-language or mixed session, so that I can plan how much to review.
38. As a learner, I want my current question and provisional rating preserved when I change scope, so that I can finish the session I started.
39. As a learner, I want recall to stay free of pronunciation and meaning clues, so that I can judge my memory honestly.

### Managing and protecting my library

40. As a learner, I want to import a headword-only group list before finding a matching Song, so that the group works when I encounter the word later.
41. As a learner, I want to create a custom group separately from my personal tags, so that clearing a group leaves my own organization intact.
42. As a learner, I want a partial update to keep absent words and blank fields, so that I can build a dictionary from several files.
43. As a learner, I want to skip invalid rows only after reviewing the errors, so that I know exactly what will be saved.
44. As a learner, I want to clear a group independently of removing a dictionary, so that I can replace an exam list without losing lookup data.
45. As a learner, I want to see which clips would lose a link before I confirm re-extraction, so that I can protect my practice.
46. As a learner, I want an empty annotation selection to stop copying, so that I never accidentally share the entire song.
47. As a learner, I want to choose whether a prompt includes the full original lyrics, so that I control what leaves my device.
48. As a learner, I want a full restore to work without the original import files, so that I can continue managing my dictionary on a new device.
49. As a learner, I want an upgrade to preserve my current lyrics, preferences and review dates, so that I can try the new features on my existing library.

## Implementation Decisions

### Reading the Storyboard

Use **A · 逐句卡片** as the working implementation reference. It keeps the player, the current-line card and the familiar whole-line gesture together. B · 沉浸歌词 and C · 词条并读 are comparison layouts. Ship one reader. Scene numbers match the interactive Storyboard and allow independent review in any order.

| Storyboard area | Scene | Acceptance coverage |
| --- | --- | --- |
| 学歌与查词 | 01 歌曲详情 · 02 学习范围 · 03 词条详情 · 04 全局搜索 | T01–T04, T07 |
| 管理词库 | 05 词库管理 · 06 导入预览 · 07 重新提取 | T05–T09 |
| 学习与数据 | 08 背词队列 · 09 外部标注 · 10 数据与备份 | T02–T03, T10–T12 |

Only the phone interior describes Android UI. Reuse the existing Material theme, type scale, spacing, light and dark palettes, touch targets and system Back behavior. Give icon buttons accessible names and expose selected, disabled and checked states. Keep labels and actions reachable on narrow screens and at larger font sizes. Use text or icons alongside color for state and provenance. Keep confirmation controls reachable while lists scroll.

The Android app uses real library data, file selection, playback, clipboard and persistence. The Storyboard's fixed sample values, abbreviated dialogs and in-memory state illustrate interactions. The rules below govern the full flows, including existing V1.1 and V1.2 behavior omitted from the mockup.

### Shared navigation and ownership

| Starting point | Action | Destination and return |
| --- | --- | --- |
| **学歌** or **背词** home | Search icon or **⋮** | Open global search, or show **词库管理** beside **数据与备份**. Keep the two existing main destinations. |
| Song details | Scope summary, **⋮ → 学习范围**, or the current-line word | Open scope or lexeme detail. Back returns to the originating Song, version and reader tab. Preserve playback state unless the learner explicitly selects another passage. |
| Song details overflow | **外部标注** or **重新提取词条** | Target the displayed Song's active version. Keep existing lyric management, recording and practice actions accessible. |
| Lexeme detail | Select a lyric example | Open the exact active line in the owning Song with playback available. If the version changed, refresh the examples before jumping. |
| Vocabulary management | **学习范围**, **导入文件** or **重新提取词条** | Start in the current language. Return to the updated management view or leave it unchanged on cancellation. |
| Review home or active session | **范围** or scope icon | Return to the originating language summary or the same question and provisional judgment. |

A **Lexeme** is shared across Songs and Lyric versions by language and normalized Headword. Keep one history across groups, senses and readings. A **Lexeme with lyric context** has at least one Occurrence in any Song's active version. Use the confirmed original and its line language. A translation never supplies a match. Preserve each Occurrence's sung form and exact half-open UTF-16 range, even when two appearances share a line.

| Record available | Lookup and search | Learning behavior |
| --- | --- | --- |
| Group membership alone | Retain for future matching. Membership alone supplies no dictionary result. | No card, marker or review. |
| Reference entry alone | Read-only lookup, group badges and **无歌曲**. | No study controls, new card or rating. |
| Encountered Lexeme with no active example | Show available fields, saved learner data and **无歌曲**. | Keep corrections, preferences and normal review eligibility. |
| Encountered Lexeme with active examples | Show one result with distinct Song count and all matching passages. | Same learning record, regardless of Occurrence count. |

### V1.3.1 · Lookup, dictionary and group management

#### 04 · Global search · search

- Preserve clear, empty query, no matches, retry and existing results for Songs, lyrics, notes and tags. Extend vocabulary matching to imported Headword prefixes. Keep existing spelling, reading, surface and meaning matches.
- Combine hits for the same language and Headword. Within vocabulary results put all hits with current lyric context first, then all remaining hits. Preserve default matching and tie-breaking within each set. Song frequency, group membership, source and review status add no ranking. Apply priority before limiting results. Leave the relative order of other result types unchanged.
- Use a headword and meaning row with a music icon and **N 首歌曲** for a contextual match. Give a context-free match a quieter readable style and **无歌曲**. Both open **词条详情**. Returning restores the query and list position. Refresh results when the active version changes.

#### 03 · Lexeme detail · word

1. Show Headword, language, group badges or **暂无分组**, then a pronunciation and meaning card. Show English IPA or Japanese kana with a source for each field. Display **暂无读音** or **暂无释义** for missing data. Preserve alternative senses, associated parts of speech and readings.
2. Resolve each field independently in order **我的纠正 → 内置词典 → 导入词典 → missing**. Keep a contextual meaning specific to its Occurrence. A refresh never promotes an imported value to built-in status.
3. For an existing learning record, the edit icon and **纠正释义与读音** open the same editor. **保存纠正** applies changed fields across Songs. **恢复默认读音** and **恢复默认释义** each remove only the chosen correction and reveal the latest fallback. Dismissing unsaved edits leaves saved values intact. Preserve notes, personal tags and visibility controls.
4. Place **学习偏好** and **熟悉度** in separate controls with the effective reason below each. Changes apply immediately. Explain inclusion by group or force, exclusion by group or ignore, and the effect of mastery on new cards. A dictionary-only result omits editing and learning controls.
5. Show **歌词语境** with Occurrence count, original excerpts, Song names and timestamps. Repeated positions remain distinguishable. If no current example exists, explain that state without fabricating a line. If audio is unavailable, keep lookup readable and explain why playback is disabled.

#### 05 · Vocabulary management · manage

- Use **英语 / 日语** tabs. For each language show the imported dictionary's unique Headword count or **暂无数据**, **导入文件**, **移除** when applicable, the current scope, a group list, **＋ 自定义** and re-extraction access.
- Maintain one Imported dictionary per language alongside the built-in dictionary. Accumulate files directly without source naming, ranking, version selection or matching by filename.
- Offer English CET-4, CET-6, IELTS and TOEFL, and Japanese JLPT N5 through N1. Presets supply names only. Show membership totals including unmatched heads, plus the selected state. Reject empty and duplicate custom names after trimming, collapsing whitespace and comparing case-insensitively within the language. Import categories as groups. A personal tag with the same text remains independent.
- A group action opens a named confirmation for **清空分组**. Clear only that group's memberships and leave its definition available. To replace a whole list, clear it explicitly and then import the replacement. Each is a separate action.
- **移除** names the language and explains the loss of imported lookup data and future recognition. **确认移除** keeps the built-in dictionary, all group memberships and other languages. Both destructive actions preserve existing Occurrences, corrections, notes, tags, practice clips, preferences, ratings and schedules. Dismissal changes nothing.

#### 06 · Import preview · import

| Stage | Visible behavior and commit rule |
| --- | --- |
| Choose | Reuse V1.2 system and alternative picker routes. Show file, UTF-8, and a change-file action. Handle cancellation, lost access and unreadable files without modifying the library. |
| Configure | Allow **参考词典**, **分组词表** or both. Show delimiter, first-row headings, default language, sample rows and editable column mappings. Support CSV and TSV, BOM, quoted separators, escaped quotes and multiline fields. |
| Map | Require Headword. Map language, meaning, part of speech, IPA, kana and group where applicable. Group import needs a group column or a destination. A headword-only list is sufficient for that destination. A missing language uses the default. Route explicit English and Japanese rows independently. |
| Validate | Recalculate after any file, mapping or purpose change. Disable confirmation for no purpose, an unusable mapping or no valid rows. Show source row numbers and reasons for missing heads, unsupported explicit languages or incompatible readings. Do not silently reinterpret an invalid tag. |
| Inspect | Separate valid and erroneous input rows from distinct heads and group changes. Show target groups, additions, matches, updates, retained data and conflicts. Open a row to compare old and proposed values and the effective source. Resolve uncertain identities explicitly or leave them unapplied. |
| Confirm | Require **我确认跳过 N 个错误行** when applicable. Reset that acknowledgment when the plan changes. **取消** discards the preview. **确认导入** saves only the reviewed valid rows, once, across both uses and all languages. |
| Finish | Return to management with an applied summary, skipped rows and zero new review cards from file import. If inputs changed, refresh the preview before saving. A write failure rolls back all changes and offers retry. |

Normalize English spelling and apostrophes without applying lyric inflection rules to dictionary heads. Keep the noun *saw* distinct from the verb *see*. Match Japanese head spellings with width normalization and existing canonical forms. Fold kana for search candidates without treating pronunciation alone as identity. Preserve separate languages even for identical spelling.

For a matched head, update only supplied nonblank imported fields. Keep blank, absent, unmapped and rejected values unchanged. Keep absent heads and union group memberships. Preserve different sense tuples together, deduplicate identical rows and avoid pairing a reading with another meaning when input order changes. Show ambiguous replacements for confirmation. Re-importing unchanged data is a no-op. Only dictionary data contributes to recognition. Group membership can affect eligibility for already encountered words without creating a learning record.

### V1.3.2 · Learning scope, preferences and review

#### 02 · Learning scope · scope

- Open with the relevant language selected. Use **英语 / 日语**, a **本语言可学习词条** card showing saved → proposed counts, **全部词条 / 选定分组**, then group rows and a fixed **取消 / 应用范围 · N 词** action area. Describe the cross-Song effect and next-session timing.
- Start each language in **全部词条** on a fresh install or upgrade. Include encountered Lexemes even without an active example. **选定分组** takes the union of selected memberships in this language. Do not infer exam levels from names. Each group row shows encountered matches and a check or add affordance. The proposed count includes personal exceptions and deduplicates shared heads.
- Permit an explicitly empty selection. Explain **未选择分组，仅保留强制学习的词条** and show the real count, including zero. Offer an easy return to all. Retain previous group selections when temporarily using all.
- Preview without changing other screens. Switching language loads that language's saved settings without committing the previous draft. **取消** or Back discards the draft. Apply only the displayed language's mode and selection together. Refresh stale proposals before committing. Return to the caller and update all affected views immediately except an already started review queue.

#### Study eligibility

Apply Study preference to encountered Lexemes first. **跟随分组** uses the language scope and is the default. **强制学习** includes the Lexeme outside selected groups. **忽略** excludes it from automatic study while retaining lookup, listening and history. Restore **跟随分组** without touching Familiarity, visibility or scheduling. Hidden affects existing list visibility only.

| In-scope Lexeme | New today | Review when due | Eligible for study marker and 尚未掌握 |
| --- | --- | --- | --- |
| Unrated, 未知 or 学习中 | Yes | — | Yes |
| Unrated, 已掌握 | No | — | No |
| Rated, 未知 or 学习中 | No | Yes | Yes |
| Rated, 已掌握 | No | Yes | No |

Out-of-scope Lexemes contribute to none of these columns. **已掌握** is a self-assessment. A rating of **认识** does not set it. Forcing a mastered word into scope never resets mastery. Forcing a scheduled word never advances its due date. Treat a review due exactly at the reference instant as due.

| Surface | Count or selection |
| --- | --- |
| Management group row | All distinct member heads, including heads never encountered. |
| Scope group row | Encountered heads belonging to that group in this language, before individual exceptions. |
| Scope preview and review **范围内** | Distinct encountered Lexemes after scope and exceptions, including mastered and future cards. |
| Song **词条** and scope summary | All distinct Lexemes in the active version, and the in-scope subset respectively. Count by language and Headword across mixed lines. Preserve the separate hidden-list rule. |
| Study markers and annotation | Each eligible Occurrence, including repeats. The display switch changes rendering only. |
| **今日复习** | In-scope new cards eligible for introduction plus due cards. Count each learning record once across Songs. |

#### 08 · Review home and session · review

1. **今日复习** shows a card per language with **范围**, **到期**, **新词**, **范围内** and **开始复习 · N 词**. Disable an empty start with **暂无待复习词条**. The **全部语言混合复习** action shows the combined eligible count and disables at zero.
2. Build the single-language and mixed queues with the same eligibility and reference time used for the corresponding start count. Refresh at session start if time has passed. Preserve existing ordering and scheduler. Never enqueue future cards just because they are in scope.
3. Freeze the session's ordered identities, current question, completed set and provisional judgment across scope edits, lookup and recreation. Keep current-card details readable even if the card leaves the next queue. Apply the updated scope when building the next session.
4. Show the Headword, language and progress on recall. Hide meanings, pronunciation, groups, markers, contexts and notes until reveal. **忘记 / 模糊 / 认识** sets a provisional judgment. Reveal the effective pronunciation, meaning and active contexts, or an explanation if there are none.
5. **改判** changes the pending choice for the same card. Only **下一词** commits its final rating and schedule once. Leaving without advancing does not commit the pending choice. On completion show **本轮结束** and return to refreshed totals. Listening, switching lists and changing preferences never record ratings.

### V1.3.3 · Songs and practice

#### 01 · Song details · song

| Region, top to bottom | Required presentation and interaction |
| --- | --- |
| App bar and player | Back, Song title, search and overflow. Retain recording identity, play/pause, elapsed and total time, seeking and existing audio-access states. |
| Reader controls | **逐句 / 词条 · N** tabs, current scope summary with in-Song count, and **学习标记**. The summary opens scope. Show a reason and adjustment action when zero. Do not hide lyrics. |
| Current-line card | **当前句**, timestamp, **点词查义**, sung original, optional translation, previous line, **精听本句**, next line. Tap any recognized Occurrence to open its Lexeme, even if unmarked. Keep the chosen position for a repeated word. |
| **全部歌词** | Time, original and optional secondary translation per row. Tap the original row, including an underlined word, to select the line. The current-line card follows selection. Preserve playback following, translation toggle, per-line exceptions and listening selection gestures. |
| **词条** tab | Show deduplicated Headwords, effective meaning and a readable status such as **已掌握**, **强制学习**, **忽略**, **范围内** or **范围外**. Open the same detail view. Preserve existing browsing, hidden items and notes. |

Use a theme-colored underline on every in-scope, unmastered Occurrence in the current card and full list. Use ordinary text for other words. Retain the active row's playback background independently, including in light mode. Start markers on and remember the switch across restarts. Toggling it must not change selection, translation, playback, study counts, prompt targets or eligibility. Settings and lookup must not start a new audio session.

#### 09 · External annotation · prompt

Show the Song name, four target modes, a matched preview and both copy actions. Follow the displayed original lines in order and preserve exact sung spelling, case, offsets, repetitions and line numbers.

| Mode | Preview and export target |
| --- | --- |
| **全部原文** | All confirmed original lines under the existing full-text annotation request. |
| **当前学习范围** | Every in-scope Occurrence in the active version, including mastered or future cards. |
| **尚未掌握** | The same set excluding mastered Lexemes, even with markers switched off. |
| **手动选择** | Preserve the existing manual target picker, including selectable unrecognized text and distinct repeated positions. Selection never creates a card. |

Show a count and numbered excerpts with available timings. Distinguish repeated matches on the same line by ordinal. On zero matches explain how to adjust the selection and disable both copy actions. Never widen an empty filter automatically. Invalidate stale targets on version change.

**仅复制提示词** includes the request, any targeted excerpts and the existing timing contract. Only **附完整歌词复制** appends the complete numbered original and permitted Song information. Keep translations, file locations, recordings, ratings, personal notes and group names out of both. Use wording appropriate for English and Japanese. Generate locally and preserve the V1.1 annotation import format. Preview and copy never create or modify a clip.

#### 07 · Lexeme re-extraction · extract

- For a newly created Lyric version, recognize confirmed originals by line language using built-in rules and imported dictionary heads. Complete initial work once per supported language, including successful zero-hit results. An unavailable pack can retry pending work. A restored or upgraded version with no matches is not evidence of pending work.
- Existing Songs receive lookup improvements immediately. Updating or removing a dictionary, startup, opening details and switching versions never silently revise existing boundaries. **重新提取词条** from a Song targets that Song. From management allow selection of existing Songs and identify the active versions to be inspected.
- Preview selected Song count, titles, additions, changed or removed positions, unresolved matches and affected links. Show the original line, timestamp, before and proposed spans, reading and source. If required data is unavailable, explain how to obtain it. A no-change result offers return to the Song without a write.
- Keep unresolved or unavailable passages untouched. Never attach a guessed reading or move a clip to a similar span. **取消** leaves everything unchanged. **确认替换** shows the number of changes. Recheck selected versions, original text, relevant dictionary and linked clips before saving. A stale preview requires refreshed confirmation. Commit the accepted changes together or leave the previous library intact.
- Reuse unchanged Occurrences and reliable existing Lexemes. A changed end offset matters even when the start is identical. Keep previous learner data on its original Lexeme. Preserve the version, lyric text and translation, line timings, grammar, annotations, recording and clip snapshots. Detach only an obsolete live Occurrence link, retaining the clip's text, absolute interval and valid line link. Reopening or repeating the same pass must not duplicate work.

#### 10 · Data, backup and upgrade · backup

Show **包含导入词典** enabled by default on full export. Explain the space-saving option and which data survives it. Keep existing media choices independent. Always preserve the Song and Lyric version data, active selections, practice clips, groups including unmatched members, language scopes, Study preferences, Familiarity, notes, personal tags, corrections and review history.

A full restore works without the source files and permits later dictionary updates or removal. An omitted dictionary must not erase a local dictionary on restore. On a fresh device explain any missing imported data and allow re-import. Preserve the existing preview, conflict reporting, merge, replace and cancellation flows. Repeated restore is idempotent. A single-Song transfer never resets global scope or study choices.

### Data and module responsibilities

- Follow ADR 0001 for independent reference, membership and learning records, and ADR 0002 for explicit changes to existing Occurrences. Use the companion database guide for the proposed Room 14 → 15 migration. Add the seven vocabulary, scope and pending-work tables without rewriting existing learning data. Reuse the correction store for meaning, English IPA and Japanese reading.
- The import module owns preview, validation, incremental application, removal and clearing. The lookup module resolves fields and current contexts for search, Song details and revealed answers. The study module supplies the single eligibility calculation for previews, markers, totals, queues and automatic annotation filters. The recognition module separates first passes from reviewed changes.
- Preserve stable portable Lexeme identities across Songs. File updates reuse an existing identity by language and Headword. Full-package restoration retains existing identity collision checks. Keep the proposed full backup format v3 independent of the Room version. Read v1 and v2 packages with existing defaults and preserve local data absent from older packages.

## Testing Decisions

### Primary acceptance seam

Drive the existing Android app from **学歌** or **背词** through the same controls a learner uses. Exercise real lookup, import, scope, recognition and review behavior together against a populated local library. Reuse existing substitutes for the file picker, playback, time and clipboard where needed. Assert visible text, accessible states, selected passages, clipboard content and records observable after reopening. Avoid assertions on Compose hierarchy, internal helper calls or prototype markup.

Use the existing database upgrade and portable-package round-trip seams for rollback, identity, compatibility and reopen checks that a screen alone cannot prove. The Storyboard supplies reproducible examples. Its in-memory state does not demonstrate durable writes.

### Storyboard acceptance fixture

Start each independent scenario from the reset example unless a sequence says otherwise. Seed the listed Occurrences and learning states explicitly so that tokenizer changes do not accidentally redefine the fixture. Test extraction separately with real language packs.

- **After the Rain** has six original lines and eight encountered English Lexemes. IELTS contains *happy* (new), *harbor* (due), *fade* (scheduled later) and *quiet* (unrated, mastered). CET-4 contains *happy*, *rain*, *light* and *dream*. CET-6 contains *harbor* and *silver*. The remaining encountered words are new. Only IELTS is selected initially. Imported *habit*, *half* and *haven* have no Song.
- **夜の空** has *夜* and *空* new in N5, and *心* due in N4. N5 and N4 are selected. *心臓* belongs to N2 and is initially dictionary-only. The initial mixed queue contains five cards.
- These are demonstration settings. Fresh installations and upgrades start in **全部词条**. Use a fixed reference time and do not advance any review in the count comparisons.

| English selection | Unique in scope | Unique unmastered | New | Due | English queue | Mixed queue | Scoped positions | Unmastered positions |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| IELTS | 4 | 3 | 1 | 1 | 2 | 5 | 8 | 6 |
| IELTS and CET-4 | 7 | 6 | 4 | 1 | 5 | 8 | 14 | 12 |
| No groups or exceptions | 0 | 0 | 0 | 0 | 0 | 3 | 0 | 0 |

### End-to-end scenarios

| ID and scenes | Action | Observable result |
| --- | --- | --- |
| T01 · 01, 03 | Select “Happy in the quiet rain” at 00:08 in the list. Tap *Happy* in the current-line card, return and disable markers. | The row selects the line. Only *Happy* is underlined initially. Lookup shows two Occurrences in one Song. With markers off, lookup still works. The active highlight and translation survive. The switch survives restart. |
| T02 · 02, 08, 09 | Add CET-4 to IELTS. Cancel once, then apply. Repeat with no groups. Restart. | Preview shows 4 → 7. Cancel retains the first table row. Applying each selection gives the corresponding totals above. Japanese counts and existing due dates stay unchanged. |
| T03 · 03, 08 | Force *rain* under IELTS only, ignore *harbor*, restore each preference, then force a future or mastered card. | The new word enters the next queue. Ignored *harbor* stays accessible and its due date survives. Restoring returns to the fixture totals. Force never makes a future card due or a mastered card new. Verify every eligibility row, including a mastered due card, a hidden new card and a card due exactly now. |
| T04 · 04, 03 | Search **ha**, open *happy* and *habit*, then encounter *habit* in another Song. Switch to a version without it. | *happy* and *harbor* precede *half*, *habit* and *haven*. Initially *habit* is read-only. It gains a single learning record and real passage, then returns to the quieter result set while retaining that record. Other search kinds remain usable. |
| T05 · 05, 06, 04 | From either main menu open the English commute CSV example with both uses. Choose a wrong delimiter, restore CSV, then cancel. Repeat and acknowledge the error. | Four valid rows, one error at source row 6 and one target group. Save is blocked until the missing Headword is acknowledged. Cancellation leaves no changes. Confirmation adds *harmony*, preserves the effective *happy* correction or built-in gloss, updates *habit* without clearing IPA and matches *rain*. **通勤词汇** gains four members. Searching **ha** now finds *harmony*. Zero new cards. |
| T06 · 05, 06 | Import 5,000 IELTS members. Preview 300 with 100 new heads. Cancel, apply twice, clear IELTS, then re-import the smaller list. | Counts are 5,000 after cancellation, 5,100 after both applications and 300 after the explicit clear and reload. A same-named personal tag, other groups, dictionary and history survive. |
| T07 · 03, 05, 06 | Correct meaning and IPA, then Japanese kana. Update via renamed files, omit a column, reset one correction, remove one language's dictionary and reopen. | Each field reports its current source. Only the reset correction falls back. Missing values stay intact during partial updates. Removal preserves existing lyric positions, the other language and saved learner data. |
| T08 · 06 | Try quoted commas, embedded line breaks, TSV, mixed languages, identical spellings in two languages, repeated rows, polysemous *bank* and noun *saw*. Change the library after preview or interrupt saving. | One history per language and Headword with distinct senses available. No silent merge into *see*. Invalid rows never contribute memberships. Stale or interrupted writes leave no partial batch. |
| T09 · 07, 01 | Preview **心臓の音** at 00:14. Cancel and restart, then confirm and repeat. Test a version switch during preview and a same-start changed end. | One replacement from *心* to *心臓*, one affected clip. The other *心* remains on line three. After confirmation the Song has four distinct Lexemes and three in scope. The old review belongs to *心*. The clip keeps its text and times. A stale preview cannot write. Repetition produces no further changes. |
| T10 · 08, 02 | Start a mixed session, select **模糊**, change scope, recreate the screen, change the judgment and advance. Repeat while leaving a card unanswered. | Recall has no hints. Session membership, current question and provisional choice survive. Exactly one final judgment is recorded on advance. An unanswered question receives none. The next session respects the new scope. |
| T11 · 09 | Compare the four modes, turn markers off, choose the second *dream* on line four, copy both ways and try an empty scope. | Keep *fading* on line two distinct from *fade* on line six. Manual selection addresses the second repetition. Only explicit full-lyrics copy includes all numbered originals. No private metadata leaks. Empty targeted selection disables copying. |
| T12 · 10 | Upgrade a populated library. Restore full and reduced backups with no original files, then repeat in both merge and replace modes. Include older packages and an interrupted restore. | Existing versions, clips, overrides, review history and group choices survive where present. An omitted dictionary leaves local data intact. A full restore allows later updates. Failed restore leaves the prior library usable. |

### Prior art and device checks

- Follow **TrackDetailPlaybackUiTest**, **TrackDetailLexemeUiTest**, **TrackDetailTranslationUiTest** and **SearchNavigationUiTest** for reader gestures and return navigation. Use **SearchActiveVersionTest** for version visibility.
- Extend the behaviors covered by **ReviewHomeUiTest**, **ReviewQueueTest**, **ReviewDetailContextsUiTest**, **UserContentUiTest** and **ExternalAnnotationPromptTest** for queue parity, provisional ratings, field resets and private clipboard output.
- Reuse **LexemeExtractionVersionTest**, **LibraryLexemeBackfillTest** and **ExternalAnnotationVersionSwitchDeviceTest** for stale versions, unavailable packs, completed zero-hit first passes and preservation of live links.
- Follow **Migration13To14Test**, **MigrationV2RoundTripDeviceTest**, **MigrationV1RestoreDeviceTest** and **MigrationImportMergeDeviceTest** for populated upgrades, fresh-install parity and package compatibility.
- Repeat the core reader, import and confirmation flows on a narrow device in both themes with enlarged text. Verify keyboard access to fields, readable muted results, reachable actions, Back behavior and unavailable audio. Exercise a large dictionary where early pages of dictionary-only matches could hide a later contextual hit.

## Out of Scope

- Bulk enrollment from a personal list, a separate rated single-word practice mode and creation of cards by arbitrary lyric selection. Existing manual timing and listening selections remain available.
- User-managed source versions, manual dictionary ranking, bundled third-party dictionaries or exam memberships, arbitrary binary formats and full Anki collection import.
- Replacing the Japanese tokenizer, changing the scheduling algorithm, direct LLM calls, automatic revision of existing lyrics or implementing spoken pronunciation ahead of V1.4.
- A third main destination, a new general settings page, a runtime layout selector or any desktop demonstration controls.

## Further Notes

The [interactive Storyboard](STORYBOARD.html) is an offline reference. The local archive is **codex/prototype-vocabulary-import** at **7b32bd6**. Open the document directly and use its scene selector and layout arrows. Reset restores the example library. A is the default design assumption for implementation. The learner has not separately selected a winning variant.

Read the [domain glossary](../../../CONTEXT.md), [ADR 0001 on independent learning records](../../adr/0001-separate-reference-data-from-study-records.md) and [ADR 0002 on re-extraction confirmation](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md) alongside this specification. The [database guide](database.md), [reference migration](migration-14-15.sql), [study projection](study-projection.sql) and [SQLite verification script](verify-migration.ps1) provide the implementation details. They describe planned work.

Preserve V1.2 confirmed originals and file selection, V1.1 annotation timing and practice behavior, and field provenance for V1.4 pronunciation. Future lyric importers can apply the same scope to each confirmed original.
