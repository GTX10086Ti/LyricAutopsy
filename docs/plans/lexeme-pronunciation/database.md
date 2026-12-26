# V1.4 · Room v16 database design

[Approved behavior and UI](spec.md) · [Executable SQL delta](migration-15-16.sql) · [SQLite verification](verify-migration.py) · [Resource contract](resource-packs.md) · [Delivery order](implementation.md)

**Implementation reference · 2026-12-27.** Apply the complete delta once in V1.4.1. The Android app still uses [Room v15](../../../app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/15.json). The SQL defines column types, defaults, foreign keys and index names. This document defines the write transactions, portable identities and queries. Keep the Room version (16), backup version (4) and resource format (1) independent.

## What the A layout reads

The lyric reader loads the current line's occurrences in UTF-16 order, then fetches its distinct lexemes by ID. Show each lexeme once in order of first appearance. Preserve every occurrence ID for the reassignment action. Two different `生` cards stay separate even when both show `なま`. The waveform, current line, playback state, chooser expansion and pending playback token stay in existing player or screen state.

| UI action | Read or write |
| --- | --- |
| Render a compact card | Return target identity, display form, effective reading, short gloss, flag, playable count and preferred playable recording. Use the same projection in search and details. |
| Tap a speaker | Re-resolve for that identity against current availability. With no match show **暂无发音**. Only a prepared latest request can take over playback. No database write. |
| Expand **选择发音** | At least two playable options. Load complete ordered rows with label, source, duration and explicit star. A preview has no write side effects. |
| Open **管理发音** | Always reachable in detail. Include missing personal files and disabled or absent preferred sources as unavailable, separate from playable choices. |
| Reveal an answer | Load pronunciation only after reveal. Before reveal expose just the normal prompt and `recallCue`. No playback or rating on reveal. |
| Change default recognition | Affects future occurrence creation for that headword. Leaves the speaker preference and all existing links alone. |

## Persistent model

Two existing tables change. Six new tables cover installed resources and sparse personal state. A normal pack import inserts zero lexemes, targets, links and review rows.

```mermaid
erDiagram
    lexemes ||--o{ occurrences : identifies
    lyric_lines ||--o{ occurrences : contains
    occurrences o|--o{ practice_clips : anchors
    lexemes o|--o| pronunciation_targets : annotates
    lexemes o|--o{ pending_pronunciations : suggests
    pronunciation_targets ||--o{ pronunciation_links : owns
    pronunciation_recordings ||--o{ pronunciation_links : supplies
    pronunciation_packs o|--o{ pronunciation_recordings : distributes
```

| Table | Identity and responsibility |
| --- | --- |
| `lexemes` | Local `id`, portable unique `externalUuid`. Add `learnerCreated`, `recallCue` and nullable `recognitionDefault`. The original columns hold the creation snapshot or the refreshable extracted values. |
| `occurrences` | Preserve `id`. Add `manuallyAssigned` and a migration-only `legacySpanSlot`. Normal rows are unique per line and exact range. |
| `dictionary_package_receipts` | Last applied standard dictionary edition and post-merge revision for each `(language, packageId)`. No FK to audio or individual senses. |
| `pronunciation_packs` | One logical pack per `packUuid`. Standard packs also have unique `(language, packageId)`. Priority, enabled state and active file generation belong to the pack. |
| `pronunciation_recordings` | One managed recording per `recordingUuid`. A nullable pack FK separates personal files from pack recordings. Store metadata and an app-relative path. Audio bytes live in app storage. |
| `pronunciation_targets` | One row per touched lexeme or dictionary head. Holds the independent flag and reading note. Unannotated automatic matches need no target row. |
| `pronunciation_links` | One row per target and recording for personal attachments, confirmed pack assignments or explicit stars. Label overrides and order belong to this pair. |
| `pending_pronunciations` | One `requestUuid` per saved request with literal selection, language and optional source snapshot. The optional lexeme FK becomes null on deletion. |

Continue using `review_events`, `review_states`, `user_lexeme_content`, tags, `user_overrides` and `lexeme_study_preferences` by local lexeme ID. Keep `vocabulary_entries`, `vocabulary_senses` and `vocabulary_memberships` keyed by language and normalized headword. Keep `pending_lexeme_extractions` exclusively for existing extraction work. The dictionary receipt has no edge in the diagram because V1.3 merges text into one dictionary per language.

### Storage conventions

