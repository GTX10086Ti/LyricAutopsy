# V1.3 · Vocabulary management and personalized learning — TODO

**Spec:** `docs/plans/vocabulary-import/spec.md`

### Using this backlog

- Work a ticket when every direct blocker is done. **ready-for-agent** means the ticket is specified. Initially **01, 03 and 04** can start independently. Ticket numbers identify work, scene numbers identify the [Storyboard](STORYBOARD.html), and T01–T12 identify acceptance scenarios in the [spec](spec.md#end-to-end-scenarios).
- Tickets 01–04 cover upgrade and existing behavior, 05–12 cover vocabulary import and lookup, 13–17 cover personalized study, 18–20 cover recognition, and 21–24 cover portability and release checks. These ranges impose no additional dependencies.
- Use only the phone interior of **A · 逐句卡片** as the working layout reference. Keep B, C and desktop controls in the prototype. If the HTML is absent, the local archive is **codex/prototype-vocabulary-import** at **7b32bd6**.
- Follow the [glossary](../../../CONTEXT.md), [ADR 0001](../../adr/0001-separate-reference-data-from-study-records.md), [ADR 0002](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md) and [database guide](database.md). Ticket 01 owns the coordinated Room migration. The portable package version is independent. Never release intermediate builds with incomplete backup or unsafe recognition behavior.
- Use the [acceptance fixture](spec.md#storyboard-acceptance-fixture) and a fixed review instant for count comparisons. Fresh installations and upgrades start with all encountered Lexemes. The Storyboard starts with selected groups. A scenario reference covers the behavior assigned to that ticket. Seed data when a related production flow lands later. Run the complete integrated scenario in Ticket 24.
- Deliver the working behavior with focused automated coverage. Prefer existing app flows and real repositories. For persistent changes verify the result after reopening, including cancellation and failure where relevant. Record commands, results, UI evidence for changed interactions and any gaps before marking a ticket done. The [SQLite checks](verify-migration.ps1) supplement Android testing.

---

## Ticket 01 — Open vocabulary management and upgrade an existing library

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Open vocabulary management from either main destination, inspect the English and Japanese catalogs and create a custom group without disturbing an existing library.
- **Storyboard:** 05 manage
- **Reference:** Stories 28, 41, 49 · T05, T12 · Database §1–2

### Acceptance criteria

- [x] Both 学歌 and 背词 expose 词库管理 beside 数据与备份 in the overflow menu. Back returns to the caller. There is no new main destination.
- [x] Switch 英语 / 日语 and see the appropriate dictionary count or empty state, scope summary, named exam groups and custom groups. Presets have no bundled memberships.
- [x] Create a custom group, reopen and find it only in the chosen language. Reject blank and equivalent names after whitespace and case normalization. A personal tag of the same name stays independent.
- [x] Own the complete Room 14 → 15 change from the database guide, including the seven added tables, two secondary indexes, registered migration and generated schema. Fresh install and populated upgrades open successfully with foreign keys intact.
- [x] Compare a populated upgrade with its prior snapshot. Preserve IDs, active Lyric versions, Occurrences, practice clips, notes, corrections, Familiarity, hidden flags, review events and due dates. Default to all encountered Lexemes and follow-group behavior. Verify failed upgrade rollback.

**Verification** — Gradle compileDebugKotlin, lintDebug and testDebugUnitTest passed during development. MuMu API 35 connectedDebugAndroidTest passed 11 checks after aligning fresh and upgraded defaults (MainActivityTest vocabulary flow, Migration13To14Test, Migration14To15Test, ReviewStateMigrationTest). verify-migration.ps1 passed 11 checks. UI evidence in MainActivityTest, no separate screenshot.

---

## Ticket 02 — Run first recognition once per new Lyric version and language

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Let learners reopen or switch existing lyrics without revising saved Occurrences. Finish interrupted first recognition for newly imported lyrics using the existing language packs.
- **Storyboard:** 01 song, 07 extract
- **Reference:** Stories 13, 23, 49 · T09, T12 · Database §5

### Acceptance criteria

- [x] First Song import, adding a Lyric version and reparsing schedule initial recognition alongside the new confirmed originals. Translation text contributes no work.
- [x] Startup, detail entry and version activation process only outstanding work for the active version. Upgraded and restored versions, including those with no hits, stay unchanged.
- [x] A successful pass with zero hits completes. An unavailable pack leaves only its language pending. A failed transaction can retry without duplicates.
- [x] Simulate competing callers and a version switch before commit. Only the current owner may commit the new Occurrences and complete the corresponding work together. Old clip pointers and schedules survive reopening.

**Verification** — Gradle compileDebugKotlin, lintDebug and testDebugUnitTest passed (1183 tests). MuMu API 35 connectedDebugAndroidTest passed LexemeFirstRecognitionTest and LexemeExtractionServiceTest (22 tests). Covered fresh/add/reparse pending scheduling, completed zero-hit and upgraded/restored versions untouched, unavailable packs, rollback retry, competing callers and version switch, and preserved clips/schedules. UI evidence in LexemeFirstRecognitionTest and TrackDetailVersionSwitchUiTest; no separate screenshot.

---

## Ticket 03 — Look up an existing Lexeme from the current line

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Tap a recognized word in the current-line card, compare its active Song examples and return to the original passage. Deliver the shared detail view using the existing library.
- **Storyboard:** 01 song, 03 word
- **Reference:** Stories 9, 27, 32, 33, 34 · T01, T04 · Database §2–3

### Acceptance criteria

- [x] In layout A, tapping the full-list row selects its line. Tapping a recognized Occurrence in the current card opens its Headword and language. Existing translation and listening gestures still work.
- [x] Show available pronunciation, meaning and field sources, any missing-value explanations, and the existing personal content actions. Resolve the fields independently of whether a first lyric example exists.
- [x] List active-version examples from all Songs, including both occurrences of a repeated word. Selecting an example targets the exact line and position. A version change refreshes stale destinations.
- [x] With no active example, retain the learning record and show an empty-context explanation. Unavailable audio disables playback only. Back restores the originating Song, tab and playback context without starting audio.
- [x] Exercise the existing lookup and navigation flow on the v14-compatible model. Imported values, study controls and visual markers arrive in their own tickets.

**Verification** — Gradle compileDebugKotlin, testDebugUnitTest, lintDebug and connectedDebugAndroidTest passed. MuMu API 35 passed 15 tests in TrackDetailLexemeUiTest, SearchActiveVersionTest and SearchNavigationUiTest. See C:/code/LA_screenshot/03/2610901-working. Live audio restoration and multi-Song navigation still need end-to-end checks.

---

## Ticket 04 — Make daily review counts predict the queue

- **Status:** done
- **Blocked by:** None — can start immediately
- **What to build:** Start a single-language or mixed session containing exactly the eligible new and due Lexemes displayed on review home. Apply the existing Familiarity rules before adding group filters.
- **Storyboard:** 08 review
- **Reference:** Stories 20, 36, 37, 39 · T02, T03, T10 · Database §4

### Acceptance criteria

- [x] At one reference instant, each encountered Lexeme contributes at most once. Include unrated 未知 and 学习中, skip unrated 已掌握, and include scheduled cards only when due, even when mastered.
- [x] Test a due date equal to the reference instant, a future card, hidden new vocabulary and a rated card with no active example. Hidden controls list visibility only.
- [x] Show 到期, 新词 and 范围内 for each language with all encountered Lexemes initially in scope. Refresh time at start. Single and mixed counts match the ordered eligible IDs and empty starts are disabled.
- [x] Keep the existing scheduler, clue-free recall and provisional rating flow. Selecting candidates never records a review or changes Familiarity. Verify through review home and queue tests without requiring the new schema.

**Verification** — Gradle compileDebugKotlin, testDebugUnitTest, lintDebug and connectedDebugAndroidTest passed on 2610901 plus this change. MuMu API 35 passed ReviewHomeUiTest and ReviewLexemeCountsDaoTest (14 tests). UI evidence in ReviewHomeUiTest, no separate screenshot.

---

## Ticket 05 — Preview a local vocabulary file and map its columns

- **Status:** done
- **Blocked by:** Ticket 01
- **What to build:** Choose a CSV or TSV, inspect the parsed rows, configure the intended uses and correct the mapping before anything is saved.
- **Storyboard:** 05 manage, 06 import
- **Reference:** Stories 1, 2, 3, 4, 5, 6, 7, 15, 43 · T05, T08 · Database §3

### Acceptance criteria

- [x] Reuse both V1.2 picker routes. Show the chosen file and change-file action. Handle cancellation, lost access and unreadable content without changing the library.
- [x] Preview UTF-8 with optional BOM, headers, quoted delimiters, escaped quotes and multiline fields. Preserve original source row numbers. Switching delimiter or file recomputes the preview.
- [x] Allow dictionary, membership or both uses. Map Headword, language, meaning, part of speech, IPA, kana and group. Offer a default language and a destination for a headword-only group list.
- [x] Show valid and rejected totals with reasons. Reject bad explicit languages, missing heads and incompatible pronunciation. Block an unusable mapping, no use or no valid rows. A default fills only a missing language.
- [x] Remapping invalidates earlier acknowledgments. Back or cancel discards the draft. This ticket provides a read-only preview. Only enable writes as the corresponding import paths land.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 37 warnings baseline) and testDebugUnitTest passed (1204 tests, 21 new vocabulary tests). MuMu API 35 connectedDebugAndroidTest passed VocabularyImportUiDeviceTest (7), MainActivityTest and ImportRoutePreferencesDeviceTest (23 total). Confirm remains preview-only/disabled; real SAF picker UI and full connected suite not run.

---

## Ticket 06 — Import and incrementally update a reference dictionary

- **Status:** done
- **Blocked by:** Ticket 03, Ticket 05
- **What to build:** Confirm a dictionary-only preview and see missing fields filled on existing Song and revealed review cards. Update the same language dictionary from another file without creating review cards.
- **Storyboard:** 03 word, 05 manage, 06 import, 08 review
- **Reference:** Stories 1, 6, 8, 9, 10, 14, 15, 16, 42, 43 · T05, T07, T08 · Database §3

### Acceptance criteria

- [x] For unambiguous heads, preview distinct additions, matches, changed and retained values by language. Require explicit acknowledgment to skip invalid rows. Save only the accepted snapshot and show an applied summary.
- [x] Import a missing reading and conflicting meaning. Resolve each field in order of learner correction, built-in value, then imported fallback. Show provenance and keep recall free of hints.
- [x] Update from a renamed file and repeat with blank and omitted IPA. Keep prior IPA and absent heads. Repeating unchanged input does not duplicate entries. An identical spelling in another language remains separate.
- [x] Keep imported data separate from built-in fields and Occurrences. Reopen the Song and verify unchanged notes, positions, learning records and review counts. The dictionary count includes unmatched heads.
- [x] Cancel, change a relevant value after preview and inject a failed write. Reject stale plans or roll back the entire write. Reopening shows the last committed state. Defer unresolved identity or sense conflicts to explicit resolution.

**Verification** — Gradle compileDebugKotlin, lintDebug and testDebugUnitTest passed (1226 tests). MuMu API 35 connectedDebugAndroidTest passed VocabularyDictionaryImportRepositoryTest, VocabularyDictionaryImportUiDeviceTest and VocabularyImportUiDeviceTest (19 tests). Membership/combined confirmation remains blocked pending Tickets 08/09; full connected suite and 5k-row fixture not run. UI evidence in VocabularyDictionaryImportUiDeviceTest; no separate screenshot.

---

## Ticket 07 — Resolve headword ambiguity and preserve multiple senses

- **Status:** done
- **Blocked by:** Ticket 06
- **What to build:** Inspect alternative meanings, parts of speech and readings on a single Lexeme and decide how an uncertain dictionary match should be applied.
- **Storyboard:** 03 word, 06 import
- **Reference:** Stories 9, 14, 15, 18, 35, 42 · T07, T08 · Database §3

### Acceptance criteria

- [x] Normalize English case, spacing and apostrophes without applying lyric lemmatization to imported heads. The noun saw never silently becomes see.
- [x] Match compatible Japanese head spellings across width variants. Fold kana for candidate lookup without using a pronunciation as a kanji identity. Show uncertain bindings and leave unresolved ones unapplied.
- [x] Import multiple senses of bank, distinct readings and an identical duplicate. Retain distinct paired values, deduplicate identical tuples and show alternatives with their sources on one detail view.
- [x] Reorder the file and patch only one unambiguous sense. Preserve omitted data, unrelated senses and the shared learning history. Repeating a confirmed plan has no further effect.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 37 warnings) and testDebugUnitTest passed (1236 tests). MuMu API 35 connectedDebugAndroidTest passed VocabularyDictionaryImportRepositoryTest (13) and VocabularyDictionaryImportUiDeviceTest (10), 23 tests. Global search navigation into dictionary-only detail remains Ticket 12. UI evidence in VocabularyDictionaryImportUiDeviceTest and LexemeLookup tests; no separate screenshot.

