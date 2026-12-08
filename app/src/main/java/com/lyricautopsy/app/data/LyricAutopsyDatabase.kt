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
    ],
    version = 11,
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
}
