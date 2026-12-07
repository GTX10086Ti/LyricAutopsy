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
 * own tables, so no write to them can change a source or generated row. Review
 * data remains deferred to its tickets.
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
    ],
    version = 7,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
    abstract fun trackDao(): TrackDao
    abstract fun languagePackDao(): LanguagePackDao
    abstract fun lexemeDao(): LexemeDao
    abstract fun userContentDao(): UserContentDao

    /** T10 read-only search over the existing tables; not a schema change. */
    abstract fun searchDao(): SearchDao
}