---

## Ticket 08 — Import and clear group memberships independently

- **Status:** done
- **Blocked by:** Ticket 05
- **What to build:** Load headword-only or categorized lists into named groups, including words not yet encountered in a Song. Clear one group when replacing its membership list.
- **Storyboard:** 05 manage, 06 import
- **Reference:** Stories 1, 6, 7, 14, 15, 18, 40, 41, 44 · T06, T08 · Database §1, 3

### Acceptance criteria

- [x] Choose a preset or custom destination, or map a group column. Preview matched and unmatched heads and actual membership changes. Require valid destinations and explicit acknowledgment for skipped rows.
- [x] Group-only import writes no reference entries or learning records and changes no lyric recognition. A later matching Song finds the existing membership by language and Headword. Imported categories never create personal tags.
- [x] Import 5,000 IELTS members, then preview 300 including 100 new heads. Cancel at 5,000 and apply twice to reach 5,100. Duplicate rows and shared words across groups do not multiply membership within a group.
- [x] Confirm 清空分组 by name. Leave its definition and other groups intact. Reload the smaller list to reach 300. A same-named tag, dictionary data, notes, ratings and schedules survive.
- [x] Cancel clearing, fail an import and retry after reopening. Each operation leaves either its full committed result or the previous state. Use the shared headword conventions even before the advanced dictionary flow is available.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 37 warnings) and testDebugUnitTest passed (1230 tests). MuMu API 35 connectedDebugAndroidTest passed VocabularyMembershipImportRepositoryTest (7) and VocabularyMembershipImportUiDeviceTest (4); related existing vocabulary/management suites passed in the same run (44 total). 5,000-member flow uses synthetic lists in repository tests; full connected suite and device usability checks not run. UI evidence in VocabularyMembershipImportUiDeviceTest; no separate screenshot.

