package com.lyricautopsy.app.data

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Explicit, tested schema migrations for the local-first database. */
object LyricAutopsyMigrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `tracks` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`externalUuid` TEXT NOT NULL, " +
                    "`title` TEXT, " +
                    "`artist` TEXT, " +
                    "`durationMs` INTEGER, " +
                    "`primaryLanguage` TEXT, " +
                    "`sourceFingerprint` TEXT NOT NULL, " +
                    "`createdAt` INTEGER NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_external_uuid` " +
                    "ON `tracks` (`externalUuid`)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_tracks_source_fingerprint` " +
                    "ON `tracks` (`sourceFingerprint`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `media_sources` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackId` INTEGER NOT NULL, " +
                    "`sourceKind` TEXT NOT NULL, " +
                    "`locator` TEXT NOT NULL, " +
                    "`healthState` TEXT NOT NULL, " +
                    "`permissionState` TEXT NOT NULL, " +
                    "`permissionDetail` TEXT, " +
                    "`createdAt` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_media_sources_trackId` " +
                    "ON `media_sources` (`trackId`)",
            )
        }
    }

    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `lyric_lines` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`trackId` INTEGER NOT NULL, " +
                    "`lineOrder` INTEGER NOT NULL, " +
                    "`rawStartTimeMs` INTEGER NOT NULL, " +
                    "`rawEndTimeMs` INTEGER, " +
                    "`rawLineNumber` INTEGER NOT NULL, " +
                    "`rawText` TEXT NOT NULL, " +
                    "`startTimeMs` INTEGER NOT NULL, " +
                    "`endTimeMs` INTEGER NOT NULL, " +
                    "`timingSource` TEXT NOT NULL, " +
                    "`normalizedText` TEXT NOT NULL, " +
                    "`language` TEXT, " +
                    "`inlineTimingMs` TEXT, " +
                    "`validityState` TEXT NOT NULL, " +
                    "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_lyric_lines_trackId` " +
                    "ON `lyric_lines` (`trackId`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_lyric_lines_lineOrder` " +
                    "ON `lyric_lines` (`lineOrder`)",
            )
        }
    }

    /**
     * T03: adds the song-level mixed-language flag and the language pack
     * descriptor table. Existing tracks default to a non-mixed song and no
     * language pack rows are inserted here (seeding is repository-level).
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "ALTER TABLE `tracks` ADD COLUMN `isMixedLanguage` " +
                    "INTEGER NOT NULL DEFAULT 0",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `language_packs` (" +
                    "`language` TEXT NOT NULL, " +
                    "`version` TEXT NOT NULL, " +
                    "`sizeBytes` INTEGER NOT NULL, " +
                    "`license` TEXT NOT NULL, " +
                    "`installationState` TEXT NOT NULL, " +
                    "`updatedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`language`))",
            )
        }
    }
}
