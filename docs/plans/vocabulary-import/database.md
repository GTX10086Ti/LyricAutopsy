# V1.3 database implementation guide

The [approved product spec](spec.md) defines behavior. This guide translates it into a proposed Room v15 design for the implementation agent. The checked-in Android database remains v14. Use the identifiers below consistently across Room, import preview, review, backup and tests.

| Start here | How to use it |
| --- | --- |
| [Room v14 export](../../../app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/14.json) | Actual baseline at `dd487ca`, identity hash `957be0ce1a552f0566be0ccf0953a6e2`. |
| [Migration 14 → 15](migration-14-15.sql) | Exact DDL for seven new tables and two secondary indexes. No changes to existing tables. |
| [Study projection](study-projection.sql) | Executable reference query shared by counts, queues, markers and annotation filters. |
| [Verification script](verify-migration.ps1) | Loads the exported v14 entities and indexes into SQLite in memory, inserts examples and exercises both SQL files. |

## 1. What belongs together

The join key for a headword is **(language, normalizedForm)**, abbreviated K below. K can exist in a dictionary, a group or a learning record independently. That is why there is no foreign key between these three owners. A single song occurrence establishes a learning record. A dictionary lookup or membership import never does. See [ADR 0001](../../adr/0001-separate-reference-data-from-study-records.md).

```text
vocabulary_entries (K) ──1:N── vocabulary_senses (K, senseOrder)
vocabulary_groups (language, groupKey) ──1:N── vocabulary_memberships (language, groupKey, normalizedForm)
vocabulary_language_state (language)

lexemes (id, externalUuid, UNIQUE K)
  ├── 0..1 lexeme_study_preferences
  ├── 0..1 user_lexeme_content and 0..N user_overrides
  ├── 0..1 review_states and 0..N review_events
  └── 0..N occurrences ── lyric_lines ── lyric_versions ── 0..N pending_lexeme_extractions
```

A context belongs to the active version only when both `track_lyric_state.trackId = lyric_lines.trackId` and `activeVersionUuid = lyric_lines.versionUuid`. Backups preserve every version. A learning record with no active occurrences stays reviewable. A dictionary entry with no learning record has no schedule, rating or study preference. A group-only headword may have neither a dictionary entry nor a learning record.

### Room contract

Mirror [the DDL](migration-14-15.sql) exactly, including index names, key order, nullability, SQL defaults and deletion actions. Use Kotlin String for TEXT, Long for local IDs and revision counters, Int for sense order and Boolean for selected (0/1). Domain checks below belong in the shared writer and restore validator. The DDL enforces uniqueness and foreign keys.

| New table | Required behavior |
| --- | --- |
| `vocabulary_entries` | One imported head per K. Preserve a trimmed display spelling. Store a folded `searchKey` for indexed prefix lookup. Distinct headwords can have the same search key. No file URI, filename or import-specific ID. |
| `vocabulary_senses` | Ordered children of K. Zero-based `senseOrder` is local display order, never a portable sense ID. Keep meaning, part of speech and pronunciation paired. Allow a head with zero senses for recognition. Delete children with the entry. |
| `vocabulary_groups` | Identity is (language, groupKey). Normalize the label by trimming, collapsing whitespace and lowercasing with Locale.ROOT. Keep the display spelling. Offer preset names in the UI and persist on first use, including selection before any import. No implied memberships. |
| `vocabulary_memberships` | One row per (language, groupKey, normalizedForm). The group owns the row. Its reverse index supports the scope test by K. Clearing a group deletes only its members. Deleting the group cascades to those same members. |
| `vocabulary_language_state` | At most one row per language. Absent means scope `ALL`, revision 0. `SELECTED` plus zero selected groups is an explicit empty scope. Persist mode and selected flags together. Keep selections while temporarily in ALL. Increment `dictionaryRevision` once per affected language per committed dictionary change, including removal and restore. Never reset it on removal or import it from another device. |
| `lexeme_study_preferences` | Sparse, keyed by `lexemes.id`. Store `FORCE` or `IGNORE`. Returning to `FOLLOW` deletes this row alone. Preserve familiarity, visibility and schedule. |
| `pending_lexeme_extractions` | One outstanding **first** pass per newly created (versionUuid, language). The version owns the row. Completed, upgraded and restored snapshots have no pending row. Zero hits is a valid completed result. See section 5. |