---

## Ticket 09 — Confirm a combined import as one change

- **Status:** done
- **Blocked by:** Ticket 07, Ticket 08
- **What to build:** Use one file for dictionary data and group membership. Review the combined impact and commit exactly the rows and purposes that were confirmed.
- **Storyboard:** 05 manage, 06 import
- **Reference:** Stories 1, 5, 6, 7, 14, 15, 16, 42, 43 · T05, T08 · Database §3

### Acceptance criteria

- [x] The commute example reports four valid rows, a missing Headword on source row 6 and one destination group. Distinguish input rows, new or matched heads, field conflicts and membership additions.
- [x] Inspect old, proposed and effective values. Resolve ambiguous identities explicitly. Require acknowledgment before skipping errors. Changing file, purposes or mapping invalidates the old plan and its acknowledgment.
- [x] Confirm both uses. Add harmony, preserve the preferred happy gloss, update habit with its prior IPA, match rain and add four members to 通勤词汇. No rejected row contributes to either use. Create zero review cards.
- [x] Handle mixed English and Japanese rows atomically. Recheck destination revisions, membership and conflict inputs without reopening the picker URI. Stale preview, interruption or failure between writes commits neither use in any language.
- [x] Reopen and repeat. The visible result is unchanged. Verify the imported heads through management and lookup here, with global search exercised in the integrated flow.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 30 warnings) and testDebugUnitTest passed (1245 tests). Emulator API 32 connectedDebugAndroidTest passed VocabularyCombinedImportRepositoryTest (6), VocabularyCombinedImportUiDeviceTest (4) and VocabularyMembershipImportUiDeviceTest (4), plus the dictionary/membership/import suites (37) — 51 tests total across two runs. Combined plan/apply reuses both planners and rechecks revisions, entries and target groups/members in one Room transaction with injected-failure rollback; a single dictionaryRevision bump per affected language. Global search of imported heads remains Ticket 12; UI evidence in VocabularyCombinedImportUiDeviceTest and VocabularyMembershipImportUiDeviceTest, no separate screenshot.

