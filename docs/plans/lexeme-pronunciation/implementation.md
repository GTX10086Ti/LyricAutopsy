# V1.4 implementation sequence

[Feature specification](spec.md) · [Room v16 design](database.md) · [Reference migration](migration-15-16.sql) · [Resource packages](resource-packs.md) · [Vocabulary research](../../research/everyday-vocabulary-packs.md)

**Scope frozen · 2026-12-27.** The stages below describe dependencies and verification work. No application changes have been made. The integration baseline is the background playback merge on main at `fb0502e`. Check the implementation branch against that commit before starting.

Implement **A · 词条列表** as [approved in the spec](spec.md#approved-ui--a--词条列表). Keep the chooser in a bottom sheet and use the same speaker behavior in search, details and revealed review. The data layer returns ordered candidates for each visible entry and keeps the two defaults separate.

## Module responsibilities

| Module | Interface for callers | Decisions kept inside |
| --- | --- | --- |
| Lexeme library | Create, search, open, edit or delete a particular entry | Stable identity, same-headword candidates, independent personal data, dictionary-only lookup, deletion impact |
| Lyric recognition | Resolve a match, preview a change and confirm one occurrence | Default recognition choice, manual assignments, repeated occurrences and re-extraction protection |
| Resource import | Preview a file, confirm accepted changes or cancel | Both ZIP readers, legacy dictionaries, compatibility, validation, storage staging, update and rollback |
| Pronunciation library | List playable choices for an entry, manage links, select a preference and resolve a tap | Reading match, eligible packs, shared personal files, labels, ordering, fallback and missing media |
| Playback | Request a pronunciation or preview for the current card, cancel on departure | Request ownership, readiness, audio focus, loop and audition cancellation, foreground lifetime and recording controls |
| Backup and restore | Preview a transfer and apply the chosen restore policy | UUID identity, legacy versions, missing packs, shared media, conflicts and idempotence |

Keep the same interfaces for cards, search and review. Pass the selected entry identity through playback, including asynchronous preparation. Two cards with the same spelling must not consume each other's completion events. Keep file selection, decoding and audio focus in Android adapters. Ordinary playback needs only a resolved local recording. On-device synthesis stays deferred.

## Review findings and implementation constraints

### Protect identity and user data first

- Treat the [recording-independent lexeme UUID](../../adr/0004-keep-same-headword-lexemes-independent.md), spelling used for reference lookup, original text range and recording identity as four separate concepts. An occurrence can be reassigned without changing its position. A different voice can be selected without changing a reading or card. Resolve annotations for dictionary-only heads without inventing a learning record.
- [Current occurrence export](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationLexemeExport.kt#L329) includes the lexeme UUID in the key. Detect collisions at the same song, version, line and UTF-16 range even when that UUID differs. Reconcile a changed link before [comparing a clip's live reference](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationImportMerge.kt#L345). Continue to report genuine clip content conflicts. Check 40.
- [Deleting a lexeme cascades to its occurrences](../../../app/src/main/java/com/lyricautopsy/app/data/LexemeEntity.kt#L106) and [clears the clip reference](../../../app/src/main/java/com/lyricautopsy/app/data/PracticeClipEntity.kt#L45). Enumerate active and inactive versions. Reassign in place before deletion, or explicitly unlink while keeping playable clips. Apply the confirmed preview in one transaction. Checks 22, 23 and 39.
- [The backup reader currently treats the current version as v3](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationPackage.kt#L105). Give the new backup shape its own version. Keep v1, v2 and v3 readers explicit, including v3 vocabulary and preferences when a newer writer becomes current. Exercise v3 backups both with and without dictionary content. Missing optional sections must not erase local data. Keep the resource ZIP format version independent of backup and database versions. Checks 16, 19, 26 and 32.

### Keep large imports recoverable

- Use the existing [dictionary preview and commit logic](../../../app/src/main/java/com/lyricautopsy/app/vocabulary/VocabularyCombinedImportRepository.kt#L51) for text in all package editions. The same selection and validation path should handle partial reinstalls. Feed standard and simple ZIP entries into one recording matcher. Keep unconfirmed recordings available for manual assignment without creating more learning records.
- A ZIP-aware picker must accept archives. Avoid the [whole-file text read](../../../app/src/main/java/com/lyricautopsy/app/vocabulary/AndroidVocabularyImportEnvironment.kt#L59) for packs. The [existing song restore loop](../../../app/src/main/java/com/lyricautopsy/app/migration/MigrationImportService.kt#L108) reopens and scans the archive per track. Use streaming passes or indexed access for pronunciation files and their backup restore. The number of full scans must remain bounded as the number of clips grows.
- Stage new media separately. Check available space and revalidate the preview before switching the dictionary and recording index in one transaction. On restart discard unreferenced staging files or finish cleanup of superseded files after a committed switch. Check references across all lexemes before reclaiming shared files. Checks 26, 29–31 and 41.
- Verify a synthetic 8,000-recording pack without waiting for the official recordings. Measure peak memory, elapsed time, storage overhead, progress and cancellation on a representative device. Include a failed update under low storage, a process restart and a restore with media. Small fixtures alone cannot establish performance at release scale.

### Keep the listening path small

- Reuse the playback coordinator from the background playback branch. Only a prepared pronunciation for the currently visible entry and latest request may take over. A return from Media3 `prepare()` or a notification state cannot signal this. Test delayed callbacks from a hidden card, a removed file, a repeated tap and a second card with the same headword. Checks 3–8 and 18.
- Keep the speaker and chooser consistent across entry points. Put batch operations in **管理发音**. Keep secondary controls reachable from the same panel, away from the primary tap target. Check 42.
- Treat the six modules as responsibilities in the existing app. Reuse dictionary resolution, preview validation, occurrence editing, transfer planning and coordinated playback. Avoid separate Gradle modules, a second dictionary store, a second playback coordinator or an unimplemented TTS plugin framework solely for this plan.

## Delivery order

The numbers below refer to [acceptance checks](spec.md#shared-acceptance-checks). During each stage verify only the listed behavior. Complete cross-stage scenarios after their dependencies land. Add backup coverage for each persistent change in its own stage.

| Stage | Deliverable | Verification available at this stage |
| --- | --- | --- |
| V1.4.1 | Install the full Room v16 schema once. Upgrade identity, lookup, extraction and backup validation together. Later stages populate the new tables. | Preserve V1.3 UUIDs, associations and schedules. Round-trip two same-headword records without media. Identity portions of 19 and 32. |
| V1.4.2 | Create a lexeme from selection, management or an imported sense. | Preserve literal forms, creation values and editor cancellation. Check 36 and the text portion of 14. Hold deletion confirmation for the next stage. |
| V1.4.3 | Integrate default matching, manual reassignment, safe deletion and recall cues. | Verify repeated occurrences, inactive versions, independent reviews and group preferences. Checks 21–23, 39, 40 and 46. |
| V1.4.4 | Import, update and remove dictionaries and local recordings. | Verify files and index results, repeat import, interrupt an update and check recovery. Checks 28–31, 33–35, 41 and 43, deferring audible output and stars until V1.4.5. |
| V1.4.5 | Attach recordings, choose defaults and coordinate playback. | Exercise app, notification and headset controls. Checks 1–10, 12–14, 18–20, 24–27, 34–35 and 44–45 with fixtures. Run the flag portion of 18 in V1.4.6. |
| V1.4.6 | Add flags, notes, filtered search, pending requests and export. | Verify orphaned annotations and interrupted bindings. Checks 11, 15, 18 and 37–38. |
| V1.4.7 | Verify backup and restore across all new data and complete device acceptance. | Run checks 1–46 including legacy restore, combined failures and accessibility. Use a test link for the app portion of 17. Test real links separately at publication. |

## Independent resource work

Use small fixtures to verify the app without requiring the full 8,000 Japanese and 5,000 English headwords. Prepare the downloadable resources in parallel. Track source versions, redistribution evidence, Chinese meanings, part of speech, default reading, audio availability and pronunciation review. Verify each standalone download and its corresponding combined release. Use held-out lyric samples to report coverage separately from general-language corpus estimates.

Report application verification and each language's resource verification separately. Do not describe a resource as published until its actual link and offline import have been checked.
