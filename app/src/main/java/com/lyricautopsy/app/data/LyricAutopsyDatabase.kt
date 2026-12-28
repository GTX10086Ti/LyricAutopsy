package com.lyricautopsy.app.data

import androidx.room.Database
import androidx.room.RoomDatabase
import com.lyricautopsy.app.search.SearchDao

/**
 * Local-first database. Tracks, media sources and lyric lines are the first
 * business tables; lexemes and occurrences are the T06 learning units, and T07
 * adds the Japanese kana reading to a lexeme.
 *
 * T09 adds the **user-content/override layer**: notes, tags, hidden state,
 * familiarity, meaning overrides and hidden grammar-point markers live in their
 * own tables, so no write to them can change a source or generated row.
 *
 * T11.6 adds the append-only **review event history** (`review_events`): one row
 * per confirmed judgement. T11.7 adds the companion **review state**
 * (`review_states`): exactly one current scheduling row per lexeme, written in
 * the same transaction as the event that produced it. T11.8 widens the event
 * with the measured response time and the scheduling algorithm's version.
 *
 * v11 gives every lyric line a **stable key** (`language|text|ordinal`) with a
 * unique `(trackId, lineKey)` index, so a line can be referenced without its
 * auto-increment id.
 *
 * v12 adds the song-level **Grammar Pack source layer** (`grammar_packs`,
 * `grammar_pack_lines`, `grammar_pack_points`): provenance and imported hints
 * live separately from the learner's `hidden_grammar_points` overrides, and
 * replacing a pack cascades to its own lines/points only.
 *
 * v13 adds `practice_clips`: learner-named passages that point at a song and
 * originating lyric line without copying audio or changing lyric timing.
 *
 * v16 allows several lexemes per head form with one designated recognition
 * default, identifies occurrences by line and exact UTF-16 range, and adds the
 * six pronunciation/resource tables.
 */
@Database(
    entities = [
        SchemaMetadataEntity::class,
        TrackEntity::class,
        MediaSourceEntity::class,
        LyricLineEntity::class,
        LanguagePackEntity::class,
        LexemeEntity::class,
        OccurrenceEntity::class,
        UserLexemeContentEntity::class,
        TagEntity::class,
        LexemeTagEntity::class,
        UserOverrideEntity::class,
        HiddenGrammarPointEntity::class,
        ReviewEventEntity::class,
        ReviewStateEntity::class,
        GrammarPackEntity::class,
        GrammarPackLineEntity::class,
        GrammarPackPointEntity::class,
        PracticeClipEntity::class,
        LyricVersionEntity::class,
        LyricVersionSourceEntity::class,
        TrackLyricStateEntity::class,
        VocabularyEntryEntity::class,
        VocabularySenseEntity::class,
        VocabularyGroupEntity::class,
        VocabularyMembershipEntity::class,
        VocabularyLanguageStateEntity::class,
        LexemeStudyPreferenceEntity::class,
        PendingLexemeExtractionEntity::class,
        DictionaryPackageReceiptEntity::class,
        PronunciationPackEntity::class,
        PronunciationRecordingEntity::class,
        PronunciationTargetEntity::class,
        PronunciationLinkEntity::class,
        PendingPronunciationEntity::class,
    ],
    version = 16,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
    abstract fun trackDao(): TrackDao
    abstract fun languagePackDao(): LanguagePackDao
    abstract fun lexemeDao(): LexemeDao
    abstract fun userContentDao(): UserContentDao
    abstract fun reviewEventDao(): ReviewEventDao

    /** T11.7 read seam over `review_states` (one row per lexeme). */
    abstract fun reviewStateDao(): ReviewStateDao

    /** T11.7 write gateway: one transaction for event + state. */
    abstract fun reviewRecordingDao(): ReviewRecordingDao

    /** T10 read-only search over the existing tables; not a schema change. */
    abstract fun searchDao(): SearchDao

    /** T14.8 source-layer storage for the current Grammar Pack of a song. */
    abstract fun grammarPackDao(): GrammarPackDao

    /** Listening-practice Ticket 09: saved passages for one song. */
    abstract fun practiceClipDao(): PracticeClipDao

    /** V1.2: lyric versions owned by a Song. */
    abstract fun lyricVersionDao(): LyricVersionDao

    /** V1.2: exact decoded source text per version, off list queries. */
    abstract fun lyricVersionSourceDao(): LyricVersionSourceDao

    /** V1.2: one active version and visibility preference per Song. */
    abstract fun trackLyricStateDao(): TrackLyricStateDao

    /** T18 read-only whole-library snapshot for Anki/CSV interop export. */
    abstract fun interopExportDao(): InteropExportDao

    /** T16.2 read-only whole-library snapshot for the migration data sections. */
    abstract fun migrationTrackExportDao(): MigrationTrackExportDao

    /** T16.3 read-only snapshot of lexemes, occurrences and language-pack descriptors. */
    abstract fun migrationLexemeExportDao(): MigrationLexemeExportDao

    /** T16.4 read-only snapshot of the user-content/override layer (no new tables). */
    abstract fun migrationUserContentExportDao(): MigrationUserContentExportDao

    /** T16.5 read-only snapshot of review states and the event history (no new tables). */
    abstract fun migrationReviewExportDao(): MigrationReviewExportDao

    /** T16.6 read-only snapshot of Grammar Packs, their hints and hidden markers. */
    abstract fun migrationGrammarExportDao(): MigrationGrammarExportDao

    /** Ticket 16 read-only snapshot of saved practice clips resolved to stable identities. */
    abstract fun migrationPracticeClipExportDao(): MigrationPracticeClipExportDao

    /** T16.7 read-only list of media sources and their locators for audio packing. */
    abstract fun migrationAudioExportDao(): MigrationAudioExportDao

    /** Ticket 21 read-only snapshot of vocabulary, groups, scope and study preferences. */
    abstract fun migrationVocabularyExportDao(): MigrationVocabularyExportDao

    /** T17 read/write gateway: identity reads for preview, one transaction for confirm. */
    abstract fun migrationImportDao(): MigrationImportDao

    abstract fun vocabularyDao(): VocabularyDao

    /** Ticket 06: imported reference dictionary reads and transactional writes. */
    abstract fun vocabularyDictionaryDao(): VocabularyDictionaryDao

    /** Ticket 08: group membership reads and transactional writes. */
    abstract fun vocabularyMembershipDao(): VocabularyMembershipDao

    /** Ticket 13: shared study eligibility projection and per-language scope state. */
    abstract fun studyScopeDao(): StudyScopeDao

    /** Ticket 11: read-only installed resource counts for the 发音库 surface. */
    abstract fun pronunciationResourceDao(): PronunciationResourceDao

    /** Ticket 12: read/write gateway for installed pronunciation packs. */
    abstract fun pronunciationPackDao(): PronunciationPackDao

    /** Ticket 08: occurrence reassignment and recognition-default transfer. */
    abstract fun occurrenceReassignmentDao(): OccurrenceReassignmentDao

    /** Ticket 09: impact preview and transactional learner-created lexeme deletion. */
    abstract fun lexemeDeletionDao(): LexemeDeletionDao
}