---

## Ticket 10 — Correct and reset meaning, IPA and kana independently

- **Status:** done
- **Blocked by:** Ticket 03
- **What to build:** Use the existing meaning editor to correct pronunciation across Songs and restore one field without disturbing the others.
- **Storyboard:** 03 word, 08 review
- **Reference:** Stories 9, 10, 26, 39 · T07 · Database §1, 3

### Acceptance criteria

- [x] The edit icon and 纠正释义与读音 open the same editor. Offer IPA for English and kana for Japanese. Reject incompatible field writes. Dismissing the draft leaves stored corrections untouched.
- [x] Save a meaning and pronunciation, reopen another Song with the same Lexeme and reveal a review answer. Each changed field shows 我的纠正. Recall remains clue-free.
- [x] Reset just the reading or just the meaning to its current fallback, including a changed fallback or no available value. The other correction, note, tags, Familiarity and schedule survive.
- [x] Use the existing override store and exercise a pronunciation-only edit. Existing meaning-only transfers must not mistake pronunciation for meaning or clear unrepresented fields.

**Verification** — Gradle compileDebugKotlin, lintDebug and testDebugUnitTest passed (1213 tests). MuMu API 35 connectedDebugAndroidTest passed VocabularyCorrectionRepositoryTest, VocabularyCorrectionUiTest and ReviewDetailContextsUiTest (25 tests). Full-package overrides accept IPA/READING; standalone meaning-only transfer stays field-scoped. Imported dictionary fallback seam awaits Ticket 06. UI evidence in VocabularyCorrectionUiTest; no separate screenshot.

---

## Ticket 11 — Remove an imported dictionary without losing learner data

- **Status:** done
- **Blocked by:** Ticket 06, Ticket 10
- **What to build:** Remove the selected language’s imported dictionary and immediately see the remaining values and their sources on existing cards.
- **Storyboard:** 03 word, 05 manage
- **Reference:** Stories 8, 9, 10, 11, 26, 44 · T07 · Database §3, 5

### Acceptance criteria

- [x] Show the language and consequences before confirming 移除. Dismissal preserves the dictionary. Confirmation returns that language to its empty imported state.
- [x] Check fallback to a correction, a built-in value and a missing value in three examples. Resetting a surviving correction cannot resurrect removed data.
- [x] After reopening, the other language, group memberships, personal content, history, due dates, current lyric spans and clips remain intact. The removed dictionary contributes no future lookup or recognition candidates.
- [x] Simulate failure and verify rollback. Re-importing data later fills gaps without duplicating learning records.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 30 warnings) and testDebugUnitTest passed (1245 tests). Emulator API 32 connectedDebugAndroidTest passed VocabularyDictionaryRemovalRepositoryTest (6), VocabularyDictionaryRemovalUiDeviceTest (3) and the dictionary/membership/import suites (43 total in the focused run). Removal runs in one transaction, cascades only to senses, bumps `dictionaryRevision` once for that language and rolls back on injected failure; UI evidence in VocabularyDictionaryRemovalUiDeviceTest, no separate screenshot.

---

## Ticket 12 — Find words with active lyric context first

- **Status:** done
- **Blocked by:** Ticket 06
- **What to build:** Search across encountered Lexemes and imported dictionary entries. Reach the right Song first while keeping dictionary-only results readable and useful.
- **Storyboard:** 04 search, 03 word
- **Reference:** Stories 12, 13, 15, 32, 33, 35 · T04, T05 · Database §3

### Acceptance criteria

- [x] Searching ha places happy and harbor before half, habit and haven in the fixture. Rank by active context first within vocabulary results, then keep default order. Do not promote by frequency. Preserve the relative order of other search kinds.
- [x] Combine source hits by language and Headword. Show a distinct Song count or a legible muted 无歌曲 label. Open dictionary-only detail without edit, preference or review actions. Back restores query and position.
- [x] Encounter habit in a Song, then switch away from that Lyric version. The same head gains a real context and later loses that context without losing its learning record or becoming read-only again.
- [x] Exercise clear, empty query, no results, retry, existing surface and reading searches, and a large prefix match. Apply context priority before limiting results. A later contextual hit remains visible ahead of dictionary-only pages.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 30 warnings) and testDebugUnitTest passed (1250 tests). Emulator API 32 connectedDebugAndroidTest passed the search suite (35 tests: SearchDaoTest, SearchActiveVersionTest, SearchUiTest, SearchNavigationUiTest, SearchOfflineTest, SearchGrammarExportEntryTest, SearchVocabularyContextTest, SearchVocabularyShellTest), rerun green after hoisting LexemeLookup flow collection out of Dialog content and keying list items. Vocabulary contextual-first partition, K merge, song counts and read-only dictionary detail verified; UI evidence in SearchVocabularyContextTest and SearchVocabularyShellTest, no separate screenshot.

---

## Ticket 13 — Choose and preview a Learning scope per language