Reuse `user_overrides` with its existing unique (lexemeId, field) and `updatedAt`. Extend `UserOverrideField` from MEANING to MEANING, IPA (en only), READING (ja only). Reset by deleting one field. Preserve `user_lexeme_content.familiarity` (UNKNOWN, LEARNING, KNOWN), hidden, notes, tags and review tables unchanged. Do not encode group membership in tags. Keep the marker switch in app preferences, default on. It never participates in eligibility.

### Upgrade and fresh install

1. In [LyricAutopsyDatabase](../../../app/src/main/java/com/lyricautopsy/app/data/LyricAutopsyDatabase.kt), register the seven entities and their DAOs. Set version 15 only if still free. Implement `LyricAutopsyMigrations.MIGRATION_14_15` and register in `DatabaseModule` and migration test builders alongside earlier steps. Generate and commit Room's 15.json during implementation. Never edit the identity hash manually.
2. Run each DDL statement separately in the upgrade transaction. No nested BEGIN, destructive fallback, FK toggle, re-tokenization or data copy. Missing rows supply all defaults for both fresh and upgraded libraries. Validate with `PRAGMA foreign_key_check`, fail on any row. App startup must respect the pending-work rule in the same release.
3. Open a populated v14 via Room and compare with a fresh v15. Keep Song, version, occurrence, clip and lexeme IDs, external UUIDs, notes, overrides, familiarity, review history and due times unchanged. A different queue count can be correct because future and mastered-new cards are filtered now.

## 2. Module interfaces and order of work

Paths below are relative to [the app package](../../../app/src/main/java/com/lyricautopsy/app). Names in the middle column are proposed operations. Existing code is in the right column. Keep SQL and policy out of Compose.

| Module | Interface and invariant | Existing integration points |
| --- | --- | --- |
| Vocabulary import | `preview(file, mapping, uses) → plan`, `apply(plan, skipInvalid) → summary or stale`, `clearGroup`, `removeDictionary`. Exactly the accepted plan commits. | `fileimport/`, `data/LyricAutopsyMigrations.kt`, `data/DatabaseModule.kt`, `LyricAutopsyApp.kt` |
| Lookup | `observeEntry(K)`, `search(query)`, `correct(lexemeId, field, value?)`. Return effective fields with provenance, alternatives, groups and active contexts. | `data/LexemeDao.kt`, `data/UserContentDao.kt`, `usercontent/UserContentRepository.kt`, `search/SearchDao.kt`, `search/SearchRepository.kt`, `review/ReviewDetailAnswer.kt` |
| Study scope | `setScope(language, mode, keys)`, `setPreference(lexemeId, choice)`, `observeScope`, `startSession(languages, now)`. Share one eligibility calculation. | `LexemeDao.observeDueCounts/observeNewCounts/observeLexemeEntries`, `review/ReviewHomeScreen.kt`, `ReviewQueueState.fromEntries`, `library/TrackDetailUi.kt`, `ExternalAnnotationPrompt.kt` |
| Recognition | `finishInitialPass(trackId, versionUuid)`, `previewChanges(targets)`, `applyChanges(plan)`. Automatic callers can consume only explicit pending work. | `data/TrackDao.kt`, `library/LyricVersionManagement.kt`, `lexicon/LibraryLexemeBackfill.kt`, `lexicon/LexemeExtractionService.kt`, `LexemeDao.upsertLexemesForVersion` |
| Portable data | Include new records in one consistent export snapshot and the existing verified restore transaction. | `migration/MigrationPackage.kt`, `MigrationManifestCodec`, `MigrationDataSummary`, `MigrationPackageAssembler`, `MigrationPackageVerifier`, `MigrationImportReader`, `MigrationImportMerge`, `data/MigrationImportDao.kt` |

