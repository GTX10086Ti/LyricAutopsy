# V1.2 database implementation guide

This is the implementation contract for the [product spec](spec.md). The design choices below translate product behavior into a Room schema. They describe proposed work. The Android app has not been migrated by these documents.

| Artifact | Purpose |
| --- | --- |
| [Reference SQL](migration-13-14.sql) | Exact v13 → v14 schema changes, indexes, data copy and guards, in execution order. Use the same DDL in the Room entities and migration. |
| [SQLite checks](verify-migration.ps1) | Repeatable tests using the exported Room schemas and disposable in-memory databases. |
| [Baseline v12](../../../app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/12.json) | Current `feat/bilingual-import` at `5f4d427`. Room 2.6.1, minSdk 26. |
| [Practice v13](https://github.com/GTX10086Ti/LyricAutopsy/blob/200493d274a6c012ff1fa08d1def8bb2a7a2ad3b/app/schemas/com.lyricautopsy.app.data.LyricAutopsyDatabase/13.json) | Reference from `test/hy4-flash-aibook` at `200493d`. Its only added entity is `practice_clips`. |

## 1. Start here

1. Integrate the V1.1 clip contract first. If still on v12, port the exact v13 entity, DAO, 12 → 13 migration, registration, exported schema and populated upgrade test from the pinned baseline. Coordinate playback, clip UI, inline timing and waveform integration separately. The SQL assumes the v13 table exists. Never allocate a second v13 or skip the clip migration. If a later baseline has already claimed v14, rebase this delta onto its next free version and regenerate fixtures.
2. Put the DAO, entities, migration and every writer of a Song or Lyric line in the same compilable change. Update the production builder, migration-only test builders and helpers. Register 13 → 14 in addition to all previous migrations. Generate and commit the Room schema. Never hand-edit the identity hash.
3. Update read scope, grammar and clip behavior before enabling creation of version two. Update backup and restore before exposing multiple versions in a release. This prevents a partially upgraded reader or exporter mixing two versions.
4. Add the picker and preview flow against these contracts. A picker, parser, file hash or player probe runs outside a database transaction. User confirmation precedes any persistent Song change.

### Change map for the first implementation pass

| Work in order | Start with these existing symbols | Stop condition |
| --- | --- | --- |
| Schema | LyricAutopsyDatabase, DatabaseModule, LyricAutopsyMigrations, LyricLineEntity, GrammarPackEntity, HiddenGrammarPointEntity, MediaSourceEntity, PracticeClipEntity | Both upgrade paths reopen. Room validates the generated entity definitions. |
| Write boundary | TrackImportRepositoryImpl, TrackDao.persistIfAbsent, insertTrackWithMediaSource, insertLyricLines, LineKey.assign, MigrationImportDao.applyImport | All production, restore and fixture writers create or explicitly target a version. The existing overloads that seed a track without lyrics create a LEGACY state in tests only. |
| Reader and study | TrackDetailUi, TrackLibraryUi, LexemeDao, LexemeExtractionService, UserContentDao, SearchDao, GrammarPackDao, InteropExportDao, ReviewDetailModels, PracticeClipDao | The same line key and different hints in two versions never mix. |
| Serialization | MigrationSections, MigrationManifestCodec, MigrationDataSummary, MigrationPackageVerifier, MigrationImportReader, export DAOs and codecs, GrammarPackRequest, GrammarPackParser, UserContentExport | A second restore is idempotent and the legacy fixture still imports. |
| Selection and preview | AudioImportScreen, AudioImportDraftFactory, LrcImportInteractor, LrcParser, LyricLineImportMapper, TrackBundleImporter | A confirmed preview is the exact input saved by both first import and add-version. |

### Ownership and invariants

| Owner | Data | Rule |
| --- | --- | --- |
| Song (`tracks`) | Song UUID, title, artist, recording, duration, active choice, translation preference and clips | Keep one library entry when adding or switching versions or changing the recording. |
| Lyric version | Name, source document, split rule, language, ordered originals and translations, pack, hidden hints, timed text | A new import is a new version. Rename changes only the label. No cross-version matching. |
| Lyric line | A timed original, optional translation, source coordinates and Occurrences | A line key is unique inside one version. Equal keys in different versions are expected. |
| Lexeme | Identity, dictionary data, user content, tags, overrides, review events and schedule | Keep existing identities across all Songs. Removing the last Occurrence never deletes the Lexeme. |
| Practice clip | Song, absolute interval, original snapshot and optional live pointers | Survives source-version deletion. Only a verified live pointer can supply a timed word. |

Every committed Song has exactly one row in `track_lyric_state` pointing at one of its own versions. The primary key and composite foreign key enforce uniqueness and ownership. Creation, restore and migration must supply the row. The DAO forbids state deletion while the Song exists. There is no second active flag. A missing state is an integrity error. Never fall back to the newest version.

## 2. Room model

Use the exact SQL column names. Room integer IDs, sizes, revisions and milliseconds use Kotlin Long, row numbers and UTF-16 offsets use Int, flags use Boolean stored as 0 or 1, and text uses String. Mirror every nullable column, default, index name, column order and deletion action from the SQL, including SQL empty-string defaults. Use a string primary key for a version so portable references need no second version-ID mapping.

### Added entities

| Table | Contract |
| --- | --- |
| `lyric_versions` | `versionUuid` is the globally unique **version** key. Generate a fresh UUID for every new version. `trackId` owns it. `displayName` is trimmed and nonblank, initially the filename or a localized fallback. Preserve nullable `fileName` independently. `primaryLanguage` is nullable for unknown legacy data, `isMixedLanguage` defaults to false. `splitRule`, nullable `separator`, nullable `contentFingerprint` and `createdAt` describe the import. Sort newest first, then by version UUID. |
| `lyric_version_sources` | One optional row per version. Save exact decoded UTF-8 LRC text, before BOM handling, newline normalization, metadata skipping, trimming, pairing or multi-tag expansion. Load it only for reparse and backup. A missing row means the full source is unavailable. Distinct from an empty file, which fails import. |
| `track_lyric_state` | `trackId` is the primary key. `activeVersionUuid` and `showTranslations` are required. Start visible. The composite owner FK protects the active version even if a deletion races confirmation. Keeping the pointer here avoids a circular insert dependency between tracks and versions. |

Keep full source off list queries. For sources too large to project through an Android cursor window, read bounded pieces of the UTF-8 bytes in order and decode after concatenation. Preserve the original text. Do not truncate or reconstruct it from display rows.

### Changed entities

| Table | Change and consequences |
| --- | --- |
| `tracks` | No DDL change. Keep `primaryLanguage` and `isMixedLanguage` as a compatibility projection of the active version. Update both in the activation transaction. The recording owns `durationMs`. Never refresh title or artist on a version switch. |
| `media_sources` | Add nullable `byteSize` and `audioSha256`, both nonunique, and `recordingRevision` default 0. Use the same primary source as TrackDao, lowest media ID for a Song. Preserve extra source rows. |
| `lyric_lines` | Add mandatory `versionUuid` and a composite FK with `trackId`. Replace the old unique index with `(versionUuid, lineKey)`. Order reads by `lineOrder, id`. New nullable columns are `translationText`, `translationRow` and `inlineRangesJson`. The original is `normalizedText`. Preserve the existing timing layers. |
| `occurrences` | Keep the v13 columns, IDs, FKs and unique `(lexemeId, lyricLineId, utf16Start)`. Ownership follows the line FK. Never introduce a second version field here. |
| `grammar_packs` | Add `versionUuid`. Unique owner becomes `(trackExternalUuid, versionUuid)`. Existing pack IDs, lines and point children stay intact. |
| `hidden_grammar_points` | Include `versionUuid` between track UUID and line key in the unique index. Preserve point keys and timestamps. |
| `practice_clips` | Make `externalUuid` unique. Add nullable `sourceVersionUuid` as snapshot provenance. Make `lyricLineId` and `occurrenceId` nullable foreign keys with SET NULL. The Song FK cascades only on whole-Song deletion. Keep all snapshot fields, including `lineKey`, `lineOrder`, `contextText`, selection offsets, source, estimate flag and absolute endpoints. |

Keep all other tables unchanged. In particular keep the whole review and dictionary layer independent of activation. Store picker routes by file kind and the last committed rule and separator in the existing preference mechanism or app-private preferences. Keep individual translation reveals in screen state only.

**Two deliberate exceptions to physical FKs.** A clip's source UUID must survive removal of its parent version. Grammar and hidden-marker records use the portable track/version pair because the existing user-content import can store a marker before the corresponding Song exists. Give legacy markers their deterministic version scope, even when unbound. A normal grammar write requires verified ownership. Clear both grammar tables for the exact pair when a version is removed. Never use the migration's empty-string column default as a real version ID.

## 3. Upgrade algorithm and checks

Port each statement of [migration-13-14.sql](migration-13-14.sql) to the existing manual migration pattern. Execute statements individually, with no nested transaction, foreign-key toggle, database reset or provider calls. [Room calls migrations inside its upgrade transaction](https://developer.android.com/reference/androidx/room/migration/Migration). Throw on any failure. The previous schema and data must reopen on rollback.

1. **Preflight.** Validate the pinned input shape. Check for orphan line parents, duplicate clip UUIDs or missing clip Songs. On inconsistent records abort with a diagnostic and leave the old database intact. Stale optional clip pointers are recoverable. Check the actual v13 foreign keys before reusing this plan on a different baseline.
2. **Backfill one version per track.** Assign `versionUuid = tracks.externalUuid` only to a legacy version. The two namespaces are distinct. This deterministic convention also maps old backup files to the same version after upgrade. Copy the track language, mixed flag and creation time. Set label 原有歌词, rule LEGACY, visibility true, filename, separator and fingerprint null. Insert no source row. Include old test or migrated tracks with zero lines. Only new imports enforce a nonempty confirmed LRC.
3. **Protect child rows.** Stage old clips, Occurrences and lines and preserve the three AUTOINCREMENT high-water marks. Drop children before the line table. Rebuild parents first and copy explicit IDs. The [foreign-key actions](https://www.sqlite.org/foreignkeys.html) on the original line table would otherwise remove dependent Occurrences. Preserve previously deleted ID gaps and [sequence state](https://www.sqlite.org/autoinc.html). Budget temporary storage for the copies. A space failure must roll back.
4. **Keep old semantics.** Preserve each line key, ordinal, language, raw and normalized field, validity and inline time list byte-for-byte. New translation and inline-range fields start null. Do not re-detect language, infer translations, extract Lexemes or rewrite notes during upgrade.
5. **Recover clips conservatively.** Only retain a line pointer if its ID, owner, key and original text match. Retain an occurrence pointer only if it belongs to that line. A stale pointer becomes null while the clip, text and interval remain intact. Existing annotation clips with no dictionary Occurrence remain valid.
6. **Scope grammar in place.** Populate version UUIDs from the track external UUID before changing unique indexes. Keep pack children and standalone hidden markers. Add media fields without probing any URI. Do not change legacy permissions merely to make them appear playable.
7. **Validate before returning.** Run the SQL count guard and consume every row of `PRAGMA foreign_key_check` via the database query API. Require zero violations. Verify one state per track, matching active language projection and no blank version IDs. Close cursors. A failed assertion throws, never returns success. Confirm generated schema equivalence by opening Room after the upgrade.

The [verification script](verify-migration.ps1) builds a v12 database and applies the exported v13 clip table and indexes, or opens an equivalent v13 schema directly. It exercises the proposed SQL independently of Android. Run it from the repository root with PowerShell 7, Git and sqlite3 on PATH. The script uses the local v13 schema when present and otherwise reads the pinned Git object.

```powershell
& .\docs\plans\bilingual-import\verify-migration.ps1
```

## 4. From source to version rows

| Storage value | Meaning |
| --- | --- |
| `LEGACY` | For upgraded data only. No claim of a complete source. |
| `NONE` | Retain timed originals intact. |
| `TAB`, `SPACES`, `CUSTOM` | First valid tab, run of two or more ASCII spaces or exact nonempty literal separator. Persist the exact custom separator, including intentional whitespace. Other rules store null. |
| `SPACE_BOUNDARY` | Use only after explicit selection. At single ASCII spaces look for a unique transition between Latin and CJK writing systems. Ignore punctuation and digits when identifying adjacent letter runs. Keep the whole text when neither or more than one plausible transition exists. Never infer a Han-to-kana split. |
| `SAME_TIME` | Pair the first two text rows of the same effective start in source order. Ignore metadata and empty markers. Match exact millisecond values before clamping, never fuzzy proximity. Reject a third text as unsupported extra input with its source number. |
| `UNTIMED_NEXT` | Consume one nonempty untimed text row immediately following a timed original. Any unpaired untimed text is an error. |

- Keep one-based source row numbers and effective timestamps during tokenization. Work on a view with recognized markers removed and whitespace intact, with a map back to source characters. Split before cleanup. A valid split has nonblank sides. Keep unmatched timed originals. Expand multiple starts per original, applying the same adjacent untimed translation to its starts. For same-time pairing use the expanded starts.
- Only after pairing, assign consecutive one-based `lineOrder`. For equal starts use the next strictly greater start as the derived end for the group. Keep existing explicit-end priority, last-line fallback and reversed-time diagnostics. Apply global and line offsets once to original and inline times. Avoid double-applying offsets to stored rows on reopen.
- Store the untouched original source row in `rawText` and its number in `rawLineNumber`. `translationRow` is that same number for inline text or the companion source number for paired rows. If no translation exists, both translation fields are null. Derive text shown, analyzed and indexed from `normalizedText`. Never substitute the raw bilingual row in language detection, grammar, search snippets or review.
- `inlineTimingMs` retains the existing serialized original marker times. Store reliable ranges in `inlineRangesJson` as an ordered JSON array of objects with integer `utf16Start`, `utf16End` and `timeMs`. Use zero-based half-open UTF-16 ranges of the final original, including correct offsets after surrogate pairs. Drop markers belonging only to translation. Reject spans crossing a split or splitting a surrogate pair. Unknown mappings remain null. Reuse V1.1 word timing only where the reconstructed text agrees. Never synthesize word timing from token counts.
- Assign `LineKey` using the existing language, original and duplicate ordinal algorithm. Change the grouping and used-key registry to version UUID, including mixed-version batches. Reset counters at each version. A replay or backup restore retains existing keys.

### Identity and duplicate policy

Keep these values distinct. A URI can change while a Song survives. Two versions may have the same grammar fingerprint.

| Value | Definition and use |
| --- | --- |
| Song UUID and `tracks.sourceFingerprint` | Stable for the lifetime of that library entry, including relinks. Preserve every existing value verbatim. Retain the current TrackBundleFingerprint algorithm for a new Song's initial source fingerprint. If it collides, recheck the current recording and versions of the existing Song. On a verified distinct selection or an explicit independent save, use SHA-256 of compact UTF-8 JSON `["track-independent-v2",originalFingerprint,newTrackUuid]` with the actual field values. Retain the same new UUID across retries. Do not let a stale URI silently merge two Songs. |
| `audioSha256` | Lowercase SHA-256 of the actual recording bytes. Stream in bounded buffers outside Room only for plausible duplicates. Equal known byte size is useful across providers. Consider matching duration or locator when size is unknown. Filenames and duration alone cannot prove equality. Revalidate cached evidence for mutable files, especially after reconnecting the same URI. |
| `contentFingerprint` | Lowercase SHA-256 over the UTF-8 bytes of the compact JSON array specified below. Compare inside the Song, including inactive versions. Keep its index nonunique to allow independent version identities from backups. A legacy null is unknown. |
| Grammar `lyricsFingerprint` | Keep the existing original-only function and order. Include the target version UUID separately in the request and response contract. Timing or translation edits can leave this fingerprint unchanged. |

Define the lyric digest input as a JSON array in fixed order, using the repository's compact JSON writer. The first element is the literal string `lyrics-v1`. Next is complete source with one leading BOM removed and CRLF or CR converted to LF. Last is an array of rows in playback order. Each row is an array of effective start ms, explicit end ms or null, normalized original, translation or null, original inline time array, then reliable spans as arrays of start offset, end offset and time ms. Use integer JSON numbers, literal nulls and empty arrays for absent lists. Exclude filenames, URI, label, import time, generated IDs, derived ends, current audio duration and rule name. Two rules with the same source and output can reuse a version. Before reusing a version verify the stored source and result, including confirmed language choices. A language correction can create its own version.

Reference digest for an LRC with one tab separator and no trailing newline. Hash exactly the JSON below, including the JSON escape for the tab, without a final newline. Expected SHA-256 is `99dd8f0b7d576c2e105615ada5a79ca5121808b3d0b0539e72bb33a01d8d885d`.

```json
["lyrics-v1","[00:12.00]Go\t走",[[12000,null,"Go","走",[],[]]]]
```

Check exact audio plus matching lyrics first, then same audio with different lyrics. Offer a choice if verification is impossible. When multiple Songs share the bytes, let the learner select the target. Serialize the final duplicate check and insert. Recheck candidate Song IDs and media revisions in the transaction. If a potentially matching source appeared while hashing, roll back and repeat the comparison outside Room. Never use an audio hash as a unique Song key.

## 5. Transaction recipes

Extend the current [TrackImportRepository](../../../app/src/main/java/com/lyricautopsy/app/library/TrackImportRepository.kt) boundary. Keep the accepted preview immutable. Carry the target track, expected active version, source revision where relevant and a request token through asynchronous work. Resolve commands by stable IDs, never by list position. Use Room transactions across DAOs on the same database. A transaction returning failure after partial writes would still commit. Throw on any post-write failure and translate it to a user-facing result outside the transaction.

| Operation | Ordered work inside one transaction | Observable result after commit |
| --- | --- | --- |
| Create Song | Recheck duplicates. Resolve any approved fingerprint collision before calling the old unique-index lookup. Insert track, media, initial version, source and lines. Insert one state row pointing to that version. Set both language projection fields. | One Song and one active version. No placeholder is visible. |
| Add or reparse | Require the expected owner and current selection. Compare against all versions. For new content insert version, source and lines, then activate. Never call the new-Song insert for this path. | New version active. Prior versions, clips, media and learner data unchanged. |
| Reuse existing | Return its stable ID before any write. Only switch after the learner chooses it. | No duplicate version or Song. |
| Activate | Run the guarded update below. Refuse a stale selection. Copy language fields from that version. | Reader, search, review contexts and grammar follow the same selection. |
| Rename | Trim name, require nonblank, update exactly one row by owner and UUID. | No fingerprint, source, activation or date change. |
| Toggle | Update only the Song's state row. Store no line exceptions. | Persists across versions and restart. |
| Delete inactive | Re-read state and target. Require another active version. Remove exactly this version's hidden markers and pack. Delete the guarded version. Require exactly one deleted version. | Source and line children cascade, live clip pointers become null. Shared Lexemes and history survive. |
| Relink | Verify the expected media ID and revision. Update only that source, increment revision, replace byte evidence and current duration including unknown. For a missing row insert a source only after rechecking absence. | Invalidate old player and waveform work. Retain all version data and times. |
| Refresh access | Update only health and explanatory fields for the probed media ID, locator and revision. Discard stale probe results. | A late access failure cannot replace a newer locator. |

Use the following as the **existing-state** activation query. Initial creation inserts the state row. An already-active selection can return success without stopping playback.

```sql
UPDATE track_lyric_state
SET activeVersionUuid = :next
WHERE trackId = :track AND activeVersionUuid = :expected
  AND EXISTS (SELECT 1 FROM lyric_versions
              WHERE trackId = :track AND versionUuid = :next);
```

Require one affected row before continuing. In the same transaction read the target version's language and update `tracks.primaryLanguage` and `tracks.isMixedLanguage` together. Keep `showTranslations` unchanged. Use the same routine for add, switch, reparse and restore.

For deletion, resolve the track external UUID from the local track ID. Delete both grammar trees using the external owner pair. Then require this guarded delete to affect exactly one row. If it fails, undo the grammar deletes by rolling back.

```sql
DELETE FROM lyric_versions
WHERE trackId = :track AND versionUuid = :victim
  AND EXISTS (SELECT 1 FROM track_lyric_state
              WHERE trackId = :track AND activeVersionUuid <> :victim);
```

Never use SQLite REPLACE on tracks, versions, lines, Lexemes or state. A delete followed by an insert can cascade into unrelated saved work. A constraint exception is a duplicate only after the failed transaction has rolled back and a matching identity has been verified. Preserve the existing cancellation gate. Distinguish backing out of selection from explicitly discarding a confirmed draft. Do not report cancellation after a successful commit as though it rolled back.

### Audio access and effective playback

- Reuse the existing permission values `PERSISTED`, `NOT_PERSISTABLE` and `ERROR`. Keep `RELINK_REQUIRED` for nonportable restores. For readable temporary grants, allow both import and relink even after a failed persist attempt. A read probe and a playable stream are required. A successful permission call alone is insufficient.
- Resolve usable media consistently in the library, detail, practice and review. A readable temporary source remains playable with a warning. Recheck it on open, foreground return and playback errors. On loss, mark stale or unavailable and offer relink. Fix the library's current healthy-only check. A previously restored app-owned file can carry lowercase `persisted`. Verify ownership and actual file access, use an explicit `APP_PRIVATE` permission value for verified restores, and avoid document-grant checks on these files. Never copy a newly selected recording.
- Enumerate affected lines across all versions and clips once per Song before accepting a shorter source. Explain counts for known out-of-range intervals. Unknown duration does not justify permanent invalidation. At playback, require a usable line or clip interval and compare it with current known duration. Keep stored times immutable even if a shorter recording disables them. Flag an unavailable range individually. Restoring the longer source re-enables it.
- Stop old main and preview audio only after successful relink. Refresh all playback clients, including review. Discard old waveform results using the existing practice revision mechanism with the new persisted revision, even for the same locator. Version changes alone leave the recording revision untouched.

## 6. Read paths and delayed work

Use this join in active-only queries. Apply it **before** pagination, limits, neighbor selection, grouping and counting. Take out the last WHERE clause for cross-Song contexts.

```sql
SELECT l.*
FROM lyric_lines AS l
JOIN track_lyric_state AS s
  ON s.trackId = l.trackId AND s.activeVersionUuid = l.versionUuid
WHERE l.trackId = :track
ORDER BY l.lineOrder, l.id;
```

| Scope | Existing components to audit | Required behavior |
| --- | --- | --- |
| Active versions | TrackDao, TrackDetailUi, line neighbors, playback highlighting, library badges | Observe state in the same query or emit a tagged snapshot. Never assemble lines from two versions during a Flow transition. |
| Active versions | LexemeDao line and track reads, review contexts, UserContentDao display queries, SearchDao, InteropExportDao | Filter all nested counts, preview lines, first-hit subqueries, surface matches and context links. Keep parenthesized OR conditions under the active join. Search plain originals instead of raw bilingual text. Global headwords and notes remain searchable even with zero contexts. |
| One explicit version | LexemeExtractionService, annotation preview and apply, GrammarPackDao, grammar request, import, batches, hints and coverage | Capture the target before work starts. Read by track and version. Revalidate before any write. Scope grammar reads and writes to the exact owner pair. |
| One Song, all versions | Management lists, version duplicate check, affected-range check, PracticeClipDao | Show all Song clips. Only an attached clip matching the active version, live line and exact text range may augment word timing. A detached clip always plays by absolute range. |
| All Songs, all versions | Full backup, ownership checks for per-Song user-content transfer | A Lexeme shared through an inactive version is still shared. Do not make destructive transfer eligible by filtering a different Song out. |
| Global Lexeme | LexemeDao due and new counts, review queue, review events and states | Preserve the existing Lexeme-based queue. No active-line requirement. Reuse the empty-context review answer when no active Song contains that Lexeme. |

Run extraction for a specific version after commit, following the existing detail-open behavior. Key effects by track and version, including the case where the screen stays open. Preserve the existing idempotent Lexeme and Occurrence writes. A language pack may be missing. Retry on reopening or after installation. A late extraction for a deleted or superseded version cannot create new study work. Never delete or reinsert all Song occurrences during a switch.

Read state and lines consistently. Clear cached selected line, neighbors, highlights, one-line reveal, practice drafts and pending auditions when the version changes. Keep the main player's Song and locator, read the current playhead and reposition the new lyrics. Revalidate deep links before scrolling. On a stale link return to the current Song instead of picking a line by ordinal.

### Grammar, hidden hints and practice annotations

- Keep `grammar_pack_lines` and `grammar_pack_points` scoped by their existing parent IDs. Add version UUID to every track-level pack lookup, deletion, update, badge, coverage and batch identity. Replace a pack only in its owning version. Keep the existing validation of Song UUID, Song fingerprint, original lyrics fingerprint, quote and language.
- Use version 2 of the external grammar request and returned pack contracts, each with its own schema constant. Carry `versionUuid` in the request and response manifest, prompt and batch compatibility checks. Retain legacy stored v1 packs with their actual schema value. For a standalone v1 response require one unambiguous matching version, activated and confirmed for import. If several candidates match, require a fresh request. A stale response never silently targets the newly selected version.
- Extend the separate user-content document to v2 for version-scoped hidden markers. Read v1 as legacy scope. Keep old unbound markers preserved but invisible without their exact owner. Keep the per-Song Lexeme transfer shared-ownership checks.
- Capture the active version on opening an external annotation preview. Discard the pending plan on switch. At apply time validate owner, original, selection offsets, source revision and interval. Save an annotation as a clip with its original snapshot as in V1.1. Never inject its word timing into a different version by matching `lineKey` or line number.

## 7. Portable backup and restore

Room schema 14 and migration package format version 2 have separate version counters. Keep the migration format marker. Emit v2, read v1 and v2 through schema-specific validation and reject unknown formats. Update section names, checksums, deterministic ordering, nonempty checks, summary counts, archive verifier, preview, duplicate scans, conflict handling, assembly, snapshot readers and import DAO together. Keep the existing audio packing policy separate from normal selection.

| Package data | Required v2 content |
| --- | --- |
| `tracks` | Existing fields, plus `activeVersionUuid` and `showTranslations`. Preserve the Song UUID and stable source fingerprint. Re-evaluate local audio access after restore. |
| New `lyricVersions` | One object per version with external `trackUuid`, version UUID, name, filename, language, mixed flag, rule, separator, fingerprint, creation time and nullable exact source text. |
| `lyricLines` | Add `versionUuid`, translation, translation row and inline ranges. Preserve raw fields, normalized fields, original line keys and validity. |
| `occurrences` | Use `(trackUuid, versionUuid, lineKey, lexemeUuid, utf16Start)` for portable identity. Preserve end, surface, language, provenance, meaning and timestamp. |
| `grammarPacks` | Group by track UUID **and** version UUID, including line and point children, state derivation and hidden markers. Keep original pack metadata. |
| New `unboundGrammarMarkers` | Export markers without a matching enclosing pack once with their track, version, line, point and timestamp. Retain them outside any unrelated pack. |
| New `practiceClips` | Keep clip UUID, track UUID, source version UUID, original context, line key and order, flags, offsets, selected text, source, name, interval, creation time and explicit attached/detached status. A live Occurrence reference includes its Lexeme UUID and start offset separately from the clip selection. |
| Other sections | Preserve dictionary, language pack, learner data, tags, overrides, events, schedules and existing media policy. Never export local numeric join IDs as portable keys. |

The shared JSON parser currently enforces a 5 Mi-character ceiling. Full source and multiple versions increase section size. Check both the assembled manifest and individual sections against the reader before publishing a backup. Use matching bounded read and write limits. Test near-limit packages and fail cleanly if they exceed the supported size. Never trim versions to fit or produce an unreadable backup.

### Restore order

1. Snapshot all sections consistently for export. Verify manifest, checksums and counts before normalizing legacy data. For v1 synthesize a single LEGACY version per Song using exactly the migration convention, references and visibility. No synthetic source, translation or clips. Keep legacy grammar and line identities. Verify v1 with its original section list.
2. Validate unique IDs, one active choice owned by each Song, line and occurrence parent chains and all live clip references. A detached snapshot may cite a deleted source UUID. Never recreate a version for it. Block contradictory ownership or differing immutable contents under one version UUID. A repeated line key across versions is valid.
3. In one transaction resolve Songs by UUID, then versions and exact sources, lines, media, active states, Lexemes, Occurrences, user and review data, packs and markers, then clips. Preserve IDs in the external namespace. Resolve fresh local IDs for every join. Replace the old `lineIdFor(trackId, lineKey)` with an exact track/version/key lookup. Never silently skip unresolved mandatory links.
4. On a new Song use the imported state. For existing Songs, add missing versions in both MERGE and REPLACE modes. MERGE keeps existing labels, active choice, visibility and conflicting local learner data. REPLACE uses imported labels, active choice, visibility and existing explicit replacement policies for mutable data. Preserve other local versions, clips and the current recording on a lyrics-only merge. Keep duration paired with the recording actually retained. Never replace a Song row to implement REPLACE.
5. Detect a repeated version UUID with a different owner or different source or immutable line contents as a blocking conflict. Compare immutable contents directly when a fingerprint is absent. Do not collapse different version UUIDs on a digest match during restore. Keep existing protections for a Song fingerprint or Lexeme head form belonging to a different UUID. Reject conflicting clip UUIDs. Repeating a valid import must not multiply clips, ratings or versions.
6. Resolve a live clip by its exact version and line, then its optional Occurrence. Fail if declared live references are broken. Preserve detached clips with null pointers. Recompute display language from the selected version. Validate integrity before commit. On failure discard staged restore files belonging only to this attempt and keep the old library intact.

## 8. Acceptance gates for implementation

| Gate | Evidence required |
| --- | --- |
| Schema | Compare a fresh v14 Room database with populated v12 → v13 → v14 and v13 → v14 upgrades. Use the existing migration test style and [Room schema validation](https://developer.android.com/training/data-storage/room/migrating-db-versions). Include an empty library, a Song with no old lines, a repeated chorus, a hidden hint, a stale clip pointer and previously deleted high IDs. |
| Integrity | Zero FK errors, exact old IDs and counts, unchanged legacy fields, no source fabrication, no activation across Songs, no active deletion and no duplicate key inside a version. Simulate a mid-copy exception, reopen and verify rollback. |
| Isolation | Give A and B the same original and different translation, pack, hidden state and timed word. Switch A → B → A during playback. Observe the correct data in all affected views, no old callback writes and no additional review rating. |
| Deletion | Drop inactive A after saving clips. B's matching line and pack remain. A's own hints and Occurrences disappear. Clips still play from snapshots and never supply B's word timing. A-only Lexemes remain reviewable without context. |
| Recording | Try revoked persisted access, readable and expired temporary access, unknown size, a changed file at the same URI and a shorter recording. Check warnings, revision changes, restored intervals and playback after restart. |
| Portability | Restore v1 and v2, export both versions, import twice in both modes, change local row IDs and verify exact line, Occurrence and clip identity. Corrupt a live reference and demonstrate zero partial writes. |

The SQLite probes exercise DDL and selected constraints only. Android Room generation and migration validation, device provider grants, Compose flows, real playback and complete backup compatibility must still be demonstrated by the implementation.