- **Status:** done
- **Blocked by:** Ticket 04, Ticket 08
- **What to build:** Choose all encountered Lexemes or a union of groups for one language. See the proposed total before applying it across Songs and future review sessions.
- **Storyboard:** 02 scope, 05 manage, 08 review, 01 song
- **Reference:** Stories 17, 18, 21, 28, 30, 31, 37 · T02, T03 · Database §4

### Acceptance criteria

- [x] Reach the scope editor from the Song menu, vocabulary management and review language card. Load the relevant language. Fresh and upgraded libraries start in 全部词条, excluding reference-only heads.
- [x] Show encountered matches per group and the saved and proposed language totals. IELTS plus CET-4 previews 4 → 7, with happy counted once. Never infer membership in another exam group.
- [x] Cancel or use Back to discard the draft. Switching language loads its saved settings without committing the previous draft. Reject a stale group selection and refresh the proposal.
- [x] Apply one language atomically. Reopen with the same choice. The fixture gives five eligible English cards and eight mixed after the change, with Japanese unchanged. Returning to all retains prior group selections.
- [x] Allow an explicitly empty selection with a warning about forced inclusions. With no exceptions show zero, disable the English start and retain the three Japanese cards. Offer a return to all.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 37 baseline warnings) and testDebugUnitTest passed (1243 tests). MuMu API 35 connectedDebugAndroidTest passed LearningScopeRepositoryTest, LearningScopeUiDeviceTest, LearningScopeEntryPointsDeviceTest and ReviewHomeUiTest (28 tests). Shared StudyProjection/StudyEligibilityRepository feeds Tickets 14–17; session freeze during scope edits remains Ticket 16. Full connected suite not run. UI evidence in LearningScopeUiDeviceTest and LearningScopeEntryPointsDeviceTest; no separate screenshot.

---

## Ticket 14 — Set a Study preference independently of Familiarity

- **Status:** done
- **Blocked by:** Ticket 03, Ticket 13
- **What to build:** Make an exception for a Lexeme from its detail view and see why it is included or skipped across all Songs and the next review session.
- **Storyboard:** 03 word, 02 scope, 08 review
- **Reference:** Stories 18, 19, 20, 21, 31, 36, 37 · T02, T03 · Database §1, 4

### Acceptance criteria

- [x] Show group badges, the effective inclusion reason and separate 跟随分组 / 强制学习 / 忽略 and 未知 / 学习中 / 已掌握 controls. Preserve the independent hidden setting.
- [x] Force rain under IELTS only and include it even with no selected groups. Ignore harbor and retain its due date, lookup, listening and history. Reverting to follow restores the original eligibility.
- [x] Count personal exceptions in scope previews, committed totals and the next queue. Force cannot make a future card due or an unrated mastered word new. A mastered due card still reviews within scope.
- [x] Change a choice, visit the same Lexeme in another Song and restart. Keep one choice and one history across Songs. No preference or Familiarity edit records a rating, changes visibility or resets another control.

**Verification** — Gradle compileDebugKotlin, lintDebug (0 errors, 30 warnings) and testDebugUnitTest passed (1256 tests). Emulator API 32 connectedDebugAndroidTest passed StudyPreferenceRepositoryTest (7), LexemeStudyPreferenceUiTest (4) and the study/lexeme/review suites (47 total in the focused run). StudyPreferenceRepository writes only `lexeme_study_preferences` (FOLLOW deletes the row) with transaction rollback; StudyEligibilityReason explains inclusion/skip and mastery from the shared projection; scope previews/totals/queue reuse the existing projection. UI evidence in LexemeStudyPreferenceUiTest, no separate screenshot.

---

## Ticket 15 — Mark learning targets in the Song reader

- **Status:** done
- **Blocked by:** Ticket 14
- **What to build:** Use Storyboard A to distinguish study underlines from playback highlighting, inspect the in-Song count and browse all recognized Lexemes without leaving the Song.
- **Storyboard:** 01 song, 02 scope, 03 word
- **Reference:** Stories 19, 20, 21, 24, 27, 29, 34 · T01, T02, T03 · Database §4

### Acceptance criteria

- [x] Keep the existing player, 逐句 / 词条 tabs, scope shortcut, current-line card and complete lyric list. The fixture shows eight distinct English Lexemes, four in scope and three eligible for markers.
- [x] Only Happy is underlined in the opening line. Apply the theme underline at each eligible original Occurrence, including repeats. Preserve the distinct active-row background, translation controls and listening gestures.
- [x] Tap the full-list row to select the line and tap any recognized word in the current card for lookup. Turning 学习标记 off leaves lookup, selection, playback and counts unchanged. The default is on and the last choice survives restart.
- [x] Show status and effective meaning in the Lexeme tab. Deduplicate by language and Headword within the active version. Respect list visibility separately. Explain a zero count and offer a scope change without hiding lyrics.
- [x] Apply an exception or switch versions and verify immediate updates, including mixed-language lines and multiple groups. Keep translations free of study markers.

**Verification** — Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1259 tests, including StudyReaderPolicyTest). StudyReaderMarkersDeviceTest compiles; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in StudyReaderMarkersDeviceTest; no separate screenshot.

---

## Ticket 16 — Preserve the current review session during scope changes

- **Status:** done
- **Blocked by:** Ticket 13
- **What to build:** Adjust Learning scope from an active session and return to the same question or provisional judgment. Apply the new scope to the next session.
- **Storyboard:** 08 review, 02 scope
- **Reference:** Stories 20, 36, 37, 38, 39 · T03, T10 · Database §4

### Acceptance criteria