Implement schema and identity first, then transactional import and lookup, then scope and recognition. Update backup before releasing any new persistent user data. Test each through these interfaces.

## 3. Import and field resolution

### One identity function

- Accept `en` and `ja` through `SupportedLanguage`. Use the file default only for a missing language. A bad explicit tag, empty headword or incompatible pronunciation is a row error. Use the same headword conversion for dictionary rows, group-only rows and new imported recognition candidates.
- English uses `EnglishLanguagePack.normalize` after trimming and collapsing whitespace in phrases. Preserve the existing apostrophe and case normalization. Do not pass a dictionary head through lyric lemmatization (`saw` stays `saw`).
- Japanese uses NFKC on spelling. Resolve a matching **head spelling** to the existing pack's canonical spelling, including half-width forms. For new heads keep the NFKC spelling. Use `JapaneseLanguagePack.normalize` for search and matching candidates only. The current extractor stores `TokenSpan.lemma`, which can be katakana even when the search key is hiragana. Never use a pronunciation as a kanji identity or silently rewrite existing K. An ambiguous match needs confirmation or stays unresolved.
- Search folding is non-unique. Preserve separate K values and never merge by folded spelling alone. Local joins use IDs. Portable learning references use `lexemes.externalUuid`. Keep the existing UUID when a new occurrence matches K.

### Plan and commit

1. Read the picker content during the grant, outside Room. Parse UTF-8 with optional BOM, quoted separators, escaped quotes and multiline records. Track original row numbers. Preserve the exact parsed snapshot for confirmation. A remap invalidates the old plan. Large files can use a temporary app-private spool deleted on cancel, success or failure.
2. Group accepted rows by K before counting. A group-only file with one headword column needs a destination group. A combined import can update both uses. Invalid rows contribute to neither. Separate input row totals, unique headword totals and membership additions. Preview the actual old/new values, alternatives, rejected rows and rows needing confirmation. An ambiguous row cannot be auto-bound by skipping validation.
3. Within K, trim empty fields to absent. Collapse exact duplicate sense tuples in input order. A head-only update preserves all senses. For one existing sense, patch its supplied nonblank fields. If several incoming senses are supplied, keep each distinct tuple. For multiple old senses, match exact tuples first, then only an unambiguous compatible sense (such as a unique matching part of speech and reading). Show ambiguous replacements for confirmation, retaining unresolved old senses. Never assign a meaning to a different reading just because row order changed. Preserve omitted fields on the matched tuple. Show any replacement explicitly, keep unmatched alternatives, then deduplicate and assign stable display order. Replaying the same file must be a no-op.
4. Include dictionary revisions and the relevant prior group/member and conflict values in the plan. Recheck them inside the write transaction. Stale input returns a fresh-preview requirement with zero writes. Never reopen a possibly changed picker URI at confirmation. Validate any requested skip of rejected rows before applying.
5. Insert missing heads, update changed fields, replace only that head's resolved child list when different, insert missing groups and union memberships. Use update or insert with explicit conflict handling. SQLite REPLACE on a parent can delete children. Retain absent heads and memberships. Bump affected revisions only on change. Commit all languages and both uses together. Failure rolls everything back. Chunk bound lists for Android SQLite and keep parsing and file I/O outside the transaction.
6. Dictionary removal deletes `vocabulary_entries WHERE language = ?` and cascades only to senses. Clearing a group deletes its memberships. Neither operation deletes lexemes, clips, occurrences, overrides, preferences, tags, ratings or schedules. Explicit group clearing and a later import are separate user actions.

### Reads and search

