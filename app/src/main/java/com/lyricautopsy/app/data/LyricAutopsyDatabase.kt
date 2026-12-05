package com.lyricautopsy.app.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Room skeleton for the local-first database.
 * Business entities and DAOs are intentionally deferred to later tickets so that
 * the source/generated/user-override and timing-layer contracts stay open.
 */
@Database(
    entities = [SchemaMetadataEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class LyricAutopsyDatabase : RoomDatabase() {
    abstract fun schemaMetadataDao(): SchemaMetadataDao
}