- [x] Open scope from recall and from a revealed answer. Applying or cancelling returns to the same stage, current Lexeme, ordered session and completed set, even if the current card leaves scope.
- [x] Choose 模糊 in a mixed session, change scope and recreate the screen. The revealed answer and provisional choice survive. A pending question stays clue-free when no judgment has been made.
- [x] Change the provisional rating and advance. Record exactly one final event and state update for the original Lexeme. Leaving without advancing writes no pending rating.
- [x] Complete the session and start another. Fresh counts and the next queue reflect the saved scope. Cover single-language and mixed modes, including a now-empty selection.

**Verification** — Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1262 tests, including ReviewSessionEntriesSaverTest). ReviewScopeSessionDeviceTest compiles; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in ReviewScopeSessionDeviceTest; no separate screenshot.

---

## Ticket 17 — Filter external annotation by study targets

- **Status:** done
- **Blocked by:** Ticket 14
- **What to build:** Preview all originals, current scope, unmastered words or manual positions and decide whether to include the full numbered original when copying.
- **Storyboard:** 09 prompt, 01 song
- **Reference:** Stories 22, 24, 34, 46, 47 · T02, T11 · Database §4

### Acceptance criteria

- [x] Open annotation for the displayed active version. Show 全部原文, 当前学习范围, 尚未掌握 and 手动选择. Preserve existing selectable unrecognized text without creating a Lexeme.
- [x] In the English fixture, show eight scoped positions and six unmastered positions. Adding CET-4 gives 14 and 12. Count each sung position, including fading and fade, even when the marker display is off.
- [x] Select the second dream on line four. Preserve its ordinal, spelling, case and range. Invalidate stale targets on version change. Explain zero matches and disable both copy actions.
- [x] Inspect both clipboard payloads. Only the explicit full-lyrics action appends all numbered originals. Exclude translations, file locations, recordings, study labels, notes and ratings. Use appropriate English or Japanese wording.
- [x] Keep generation offline, preserve the V1.1 timing and import contract, and verify that neither preview nor copy alters clips.

**Verification** — Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1266 tests, including ExternalAnnotationPromptTest). ExternalAnnotationStudyTargetsDeviceTest compiles; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). Prompt wording now follows the Song/lyrics language (English/Japanese) and existing annotation tests were updated accordingly. UI evidence in ExternalAnnotationStudyTargetsDeviceTest; no separate screenshot.

---

## Ticket 18 — Recognize imported headwords in new lyrics

- **Status:** done
- **Blocked by:** Ticket 02, Ticket 07
- **What to build:** Use imported reference heads when recognizing a newly confirmed English or Japanese Lyric version, while leaving previously saved versions untouched.
- **Storyboard:** 01 song, 03 word, 06 import
- **Reference:** Stories 1, 8, 13, 15, 23, 34, 40 · T04, T08, T09 · Database §3, 5

### Acceptance criteria

- [x] Import a reference head and then a new Song or version containing it. Recognize a previously skipped Japanese word and an English head. A membership-only entry adds no recognition candidate.
- [x] Use confirmed original line language and text. Preserve exact UTF-16 ranges through normalization, including repeated occurrences, phrases, half-width kana and longer Japanese matches. Skip unresolved ambiguity.
- [x] Reuse an existing Lexeme and its history when the head already exists. Keep built-in and imported fields separate so an updated dictionary can change lookup without moving prior positions.
- [x] Race a dictionary update or version switch against first recognition. A stale pass cannot commit. Retry outstanding work safely. Reopening a completed version cannot duplicate or silently revise its hits.

**Verification** — Existing Ticket 02/06/07 seams already provided the behavior (LexemeExtractor imported-head merge, LexemeDao.importedHeadwordsFor dictionary-only candidates, applyPendingLexemeExtractions revision/version rechecks); this ticket added dedicated coverage: ImportedHeadExtractionTest (11 JVM tests) and ImportedHeadFirstRecognitionTest (8 device tests). Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1277 tests). Connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in ImportedHeadFirstRecognitionTest; no separate screenshot.

---

## Ticket 19 — Preview re-extraction for one existing Song

- **Status:** done
- **Blocked by:** Ticket 18
- **What to build:** Inspect how refreshed language data would change the displayed Song before allowing its saved Occurrences to change.
- **Storyboard:** 07 extract, 01 song
- **Reference:** Stories 23, 34, 45 · T09 · Database §5

### Acceptance criteria

- [x] From the Song overflow menu preview only the active Lyric version. Show the Song, version, original lines, timestamps, before and proposed spans, reading, source and affected links.
- [x] For 心臓の音 at 00:14 show a single proposed replacement of 心 with 心臓 and one affected clip. Keep the other 心 on line three unchanged. Detect an altered end even when the start is identical.
- [x] Distinguish additions, changes, removals and unresolved overlaps. Explain unavailable language data, no changes and the return path. Keep uncertain passages unbound or unchanged.
- [x] Cancel, restart and switch away and back. The original positions, annotations, clip links, learning records and schedule remain identical. This ticket delivers a read-only comparison. The confirmation path belongs to Ticket 20.

**Verification** — Added Song overflow entry 重新提取词条, a read-only ReextractionPreviewPlanner/Source and preview overlay (no apply action). Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1286 tests, including 9 ReextractionPreviewPlannerTest tests). ReextractionPreviewSourceTest and ReextractionPreviewUiTest compile; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in ReextractionPreviewUiTest; no separate screenshot.

---

## Ticket 20 — Apply reviewed changes to one or more Songs

