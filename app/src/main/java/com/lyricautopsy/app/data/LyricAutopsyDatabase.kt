package com.lyricautopsy.app.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Local-first database. Tracks, media sources and lyric lines are the first
 * business tables; lexemes and occurrences are the T06 learning units, and T07
 * adds the Japanese kana reading to a lexeme. Review data remains deferred to its
 * tickets.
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
    ],
    version = 6,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
    abstract fun trackDao(): TrackDao
    abstract fun languagePackDao(): LanguagePackDao
    abstract fun lexemeDao(): LexemeDao
}
