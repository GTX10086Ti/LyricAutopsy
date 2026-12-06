package com.lyricautopsy.app.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Local-first database. Tracks, media sources and lyric lines are the first
 * business tables; lexemes and review data remain deferred to their tickets.
 */
@Database(
    entities = [
        SchemaMetadataEntity::class,
        TrackEntity::class,
        MediaSourceEntity::class,
        LyricLineEntity::class,
        LanguagePackEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
    abstract fun trackDao(): TrackDao
    abstract fun languagePackDao(): LanguagePackDao
}
