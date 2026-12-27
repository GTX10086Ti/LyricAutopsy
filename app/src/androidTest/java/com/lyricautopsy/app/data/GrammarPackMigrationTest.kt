package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 11 -> 12: the Grammar Pack source layer is added without touching old data.
 *
 * The v11 schema below is the full exported 11.json shape (including the stable
 * lyric line key and its unique index). It is created by hand so the migration
 * cannot accidentally depend on current entity defaults, and a seeded track/line
 * proves the table-only migration preserves the library layer byte for byte.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackMigrationTest {
    @Test
    fun migrationFromElevenToTwelveAddsEmptyPackTablesAndKeepsExistingRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_11_to_12_grammar_pack_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        createVersionElevenSchema(legacy)
        seedVersionElevenRows(legacy)
        legacy.version = 11
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            val db = migrated.openHelper.writableDatabase
            for (table in NEW_TABLES) {
                assertTrue("$table must exist after migration", tableExists(db, table))
                assertEquals(0, count(db, table))
            }
            assertEquals(V15_IDENTITY_HASH, identityHash(db))

            runBlocking {
                val library = migrated.trackDao().observeLibrary().first().single()
                assertEquals(TRACK_ID, library.trackId)
                assertEquals(TRACK_UUID, library.externalUuid)
                assertEquals("Every Memory", library.title)
                val lines = migrated.trackDao().observeLyricLines(TRACK_ID).first()
                assertEquals(1, lines.size)
                assertEquals("en|Every memory seems to linger|1", lines.single().lineKey)
                assertEquals("Every memory seems to linger", lines.single().normalizedText)
                assertEquals(1_000L, lines.single().startTimeMs)
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    private fun createVersionElevenSchema(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, " +
                "PRIMARY KEY(`key`))",
        )
        db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        db.execSQL(
            "CREATE TABLE `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, " +
                "`durationMs` INTEGER, `primaryLanguage` TEXT, " +
                "`isMixedLanguage` INTEGER NOT NULL DEFAULT 0, " +
                "`sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)")
        db.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_source_fingerprint` " +
                "ON `tracks` (`sourceFingerprint`)",
        )
        db.execSQL(
            "CREATE TABLE `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, " +
                "`locator` TEXT NOT NULL, `healthState` TEXT NOT NULL, " +
                "`permissionState` TEXT NOT NULL, `permissionDetail` TEXT, " +
                "`createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_media_sources_trackId` ON `media_sources` (`trackId`)")
        db.execSQL(
            "CREATE TABLE `lyric_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `lineOrder` INTEGER NOT NULL, " +
                "`rawStartTimeMs` INTEGER NOT NULL, `rawEndTimeMs` INTEGER, " +
                "`rawLineNumber` INTEGER NOT NULL, `rawText` TEXT NOT NULL, " +
                "`startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, " +
                "`timingSource` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, " +
                "`language` TEXT, `inlineTimingMs` TEXT, `validityState` TEXT NOT NULL, " +
                "`lineKey` TEXT NOT NULL DEFAULT '', " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)")
        db.execSQL("CREATE INDEX `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)")
        db.execSQL(
            "CREATE UNIQUE INDEX `index_lyric_lines_trackId_lineKey` " +
                "ON `lyric_lines` (`trackId`, `lineKey`)",
        )
        db.execSQL(
            "CREATE TABLE `language_packs` (`language` TEXT NOT NULL, " +
                "`version` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                "`license` TEXT NOT NULL, `installationState` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`language`))",
        )
        db.execSQL(
            "CREATE TABLE `lexemes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `language` TEXT NOT NULL, " +
                "`normalizedForm` TEXT NOT NULL, `displayForm` TEXT NOT NULL, " +
                "`partOfSpeech` TEXT, `ipa` TEXT, `reading` TEXT, `baseMeaning` TEXT, " +
                "`meaningSource` TEXT, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_lexemes_external_uuid` ON `lexemes` (`externalUuid`)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_lexemes_language_normalized_form` " +
                "ON `lexemes` (`language`, `normalizedForm`)",
        )
        db.execSQL(
            "CREATE TABLE `occurrences` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`lexemeId` INTEGER NOT NULL, `lyricLineId` INTEGER NOT NULL, " +
                "`language` TEXT NOT NULL, `surface` TEXT NOT NULL, " +
                "`utf16Start` INTEGER NOT NULL, `utf16End` INTEGER NOT NULL, " +
                "`contextualMeaning` TEXT, `provenance` TEXT, `createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`lyricLineId`) REFERENCES `lyric_lines`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_occurrences_lexemeId` ON `occurrences` (`lexemeId`)")
        db.execSQL(
            "CREATE INDEX `index_occurrences_lyricLineId` ON `occurrences` (`lyricLineId`)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_occurrences_identity` " +
                "ON `occurrences` (`lexemeId`, `lyricLineId`, `utf16Start`)",
        )
        db.execSQL(
            "CREATE TABLE `user_lexeme_content` (`lexemeId` INTEGER NOT NULL, " +
                "`note` TEXT, `familiarity` TEXT NOT NULL, `hidden` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE TABLE `tags` (`tagId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL("CREATE UNIQUE INDEX `index_tags_name` ON `tags` (`name`)")
        db.execSQL(
            "CREATE TABLE `lexeme_tags` (`lexemeId` INTEGER NOT NULL, " +
                "`tagId` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`, `tagId`), " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE , " +
                "FOREIGN KEY(`tagId`) REFERENCES `tags`(`tagId`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_lexeme_tags_tagId` ON `lexeme_tags` (`tagId`)")
        db.execSQL(
            "CREATE TABLE `user_overrides` (`overrideId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`lexemeId` INTEGER NOT NULL, `field` TEXT NOT NULL, `value` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_user_overrides_lexemeId_field` " +
                "ON `user_overrides` (`lexemeId`, `field`)",
        )
        db.execSQL(
            "CREATE TABLE `hidden_grammar_points` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackExternalUuid` TEXT NOT NULL, `lineKey` TEXT NOT NULL, " +
                "`pointKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_hidden_grammar_points_track_line_point` " +
                "ON `hidden_grammar_points` (`trackExternalUuid`, `lineKey`, `pointKey`)",
        )
        db.execSQL(
            "CREATE TABLE `review_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `lexemeId` INTEGER NOT NULL, " +
                "`initialRating` TEXT NOT NULL, `finalRating` TEXT NOT NULL, " +
                "`wasRerated` INTEGER NOT NULL, `detailOpened` INTEGER NOT NULL, " +
                "`occurredAt` INTEGER NOT NULL, `responseTimeMs` INTEGER, " +
                "`schedulerVersion` TEXT NOT NULL DEFAULT 'legacy', " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE UNIQUE INDEX `index_review_events_external_uuid` ON `review_events` (`externalUuid`)")
        db.execSQL("CREATE INDEX `index_review_events_lexemeId` ON `review_events` (`lexemeId`)")
        db.execSQL("CREATE INDEX `index_review_events_occurredAt` ON `review_events` (`occurredAt`)")
        db.execSQL(
            "CREATE TABLE `review_states` (`lexemeId` INTEGER NOT NULL, " +
                "`lastRating` TEXT NOT NULL, `lastReviewedAt` INTEGER NOT NULL, " +
                "`dueAt` INTEGER NOT NULL, `reviewCount` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_review_states_dueAt` ON `review_states` (`dueAt`)")
        db.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '11')",
        )
    }

    private fun seedVersionElevenRows(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES($TRACK_ID, '$TRACK_UUID', 'Every Memory', 'Paper Satellites', 200000, " +
                "'en', 0, 'legacy-fingerprint-11', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, " +
                "`validityState`, `lineKey`) " +
                "VALUES(1, $TRACK_ID, 1, 1000, NULL, 1, '[00:01.00]Every memory seems to linger', " +
                "1000, 3000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, " +
                "'VALID', 'en|Every memory seems to linger|1')",
        )
    }

    private fun tableExists(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Boolean =
        db.query("PRAGMA table_info(`$table`)", emptyArray()).use { it.count > 0 }

    private fun count(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM `$table`", emptyArray()).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun identityHash(db: androidx.sqlite.db.SupportSQLiteDatabase): String =
        db.query("SELECT identity_hash FROM room_master_table WHERE id = 42", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else ""
        }

    private companion object {
        const val TRACK_ID = 1L
        const val TRACK_UUID = "44444444-1111-2222-3333-444444444444"
        /** Generated `app/schemas/.../14.json` identity hash after the lyric-version schema. */
        const val V15_IDENTITY_HASH = "a1d4c325a16302155b893b10ebc54885"
        val NEW_TABLES = listOf(
            "grammar_packs",
            "grammar_pack_lines",
            "grammar_pack_points",
            "practice_clips",
        )
    }
}