For each field select the first nonblank value and its source in order **correction → built-in → imported → missing**. Use the first applicable ordered imported sense for a summary, and show the full paired tuples in details. Use built-in pack lookup by headword when there is no learning record. Resolve cards even with zero contexts. Keep generated contextual meanings scoped to their occurrence. A dictionary-sourced occurrence gloss is a fallback to the effective headword meaning, never an override of a correction.

Keep imported fields out of `lexemes.baseMeaning/ipa/reading/partOfSpeech` and `occurrences.contextualMeaning`. Those existing fields hold built-in or original snapshot values. Audit `refreshLexemeDictionaryFields` so recognition cannot copy imported data into these columns or clear stored values through a null refresh. The overlay makes removal and dictionary-free backups reversible. Observe the overlay in lookup, song cards, search, revealed review answers and existing vocabulary exports. Leave recall clue-free.

For dictionary prefix candidates query each language by indexed `searchKey >= :prefix AND searchKey < :nextPrefix` (binary order, exclusive Unicode successor, omit upper bound when none). Keep existing search paths for lyric forms, readings, meanings, notes and tags. Combine lexical hits by K, including dictionary-only rows with nullable lexeme ID. Compute active context using EXISTS over occurrences and the active-version join. Stable-partition only the vocabulary slots of `rankResults` by context presence. Preserve default rank within each set and the order of other result types. Page after applying context priority so dictionary-only results cannot hide a song match. Never load every sense or execute one context query per row. The detail route accepts K, lists all active song passages and disables unavailable playback without hiding lookup.

## 4. Study projection and consumers

Use [study-projection.sql](study-projection.sql) as the single policy expression. Bind one epoch-millisecond `:now` per snapshot. For Room, share the SQL as a compile-time constant or equivalent checked projection. Restrict by requested language or current Song IDs at the query seam. No persistent view or SQLite clock is required. Never filter the stored queue's detail reader by live scope.

| Consumer | Selection |
| --- | --- |
| Scope preview and Song count | `inScope = 1`. For a Song join active lines and count distinct lexeme IDs. Count a repeated word once. A scope preview evaluates the proposed selection without persisting it. |
| Study underline and 尚未掌握 | `marked = 1`. Join every matching active occurrence. The visual switch only suppresses rendering. |
| 当前学习范围 | `inScope = 1`, including mastered words. Send original sung forms and repeated positions. Never send labels, ratings or notes. Empty means no export. |
| Daily counts | Sum `isNew` and `isDue` by language, zero-fill empty requested languages. The non-null `review_states.dueAt` distinguishes a scheduled card from a missing state. |
| SINGLE and MIXED | Use exactly `isNew = 1 OR isDue = 1` for the requested languages. Keep existing `ReviewQueueState.fromEntries` ordering. Apply the same instant to counts and selection when starting a session. |
| Search, manual listening and lookup | Independent of scope and familiarity. Preserve hidden-list behavior separately. |

Example at time 100 with only IELTS selected. An unreviewed hidden IELTS word is new and marked. An unreviewed KNOWN word is neither. A FORCE word due at 101 is in scope and waits. A KNOWN word due at 100 in IELTS is due without a marker. IGNORE excludes even a due word from automated review. Multiple groups cannot duplicate a card because membership uses EXISTS.

Persist scope mode and all selected keys for one language atomically. If a proposed group has disappeared, refresh the preview before saving. Recompute visible counts and markers immediately. Freeze IDs, current question, provisional rating and completed IDs throughout an active session, including recreation. Only normal advancement writes a review event and state. Keep the existing scheduler and history untouched by imports and settings changes.

## 5. Recognition and occurrence safety

See [ADR 0002](../../adr/0002-require-confirmation-for-lexeme-re-extraction.md). The current app calls extraction at startup, import, version activation and detail open. Existing `insertOccurrences(IGNORE)` cannot correct a changed end offset. Re-running today's extractor on every open would undo cancellation or recreate a removed hit.

