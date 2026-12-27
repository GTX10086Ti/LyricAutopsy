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
 * Ticket 09: a v12 library with real learning content upgrades to v13 by adding
 * one empty clip table. Nothing is re-imported or rewritten, and clips written
 * afterwards keep their identity, associations, source and estimate flag across
 * a database close/reopen (the instrumented equivalent of an app restart).
 */
@RunWith(AndroidJUnit4::class)
class PracticeClipMigrationTest {
    @Test
    fun populatedTwelveLibraryMigratesToEmptyClipTableAndClipsSurviveRestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_12_to_13_practice_clips_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) assertTrue(dbPath.delete())

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        createVersionElevenSchema(legacy)
        seedVersionElevenLibrary(legacy)
        legacy.version = 11
        legacy.close()

        var firstClipId = 0L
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
            val supportDb = migrated.openHelper.writableDatabase
            assertTrue(tableExists(supportDb, "practice_clips"))
            assertEquals(0, count(supportDb, "practice_clips"))
            // Existing layers are untouched by the upgrade.
            assertEquals(1, count(supportDb, "tracks"))
            assertEquals(2, count(supportDb, "lyric_lines"))
            assertEquals("[\"remember\":7945:8625]", scalar(supportDb, "inlineTimingMs"))
            assertEquals(1, count(supportDb, "occurrences"))
            assertEquals(1, count(supportDb, "review_events"))
            assertEquals(1, count(supportDb, "review_states"))
            // The v12 Grammar Pack layer is created empty, not re-seeded.
            assertEquals(0, count(supportDb, "grammar_packs"))

            runBlocking {
                assertEquals(
                    listOf("Every memory seems to linger", "Remember your name"),
                    migrated.trackDao().observeLyricLines(TRACK_ID).first()
                        .map { it.normalizedText },
                )
                val first = PracticeClipEntity(
                    externalUuid = "clip-uuid-1",
                    trackId = TRACK_ID,
                    lyricLineId = 2L,
                    lineKey = "en|Remember your name|1",
                    lineOrder = 2,
                    contextText = "Remember your name",
                    occurrenceId = 90L,
                    utf16Start = 8,
                    utf16End = 12,
                    selectedText = "name",
                    name = "remember",
                    startMs = 7_945L,
                    endMs = 8_625L,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = 1_000L,
                )
                val second = first.copy(
                    externalUuid = "clip-uuid-2",
                    lyricLineId = 1L,
                    lineKey = "en|Every memory seems to linger|1",
                    lineOrder = 1,
                    contextText = "Every memory seems to linger",
                    occurrenceId = null,
                    utf16Start = null,
                    utf16End = null,
                    selectedText = null,
                    name = "cross line",
                    startMs = 2_900L,
                    endMs = 7_300L,
                    estimated = true,
                    createdAt = 2_000L,
                )
                val dao = migrated.practiceClipDao()
                firstClipId = dao.insert(first)
                dao.insert(second)
                // Ticket 10: renaming touches only the name column.
                dao.renameById(firstClipId, "renamed remember")
                assertEquals(
                    listOf("clip-uuid-2", "clip-uuid-1"),
                    dao.observeTrackClips(TRACK_ID).first().map { it.externalUuid },
                )
                assertEquals(1, dao.countForLine(TRACK_ID, 2L))
            }
        } finally {
            migrated.close()
        }

        // Restart: reopen the same file and read the rows back without any
        // re-import or re-seeding.
        val reopened = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            runBlocking {
                val clips = reopened.practiceClipDao().observeTrackClips(TRACK_ID).first()
                assertEquals(2, clips.size)
                val remember = clips.single { it.externalUuid == "clip-uuid-1" }
                assertEquals("renamed remember", remember.name)
                assertEquals(2L, remember.lyricLineId)
                assertEquals(90L, remember.occurrenceId)
                assertEquals("name", remember.selectedText)
                assertEquals(8, remember.utf16Start)
                assertEquals(12, remember.utf16End)
                assertEquals(7_945L, remember.startMs)
                assertEquals(8_625L, remember.endMs)
                assertEquals(PRACTICE_CLIP_SOURCE_SONG, remember.source)
                assertEquals(false, remember.estimated)
                assertEquals(
                    listOf("Every memory seems to linger", "Remember your name"),
                    reopened.trackDao().observeLyricLines(TRACK_ID).first()
                        .map { it.normalizedText },
                )

                // Removing one clip leaves the other row, the song and its
                // learning content exactly as they were.
                val dao = reopened.practiceClipDao()
                dao.deleteById(firstClipId)
                val survivor = dao.observeTrackClips(TRACK_ID).first().single()
                assertEquals("clip-uuid-2", survivor.externalUuid)
                assertEquals("cross line", survivor.name)
                assertEquals(2_900L, survivor.startMs)
                assertEquals(7_300L, survivor.endMs)
                assertEquals(2, reopened.trackDao().observeLyricLines(TRACK_ID).first().size)
            }
        } finally {
            reopened.close()
            if (dbPath.exists()) dbPath.delete()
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
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, " +
                "`healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, " +
                "`permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, " +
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
            "CREATE TABLE `language_packs` (`language` TEXT NOT NULL, `version` TEXT NOT NULL, " +
                "`sizeBytes` INTEGER NOT NULL, `license` TEXT NOT NULL, " +
                "`installationState` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`language`))",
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
        db.execSQL(
            "CREATE UNIQUE INDEX `index_review_events_external_uuid` " +
                "ON `review_events` (`externalUuid`)",
        )
        db.execSQL("CREATE INDEX `index_review_events_lexemeId` ON `review_events` (`lexemeId`)")
        db.execSQL(
            "CREATE INDEX `index_review_events_occurredAt` ON `review_events` (`occurredAt`)",
        )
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

    private fun seedVersionElevenLibrary(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES($TRACK_ID, '$TRACK_UUID', 'Every Memory', 'Paper Satellites', 200000, " +
                "'en', 0, 'legacy-fingerprint-12', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, " +
                "`validityState`, `lineKey`) VALUES" +
                "(1, $TRACK_ID, 1, 1000, NULL, 1, '[00:01.00]Every memory seems to linger', " +
                "1000, 3000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, " +
                "'VALID', 'en|Every memory seems to linger|1')," +
                "(2, $TRACK_ID, 2, 7200, NULL, 2, '[00:07.20]Remember your name', " +
                "7200, 10800, 'DERIVED', 'Remember your name', 'en', " +
                "'[\"remember\":7945:8625]', 'VALID', 'en|Remember your name|1')",
        )
        db.execSQL(
            "INSERT INTO `lexemes` (`id`, `externalUuid`, `language`, `normalizedForm`, " +
                "`displayForm`, `createdAt`) VALUES(9, 'lex-9', 'en', 'remember', " +
                "'remember', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `occurrences` (`id`, `lexemeId`, `lyricLineId`, `language`, " +
                "`surface`, `utf16Start`, `utf16End`, `createdAt`) " +
                "VALUES(90, 9, 2, 'en', 'Remember', 0, 8, 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `review_events` (`externalUuid`, `lexemeId`, `initialRating`, " +
                "`finalRating`, `wasRerated`, `detailOpened`, `occurredAt`, " +
                "`responseTimeMs`, `schedulerVersion`) " +
                "VALUES('event-9', 9, 'FUZZY', 'GOOD', 0, 0, 1700000001000, 2500, 'v1')",
        )
        db.execSQL(
            "INSERT INTO `review_states` (`lexemeId`, `lastRating`, `lastReviewedAt`, " +
                "`dueAt`, `reviewCount`, `updatedAt`) " +
                "VALUES(9, 'GOOD', 1700000001000, 1700000860000, 1, 1700000001000)",
        )
    }

    private fun tableExists(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Boolean =
        db.query("PRAGMA table_info(`$table`)", emptyArray()).use { it.count > 0 }

    private fun count(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM `$table`", emptyArray()).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun scalar(db: androidx.sqlite.db.SupportSQLiteDatabase, column: String): String =
        db.query("SELECT `$column` FROM `lyric_lines` WHERE `id` = 2", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else ""
        }

    private companion object {
        const val TRACK_ID = 1L
        const val TRACK_UUID = "55555555-1111-2222-3333-444444444444"
    }
}