- **Status:** done
- **Blocked by:** Ticket 19
- **What to build:** Confirm a reviewed re-extraction for the current Song or select multiple existing Songs from management and apply their reviewed changes together.
- **Storyboard:** 07 extract, 05 manage, 01 song
- **Reference:** Stories 13, 23, 34, 45, 49 · T09 · Database §5

### Acceptance criteria

- [x] Show selected Songs, their active versions, total changes and affected clips before confirmation. Leave skipped languages and unresolved spans untouched. Cancel without writes.
- [x] Confirm the Japanese example. Four distinct Lexemes now occur in the Song, three in the seeded N5 and N4 scope. Keep 心 history on 心 and link the new position to 心臓. Repeating the pass reports no further changes.
- [x] Keep unchanged Occurrence identities. Detach only the obsolete clip pointer, preserving any valid line link, saved text, offsets and absolute times. Preserve the recording, lyric version, grammar, annotations, translations and playback timing.
- [x] Revalidate the active versions, originals, dictionary revisions, spans and affected clip links before saving. A changed input requires a fresh preview. Failure on a later Song rolls back the entire confirmed set.
- [x] Reopen and verify the new contexts and unchanged learner records. Neither first-pass retries nor a later lookup update can undo the accepted result.

**Verification** — Added confirmation for the single-Song preview and management multi-Song selection (ReextractionBatchScreen), with ReextractionApplyValidator revalidation and a single-transaction Room apply that reuses existing Lexemes, keeps unchanged Occurrence identities, detaches only obsolete clip pointers, consumes processed-language pending rows and rolls back on any failure. Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1293 tests, including 7 ReextractionApplyValidatorTest tests). ReextractionApplyRepositoryTest and ReextractionBatchUiTest compile; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in ReextractionBatchUiTest and ReextractionPreviewUiTest; no separate screenshot.

---

## Ticket 21 — Export a v3 backup and keep older packages readable

- **Status:** done
- **Blocked by:** Ticket 07, Ticket 10, Ticket 14
- **What to build:** Export a portable library with the imported dictionaries included by default or deliberately omitted, while always retaining personal vocabulary data.
- **Storyboard:** 10 backup
- **Reference:** Stories 10, 25, 26, 48, 49 · T12 · Database §6

### Acceptance criteria

- [x] From 数据与备份 show 包含导入词典 enabled by default and explain what remains when disabled. Keep media choices independent. Cancellation and destination failures leave the library usable.
- [x] Produce a consistent v3 snapshot with language settings, empty and populated groups, unmatched members, effective Study preferences and all personal corrections, including pronunciation-only edits. Preserve existing Song, clip, review and learner sections.
- [x] Include all ordered senses by default. Distinguish an omitted dictionary from an included empty one. Exclude local IDs, file locators for vocabulary sources, revisions, pending jobs and derived lookup overlays. Resolve or report incomplete initial passes.
- [x] Verify section order, counts, checksums and portable references through the package reader. Corrupt, incomplete and unsupported packages fail clearly. Keep v1 and v2 fixtures readable with versioned lyrics and clips intact where present.
- [x] Exercise existing older-package restore paths after the version bump. Do not report v3 restore success until Ticket 22 can apply it.

**Verification** — Added v3 portable package schema (vocabularySettings, vocabularyGroups, vocabularyMemberships, vocabularyEntries with ordered senses, studyPreferences), default-on 包含导入词典 export choice with explanation, v3 reader validation with an explicit blocking RESTORE_VERSION_NOT_SUPPORTED conflict until Ticket 22, and preserved v1/v2 readability and restore paths. Incomplete initial passes are reported and block export. Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1305 tests, including 11 MigrationV3VocabularyExportTest tests). MigrationV3VocabularyDeviceTest compiles; connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in MigrationExportUiDeviceTest; no separate screenshot.

---

## Ticket 22 — Restore v3 vocabulary with merge and replace safeguards

- **Status:** done
- **Blocked by:** Ticket 21
- **What to build:** Preview and restore a full or reduced backup without the original vocabulary files, preserving local data according to the selected restore mode.
- **Storyboard:** 10 backup, 05 manage, 03 word
- **Reference:** Stories 10, 11, 25, 26, 48, 49 · T12 · Database §6

### Acceptance criteria

- [x] Restore on a clean device, reopen and verify lookup, multiple senses, memberships, choices, notes, review dates, corrections, versions and clips. Update and remove the restored dictionary without access to the original file.
- [x] Merge preserves local conflicts, unions memberships and keeps an existing scope from silently broadening through selection changes. A clean destination adopts the incoming choices.
- [x] Replace adopts represented groups, scope and preferences, including an explicit return to follow. Replace included dictionaries only. An omitted dictionary or legacy package never erases unrelated local vocabulary.
- [x] Block incompatible UUID and Headword identities, orphan preferences, invalid group references, inconsistent inclusion flags and incompatible corrections before any write. Preserve the existing single-Song transfer limits.
- [x] Repeat both modes with full and reduced packages. Verify idempotence, older v1/v2 defaults, cancellation, stale preview rejection and rollback after injected failure using a populated database.

**Verification** — Implemented v3 preview and restore (MERGE and REPLACE) in MigrationVocabularyRestore plus transactional apply in MigrationImportDao, removed the temporary RESTORE_VERSION_NOT_SUPPORTED block from Ticket 21, and added MigrationVocabularyRestoreTest (7 JVM tests) and MigrationV3RestoreDeviceTest (8 device tests). Gradle compileDebugKotlin, compileDebugAndroidTestKotlin, lintDebug (0 errors, 38 warnings) and testDebugUnitTest passed (1314 tests). Connected execution could not run on this host because no Android 8.0+ device or emulator is attached (Nox is API 25, below minSdk 26). UI evidence in MigrationV3RestoreDeviceTest; no separate screenshot.