- Use the existing headword normalization for each language. For matching, trim and NFC-normalize the effective kana or IPA on both sides. Empty means SQL `NULL`. Preserve the original written reading. Avoid automatic script conversions or pronunciation guesses.
- Use existing epoch-millisecond timestamps, `Long` for IDs, byte counts and durations, and stable text UUIDs for transfer. Generate fresh UUIDs only on creation. Reject a UUID reused for an incompatible object.
- Room must generate identical schemas on fresh and upgraded databases. Mirror SQL defaults with `@ColumnInfo(defaultValue = "0")` or `"1"` as appropriate. Ordinary booleans are 0/1. Model `recognitionDefault` and `preferred` as nullable integer markers. Write **1 or NULL only**. SQLite's unique indexes permit multiple NULLs. A zero creates a second constrained value. Reject it in every writer and backup reader.
- Put cross-table and conditional validation in the same transactional writer used for UI edits, extraction, imports and restore. The schema enforces keys, uniqueness and FK actions. The writer enforces valid marker values, at least one recognition default per nonempty group, legal link kinds and compatible languages. Avoid migration-only triggers or constraints that fresh Room installs would lack.

## Identity, creation and lyrics

### Recognition and edits

1. Replace [the single-row lookup](../../../app/src/main/java/com/lyricautopsy/app/data/LexemeDao.kt#L250) with separate operations for ID, all peers, and the designated match. Within a write transaction, the first lexeme for a language and normalized headword receives `recognitionDefault=1`. Subsequent explicit creations always insert a new UUID with `NULL`. A missing default among existing peers is an invariant failure. Never use row order to choose a match.
2. On creation write the confirmed `displayForm`, `normalizedForm`, `partOfSpeech`, `baseMeaning`, `ipa` or `reading` and `learnerCreated=1`. Use the current valid provenance or NULL. Store only a user-written cue. Insert the selected `FORCE` or `IGNORE` preference and any requested personal attachments in that transaction. `FOLLOW` deletes just the preference row. A copied sense does not depend on a later `senseOrder`.
3. Guard [dictionary refresh](../../../app/src/main/java/com/lyricautopsy/app/data/LexemeDao.kt#L610) with `learnerCreated=0`, including re-extraction. For self-created rows resolve `MEANING`, `IPA` or `READING` overrides over the saved values, including original blanks. Reset deletes the corresponding override. Extracted rows keep correction → built-in → imported precedence. Reuse this resolver in search, display, review and pack matching.
4. Change the recognition default by validating the intended peer and expected current UUID, clearing the old marker to NULL and setting the new one to 1 in one transaction. Verify exactly one selected row before commit. Never use `INSERT OR REPLACE` on parents because it may cascade-delete history and clips.

```sql
-- One result for a known headword. The same index prefix also serves peer lookup.
SELECT id, externalUuid, learnerCreated FROM lexemes
WHERE language = :language AND normalizedForm = :head AND recognitionDefault = 1;

-- Expect zero rows after migration, restore and each write affecting membership.
SELECT language, normalizedForm FROM lexemes
GROUP BY language, normalizedForm
HAVING SUM(CASE WHEN recognitionDefault = 1 THEN 1 ELSE 0 END) <> 1
    OR SUM(CASE WHEN recognitionDefault IS NOT NULL AND recognitionDefault <> 1 THEN 1 ELSE 0 END) > 0;
```

### Occurrence identity and deletion

Local range identity is `(lyricLineId, utf16Start, utf16End)` in `lyric_lines.normalizedText`, with an exclusive end. The portable key resolves song UUID, version UUID and line key first, then the same range. Verify the matching original text and surface. Never derive offsets with SQLite `length` or `substr` for supplementary characters. Use Kotlin UTF-16 offsets. Distinct repetitions of the same word stay distinct.

V15 permits different lexemes at the exact same span. A plain unique range index can break upgrades. The SQL keeps the first existing slot at 0 and gives only additional pre-existing rows their old ID as `legacySpanSlot`. This retains all IDs and clip references. Fresh writes always use 0. If a span has any exceptional row, protect the whole group from automatic reassignment or insertion. Treat it as an unresolved overlap in the existing preview. Do not select a winner by ID. Preserve each surviving anchor until an explicit resolution, then return a sole survivor to slot 0. Never use slots to accept a new conflicting backup assignment.

For a clean reassignment, check that the target has the same language and normalized headword, the source version and previewed range still match, and no competing assignment exists. Update exactly one row or roll back and re-preview. Preserve its ID, range, time, text and clip references. Invalidate any stale dictionary gloss derived from the old lexeme. Keep independent contextual content.

```sql
UPDATE occurrences
SET lexemeId = :toId, manuallyAssigned = 1,
    contextualMeaning = CASE WHEN provenance = 'DICTIONARY' THEN NULL ELSE contextualMeaning END,
    provenance = CASE WHEN provenance = 'DICTIONARY' THEN NULL ELSE provenance END
WHERE id = :occurrenceId AND lexemeId = :fromId
  AND lyricLineId = :lineId AND utf16Start = :start AND utf16End = :end
  AND surface = :surface AND manuallyAssigned = :expectedManual;
```

Protect manually assigned spans during [re-extraction](../../../app/src/main/java/com/lyricautopsy/app/lexicon/ReextractionPreview.kt). Changing or removing one requires explicit confirmation. On deletion enumerate all versions without the active-version filter, show affected links, personal data and history, then re-read the preview in a transaction. For a learner-created entry, perform the selected reassignments or explicitly delete the confirmed occurrence rows. `practice_clips.occurrenceId` then becomes NULL on unlink while the clip and timing survive. If peers remain and the deleted entry was default, transfer the marker to the chosen successor. Verify no links remain before deleting the lexeme. Reclaim unreferenced personal files after commit.

## Pronunciation and search

### Ownership and links

Create a target on the first personal write. For a lexeme set `lexemeId` and leave `dictionarySource` NULL. Validate the copied language and headword against the lexeme. For dictionary-only entries set `lexemeId` NULL and use `BUILTIN` or `IMPORTED` plus language and normalized headword. The display form is a snapshot for detached results. The dictionary identity denotes a reference head across releases, independent of mutable sense order. Recheck the source by lookup. If it disappears, keep the target and show **原词典已移除**. Reconnect only an unambiguous returning reference. Choosing to create or associate a learning entry is explicit. Move the selected data in one transaction, previewing competing notes, stars and links before merging. Never broadcast to peers.

| `kind` | Recording constraint | What happens on unstar |
| --- | --- | --- |
| `PERSONAL` | `packUuid IS NULL`. The learner chose this file. The spoken content may differ from the written reading. | Clear the marker, keep the attachment, custom label and order. |
| `CONFIRMED` | A pack file explicitly assigned to this language and headword after ambiguity. Eligible only while that pack is available. | Clear the marker, retain the confirmation. |
| `AUTO_STAR` | An ordinary eligible pack match explicitly starred by this target. Always requires `preferred=1`. | Delete the link. Automatic matching continues without it. |

Change a star by removing the old `AUTO_STAR` or clearing the prior marker before setting the new one in a single transaction. Never delete a manual link merely to change preference. Assigning a star to a suspended source's replacement replaces the old preference. A tap, failed playback, fallback or preview never writes a preference. When replacing a personal file on one target, create or reuse the new asset, copy this attachment's metadata and star, and remove only the old pair. Check conflicts if the new pair already exists. Do not rewrite shared bytes.

### Lookup and ordering

Batch visible targets and their links by ID. Run the pack query for each visible language with distinct headwords in bounded chunks, below the device bind limit. Group by target in memory. Avoid loading the entire pack, one query per row, or a join of every occurrence × sense × recording.

```sql
SELECT p.priority, p.language, p.packUuid, p.generation,
       r.recordingUuid, r.normalizedForm, r.readingKey, r.label,
       r.sourceOrder, r.durationMs, r.relativePath
FROM pronunciation_packs AS p
JOIN pronunciation_recordings AS r ON r.packUuid = p.packUuid
WHERE p.language = :language AND p.enabled = 1 AND p.generation IS NOT NULL
  AND r.normalizedForm IN (:heads) AND r.relativePath IS NOT NULL;

SELECT l.targetId, l.kind, l.customLabel, l.sortOrder, l.preferred,
       r.recordingUuid, r.label, r.durationMs, r.relativePath,
       r.packUuid, r.normalizedForm, r.readingKey, p.enabled, p.generation, p.priority
FROM pronunciation_links AS l
JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
LEFT JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
WHERE l.targetId IN (:targetIds);
```

1. Exclude missing or unusable media and disabled or omitted packs. Resolve the effective reading per target. A labelled recording with a matching reading is eligible. With a blank target reading, use labelled pack candidates automatically only if all eligible labelled voices agree on one distinct reading.
2. For an unlabelled recording follow [the matching table](resource-packs.md#matching-a-recording-with-no-reading). Consult all known readings for that headword, including peers outside the current page and relevant dictionary senses. Keep ambiguity pending until explicit confirmation. Recompute eligibility when the dictionary, correction, peers or pack state changes.
3. Union eligible matches, explicit confirmations and personal attachments by `recordingUuid`. A stored `AUTO_STAR` never bypasses eligibility. Sort personal rows by `(sortOrder, recordingUuid)`, then pack rows by `(priority, packUuid, sourceOrder, recordingUuid)`, lower first. Resolve the speaker to the single eligible preferred link or the first available row. Never persist a fallback. Return the distinct playable count to layout A.
4. Search by lexeme ID. Replace [headword-based collapse](../../../app/src/main/java/com/lyricautopsy/app/search/SearchRepository.kt#L160) and audit [dictionary joins](../../../app/src/main/java/com/lyricautopsy/app/search/SearchDao.kt) for multiplicative results. Deduplicate only repeated hits for the same identity. For **发音存疑**, start from `pronunciation_targets WHERE flagged=1`, including missing sources. Apply an optional text filter after resolving the correct display values. Clearing a flag preserves the note and other state.

### Pending requests

Save the original selection independently of any normalized form. Source song UUID, version, line key and context are snapshots, so deletion of a song cannot remove the request. Do not deduplicate by spelling. Export language and literal selection with ordinary CSV quoting. After validating staged media, recheck `requestUuid` and the selected target, create the entry if requested, attach the file, and delete exactly that request in the **same transaction**. A stale request, failed import or cancellation leaves the prior database and user files intact.

## Package updates and storage recovery

Keep removable pack files under an immutable app-generated generation directory and personal files under unique managed paths. Store paths relative to the private pronunciation root. A NULL `relativePath` means omitted media, not permission to open the original document. A NULL pack `generation` means the pack is absent. Retain its enabled preference and priority. Derive logical storage totals from distinct installed recording rows. Count staged bytes separately for peak disk needs.

| Input | Reconciliation key | Preserve the existing recording UUID when |
| --- | --- | --- |
| Standard ZIP | `(language, packageId)` and manifest `recording_id` as `sourceId` | The same source ID has the same normalized headword and reading key, including NULL equality. Changes to label, file path or encoded bytes alone are allowed. |
| Simple ZIP | Selected logical pack UUID. Generate one on initial install. Store NULL `packageId`, `version` and `sourceId`. | The content digest, language, normalized headword and reading identify exactly one old and one new file. A rename alone is insufficient. |
| Personal file | App-generated recording UUID, NULL pack and source ID. | The learner explicitly reuses a managed file. A matching digest alone never creates a new binding. |

For a repeated simple ZIP, compare its complete normalized inventory, including multiplicity, with installed packs during preview. Offer a no-op for an exact repeat and require an explicit target for replacement. When a recording changes identity, allocate a fresh UUID. Never reuse a preference by row position.

1. **Preview.** Use the [ZIP validation rules](resource-packs.md#preview-commit-and-recovery). Keep accepted rows and their proposed identity mapping separate from live data. Count distinct previously playable recording UUIDs with no compatible accepted successor after skips. Show losses and require confirmation. For a standard dictionary, compare its receipt and `vocabulary_language_state.dictionaryRevision`. A changed revision requires fresh comparison against current content. A receipt only proves a past application. Leave previously applied text unchecked on a repeat, including when enriched by another import.
2. **Stage.** Stream into a fresh private directory. Verify byte counts, content, duration and readability. Finish promotion to a unique final path on the same filesystem before publishing any SQL references. Serialize file publication and cleanup so a concurrent sweep cannot delete uncommitted files.
3. **Commit.** In a Room transaction revalidate the expected local revision, pack generation, relevant preferences and preview. Abort stale plans. Apply only selected dictionary changes via the existing writer. Record its resulting revision, including a successful no-op. Leave the receipt unchanged on an audio-only import. On dictionary removal clear all receipts for the language. For audio update compatible rows in place, remove rejected or superseded rows and insert new rows. Delete conflicting obsolete source IDs before reusing them. Update pack metadata and generation together. Never delete and reinsert an entire compatible parent. Failure rolls back both parts.
4. **Cleanup.** After commit release unused generations and personal files. Serialize with import, restore and active readers. A personal recording may be deleted only when `packUuid IS NULL` and no link anywhere references it. Delete that metadata in the unlink transaction and reclaim bytes after commit. On restart compare managed files with committed paths and live generations, clean unreferenced staging and retired paths, and mark missing files unavailable. Never remove the learner's originals. No durable staging table is needed.
5. **Disable versus remove.** Disable updates only `enabled`. Explicit pack removal cascades through pack recordings and corresponding links. Dictionary receipts, personal files, other packs and learning history survive. Joint removal needs separate confirmation for the entire imported dictionary of that language.

## Backup v4 and restore

Keep explicit readers for [v1, v2 and v3](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationPackage.kt). Add v4 sections and validation with each writer. Omitted optional media or dictionary sections never clear existing content during merge.

| Payload | Portable identity and restore rule |
| --- | --- |
| Lexemes and preferences | `externalUuid` plus creation fields, origin, cue and default marker. Different UUIDs stay separate. Keep local recognition defaults on conflict and report them. For a new group from a legacy backup use its unique original entry. |
| Occurrences and clips | Resolve the portable position, then the assigned lexeme UUID and manual flag. Preserve a local manual link by default, allow explicit backup selection and reconcile the clip to the surviving occurrence ID before comparing clip data. For legacy conflicting groups match existing members by lexeme UUID as well, preserve all existing references and report unresolved collisions. Never export a local slot or row ID. |
| Targets, attachments and requests | Resolve target by lexeme UUID or dictionary source, language and headword. Include orphan snapshots, notes, flags, link kind, order, custom label, star and request UUID. Resolve local target IDs afresh. Validate that each marker, request and attachment has a valid owner or the documented nullable reference. |
| Recordings | Include personal metadata and bytes once per recording UUID by default. Allow omission of the bytes. Include optional pack media only on request. Preserve metadata for referenced omitted recordings and their parent packs so links remain valid. Never export private paths. |
| Pack identities and receipts | Map standard package identities to existing local packs and reconcile compatible source IDs before resolving links. Preserve simple pack UUIDs across restore. Keep a local installed file over an omitted copy. Reissue a receipt against the new local revision only when corresponding dictionary content was restored and validated. Otherwise require a fresh comparison. |

Read and validate the whole reference graph before mutation. Reject duplicate portable identities, incompatible reused IDs and multiple claimed defaults within a single new group. Map UUIDs to local IDs in dependency order. Apply the existing merge or replace policy in one transaction after staging selected media. Legacy backups imply no flags, personal files, cues or manual markers on newly inserted rows. During merge, preserve existing V1.4 fields missing from older payloads. A second identical restore must leave row counts, associations and recording choices unchanged.

## Migration and verification

1. In [LyricAutopsyDatabase](../../../app/src/main/java/com/lyricautopsy/app/data/LyricAutopsyDatabase.kt) add the six entities and new columns, bump to 16 and generate `16.json` through Room. Retain exports 1–15. Port the [SQL delta](migration-15-16.sql) to `MIGRATION_15_16` in [LyricAutopsyMigrations](../../../app/src/main/java/com/lyricautopsy/app/data/LyricAutopsyMigrations.kt) and register after 14→15 in [DatabaseModule](../../../app/src/main/java/com/lyricautopsy/app/data/DatabaseModule.kt#L232) and all migration test builders. Keep foreign keys enabled and consume `PRAGMA foreign_key_check` before completing the upgrade.
2. The delta retains existing row IDs, counters and child references. No audio is seeded, no lyrics re-extracted and no learning state recomputed. Update the stale uniqueness comments and all lookup, refresh, extraction, review, search, interop and backup assumptions together. Never enable destructive fallback.
3. Run `python3 docs/plans/lexeme-pronunciation/verify-migration.py` from the repository root. It recreates v15 tables and indexes in memory from Room's exported SQL, applies the reference delta with rollback and retry, and exercises shared files, same-headword defaults, duplicate spans, clip preservation, pending requests and 8,000 synthetic pack rows. It does not touch the app database.
4. For implementation follow [Migration14To15Test](../../../app/src/androidTest/java/com/lyricautopsy/app/data/Migration14To15Test.kt). Compare a fresh v16 installation with an upgraded one, reopen both, fail midway and retry, run earlier migration chains, inspect query plans and check FK consistency. Exercise omitted media, cross-version assignments, disabled stars, low space, restart recovery and repeated restores on Android. The SQLite fixture checks DDL and sample writes only. It cannot validate generated Room code, real media, timing, device performance or UI behavior.