### First pass

- Insert one pending row for each supported language of the confirmed original lines inside the same transaction as a **new** version. Cover first Song import in `TrackDao.persistIfAbsent` and add/reparse in `LyricVersionManagement`. Switching to an existing version, restoring, upgrading or importing a dictionary creates no work. Never infer pending work from a zero count. An old version with no hits can use explicit re-extraction.
- Startup, detail and activation calls first check pending status. Read the active version, original lines, pack readiness and dictionary revision for each pending language. Tokenize outside the writer. Apply ready languages only, rechecking pending status, track/version ownership, active version, input validity and revisions in the transaction. On success delete the processed pending rows in that transaction, even for zero hits. A missing pack or interrupted write leaves its work retriable. A second concurrent caller finding no pending row does nothing.
- Use the original line's language and `normalizedText` with half-open UTF-16 offsets. Preserve the mapping to original offsets while normalizing candidates. Use pack rules for known forms and confirmed imported headwords for additional exact matches, including longer Japanese matches. Pure group lists supply no candidates. Preserve stop-word and phrase rules. Do not infer a conjugation or homograph from reading alone. For ambiguous overlaps retain the existing binding or skip a new uncertain hit and report it.

### Explicit re-extraction

1. Snapshot selected Songs' active version UUIDs, line keys, language, text, pack versions, dictionary revisions, current spans and affected links. Present additions, replacements, removals, ambiguous spans and affected clips. Restrict changes to processed original lines. Unavailable languages and unresolved spans keep their previous hits.
2. Compute the diff by (versionUuid, lineKey, K, utf16Start, utf16End, surface). Check that the original substring matches. Keep identical occurrence IDs and context data. Treat a changed end, surface or head as a replacement even if the current unique key (lexemeId, lyricLineId, utf16Start) is unchanged.
3. On confirmation revalidate the entire preview in one transaction, including clip links and the active versions. A changed input aborts with a stale preview. Resolve lexeme IDs by K and create only genuinely new encountered records. Delete only confirmed obsolete occurrences before inserting replacements. Do not delete their lexemes. Unchanged IDs keep their links. For removed hits let the existing clip FK set occurrenceId to NULL. Never silently move the clip to a new meaning or span.
4. Preserve line IDs, grammar, translations, inline ranges, line timings, clip text, offsets and absolute intervals. Keep old notes, ratings, corrections and schedules on their own K. Consume any corresponding pending initial work in the same commit. Cancel and failure leave the previous snapshot intact. Repeating the accepted diff yields no additional rows.

## 6. Backup and restore

Room version and portable format versions are independent. Proposed full-package **v3** appends the following required JSON array sections to `MigrationSections.ALL_V2` in order. Keep v1 and v2 lists, checksums, defaults and decoding unchanged. Audit comparisons like `schema == MIGRATION_PACKAGE_SCHEMA_VERSION` in `MigrationManifestCodec` so v2 continues to read versioned lyrics, hidden markers and clips when the current constant becomes 3.

| Section | Portable row, in canonical order |
| --- | --- |
| `vocabularySettings` | One per supported language, sorted by language. `language, scopeMode, dictionaryIncluded`. A false flag distinguishes an omitted dictionary from a deliberately empty one. |
| `vocabularyGroups` | `language, groupKey, displayName, selected`, ordered by (language, groupKey). Include empty persisted groups. |
| `vocabularyMemberships` | `language, groupKey, normalizedForm`, sorted by this triple. Unmatched memberships are valid. |
| `vocabularyEntries` | `language, normalizedForm, displayForm, senses`, ordered by K. Each sense stores nullable `partOfSpeech, meaning, ipa, reading` in display order. Rebuild searchKey locally. Omitted languages have no entry rows. |
| `studyPreferences` | `lexemeUuid, preference`, ordered by UUID. Export effective FOLLOW as well as FORCE and IGNORE for each exported learning record so replacement can reset a preference. Resolve the UUID to a local ID before applying. |