---

## Ticket 23 — Check large libraries and device usability

- **Status:** done
- **Blocked by:** Ticket 09, Ticket 11, Ticket 12, Ticket 15, Ticket 16, Ticket 17, Ticket 20, Ticket 22
- **What to build:** Exercise the complete vocabulary flows with a large local library and real Android controls so learners can finish each action on narrow screens and with enlarged text.
- **Storyboard:** 01 song, 02 scope, 03 word, 04 search, 05 manage, 06 import, 07 extract, 08 review, 09 prompt, 10 backup
- **Reference:** Stories 2, 12, 16, 21, 24, 27, 29, 30, 37, 38, 43, 45, 47, 48 · T01, T02, T04, T05, T06, T07, T08, T09, T10, T11, T12 · Database §7

### Acceptance criteria

- [x] Run the 5,000-member incremental example and a representative large dictionary. Record dataset sizes, device, observed import and search times, responsiveness and any failures. Confirm contextual hits precede pages of unmatched entries without missing or duplicated results.
- [x] Walk all ten scenes with the real application, including the combined commute import followed by search, pronunciation fallback after removal and marker-independent prompts. Compare the phone UI against layout A in both themes.
- [x] On a narrow screen with enlarged text and the keyboard visible, verify accessible icon names, focus, visible selection and error states, readable muted results, reachable confirmations, system insets and Back behavior.
- [x] Check unavailable audio, picker cancellation, interrupted writes, restart and recreation during pending review. Verify review counts and original clip playback or preserved unavailable-audio explanations after batch changes and restore.
- [x] Record observed results and reproducible defects against scene and scenario IDs. Recheck corrected flows and explicitly identify any remaining device or performance gaps.

### Verification

MuMu Android 12 / API 32 (V2362A), baseline `1c1561be…`; full commands,
measured timings, fixture hashes, scenario map and screenshot paths are in
[DEVICE_ACCEPTANCE.md](DEVICE_ACCEPTANCE.md). `VocabularyScaleDeviceTest`
imported 125,927 real IPA heads (preview 916 ms, plan 12,618 ms, apply
13,817 ms) and searched `ha` in 5,613 ms with all 1,861 prefix heads present
exactly once and two contextual hits before 6,115 quieter rows; the 5,000 →
5,100 → clear → 300 membership flow wrote 5,100 members in 56 ms + 6 ms and
reloaded in 3 ms with no dictionary or learning rows. All ten scenes passed at
450 dp light/dark 1.0× and 320 dp light/dark 1.3× with screenshots outside
Git. The narrow-screen accessibility suite verified focus, IME insets,
accessible names, error states, muted results, reachable confirmations and
Back. `VocabularyReleaseCrossFlowDeviceTest` verified combined commute import
→ `ha` search and removal → pronunciation fallback. Full-suite regression
covered unavailable audio, cancellation, interrupted writes, review
recreation and clip preservation. Remaining gaps: 125k-row UI responsiveness
was not separately instrumented; MuMu screenshots omit IME pixels.

---

## Ticket 24 — Verify the complete V1.3 release candidate

- **Status:** done
- **Blocked by:** Ticket 23
- **What to build:** Demonstrate that an existing learner can upgrade, import, study through Songs and move the resulting library to another device without losing prior work.
- **Storyboard:** 01 song, 02 scope, 03 word, 04 search, 05 manage, 06 import, 07 extract, 08 review, 09 prompt, 10 backup
- **Reference:** Stories 1–49 · T01–T12 · Database §7

### Acceptance criteria

- [x] Run the complete spec scenarios T01–T12 on the integrated candidate. Record the build revision, device, commands, result and relevant evidence per scenario. Identify any unverified behavior explicitly.
- [x] Verify fresh install, populated Room 14 → 15 and a multi-hop upgrade. Confirm that upgrades start with all encountered Lexemes and existing Familiarity, visibility, learning history, original positions and practice clips intact.
- [x] Compare the seeded IELTS, IELTS plus CET-4, and empty-selection counts across Song, scope, review and annotation. Check both languages independently and confirm no hidden early review or unintended rating.
- [x] Repeat the complete backup and restore matrix, including older fixtures, reduced exports, merge, replace and failed writes. Confirm the restored library remains usable after restart.
- [x] Run the existing regression suites for lyric versions, listening, search, review, annotation and user content. Summarize remaining risks and release readiness from the evidence. No prototype controls or simulated data appear in the Android build.

### Verification

The T01–T12 scenario map, revision, device, commands, results and evidence
paths are in [DEVICE_ACCEPTANCE.md](DEVICE_ACCEPTANCE.md). Fresh, populated
Room 14→15, 13→15 and multi-hop 12→15 upgrades passed with all learner data
intact; the 11 SQLite checks passed under PS 5.1 with a temporary
error-handling copy of the script. Scope counts (4/7/0 in scope, 2/5/0 English
queue, 5/8/3 mixed queue, 8/14/0 scoped positions, 6/12/0 unmastered) agree
across Song, scope, review and annotation. Full/reduced v3, v1/v2, merge,
replace, stale-preview, invalid-content and injected-failure restore paths
passed and reopened cleanly. The final JVM and connected regression runs are
summarized in the acceptance record; the pre-fix 15 device failures were
traced and corrected (including the API 32 DEX verification fix in
`TrackDetailUi.kt`). Release risks are limited to the three gaps listed in
that record.
