package com.lyricautopsy.app.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Local-first database. Tracks and media sources are the first business tables;
 * lyric lines, lexemes and review data remain deferred to their owning tickets.
 */
@Database(
    entities = [
        SchemaMetadataEntity::class,
        TrackEntity::class,
        MediaSourceEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
    abstract fun trackDao(): TrackDao
}