Keep IPA and READING alongside MEANING in the existing full-package `userContent.overrides` array. Preserve entries that have only a correction. Verify language/field combinations. The standalone `usercontent/UserContentExport.kt` format has a separate version and a meaning-only contract. Do not let a new pronunciation overwrite its meaning when collecting overrides. Keep legacy transfers field-scoped and preserve unrepresented fields. A single-Song transfer must not reset global vocabulary, study preferences or other-language choices.

- **Export.** Include reference data by default. Always export scope, memberships, preferences and corrections. Preserve the underlying built-in values in lexeme and occurrence rows. Export neither derived effective values nor picker paths, local IDs, revisions or pending jobs. Capture a consistent snapshot. Resolve or surface incomplete initial passes before snapshotting so a partially processed version cannot masquerade as complete. Update section counts, hashes, canonical order, summary validation and UI disclosure together.
- **Validate.** Reject duplicate portable keys, unsupported modes, dangling group references, orphan preferences, incompatible fields, checksum/count mismatch or dictionary data contradicting an omission flag. Keep both existing blocking lexeme conflicts (same UUID with different K, or same K with different UUID). This rule applies to package restore. CSV/TSV updates have no external learning UUID.
- **Apply.** Extend the existing `MigrationImportDao.applyImport` transaction. Restore lexemes before preferences and corrections, groups before members. MERGE keeps local conflicts, unions memberships and fills missing records. Preserve the local scope and selected set when configured, so new groups cannot silently broaden a learner's choices. On an empty destination adopt the incoming set. REPLACE adopts the included language's group snapshot, scope and represented preferences, replacing only included dictionaries. Never clear a dictionary flagged omitted. In both modes preserve unrelated records and existing version/clip protections. Increment local dictionary revisions only for changed contents. Repeated restore is idempotent.
- **Old packages.** Absence of v3 sections never issues a delete. Fresh v1/v2 restores use ALL, FOLLOW and no imported data. During restore into an existing library retain local vocabulary settings. Keep older unknown-version rejection strict.

## 7. Verification handoff

From the repository root with PowerShell 7 and sqlite3 on PATH, run

```powershell
pwsh -NoProfile -File docs/plans/vocabulary-import/verify-migration.ps1
```

The script uses only disposable in-memory databases. It checks v14 rollback, populated upgrade, due-time equality, hidden and mastered states, overlaps, no automatic enrollment, empty selection, corrections, removal, active versions, clip protection and expected constraint errors. It exercises SQL directly. The script's temporary study view binds a fixed instant and is not part of the migration.

The implementation agent still needs these checks before release.

- Extend [Migration13To14Test](../../../app/src/androidTest/java/com/lyricautopsy/app/data/Migration13To14Test.kt) with a sibling populated 14 → 15 test, a multi-hop upgrade, fresh-install parity and reopen validation. Test production builders and generated Room metadata.
- Use real repositories to parse quoted multilingual files, repeat partial updates, preserve multiple senses and learner overrides, cancel and fail mid-write. Test a large dictionary and inspect the prefix and membership query plans. Verify `ha` puts `happy` with lyrics ahead of dictionary-only `habit` after paging and version switches.
- Exercise both review modes, a pending judgment during a scope change, a blank selected set and the same spelling across languages. Cover the four rows of the [eligibility table](spec.md#study-eligibility).
- Confirm `心` → `心臓` on one version. Cancel, restart, switch, remove the dictionary and repeat. Include a same-start changed end, a missing pack, a zero-hit first pass and a stale confirmation. Check live and snapshot clip links separately.
- Round-trip v3 with and without dictionaries through both restore modes, including an IPA-only correction, unencountered membership and empty groups. Use actual v1/v2 fixtures. Verify ignored fields and missing sections never erase local data.
