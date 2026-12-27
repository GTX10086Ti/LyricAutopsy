package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 8 -> 9 (T11.7): the one-row-per-lexeme review state arrives as one empty table.
 *
 * Every existing row — tracks, lyric lines, lexemes, occurrences, language packs,
 * the user-content layer and the T11.6 review-event history — survives untouched.
 * The new table is immediately writable, cascades with its lexeme, and starts
 * empty, which keeps "every lexeme without a state row is a new word" true right
 * after the upgrade instead of inventing a schedule for past judgements.
 */
@RunWith(AndroidJUnit4::class)
class ReviewStateMigrationTest {
    @Test
    fun migrationFromEightToNineKeepsAllDataAndAddsAWritableStateTable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_8_to_9_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        createVersionEightSchema(legacy)
        seedVersionEightRows(legacy)
        legacy.version = 8
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_8_9,
                LyricAutopsyMigrations.MIGRATION_9_10,
                LyricAutopsyMigrations.MIGRATION_10_11,
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            runBlocking {
                // Existing learning data is intact, field for field.
                val lexeme = migrated.lexemeDao().lexemes().single()
                assertEquals("残る", lexeme.normalizedForm)
                assertEquals("のこる", lexeme.reading)
                assertEquals(1, migrated.lexemeDao().occurrences().size)
                assertEquals(2, migrated.languagePackDao().packs().size)

                // The user-content layer kept every row.
                val userContentDao = migrated.userContentDao()
                assertEquals("迁移前的笔记", userContentDao.contents().single().note)
                assertEquals(setOf("日语"), userContentDao.tags().map { it.name }.toSet())

                // The T11.6 history keeps its row and stays readable, so an
                // upgraded install does not lose the judgements it already made.
                val eventDao = migrated.reviewEventDao()
                val event = eventDao.eventsForLexeme(lexeme.lexemeId).single()
                assertEquals("FORGET", event.finalRating)
                assertEquals(1_700_000_123_456L, event.occurredAt)

                // The new state table starts empty: those events predate the
                // schedule, so no due time is fabricated for them.
                val stateDao = migrated.reviewStateDao()
                assertEquals(0, stateDao.count())
                assertNull(stateDao.stateFor(lexeme.lexemeId))

                // ...and is writable immediately without touching the lexeme.
                stateDao.upsertState(
                    ReviewStateEntity(
                        lexemeId = lexeme.lexemeId,
                        lastRating = "FORGET",
                        lastReviewedAt = 1_700_000_123_456L,
                        dueAt = 1_700_086_400_000L,
                        reviewCount = 1,
                        updatedAt = 1_700_000_123_456L,
                    ),
                )
                val stored = stateDao.stateFor(lexeme.lexemeId)!!
                assertEquals("FORGET", stored.lastRating)
                assertEquals(1_700_086_400_000L, stored.dueAt)
                assertEquals(1, stored.reviewCount)
                assertEquals(lexeme, migrated.lexemeDao().lexemes().single())
                assertEquals(1, eventDao.eventsForLexeme(lexeme.lexemeId).size)

                // Deleting the lexeme takes its state with it (ON DELETE CASCADE).
                migrated.openHelper.writableDatabase.execSQL(
                    "DELETE FROM lexemes WHERE id = ${lexeme.lexemeId}",
                )
                assertEquals(0, stateDao.count())
                assertEquals(0, eventDao.count())
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    /** Exactly the v8 schema: the T09 user-content layer plus `review_events`. */
    private fun createVersionEightSchema(db: SQLiteDatabase) {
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
        db.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)",
        )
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
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)")
        db.execSQL("CREATE INDEX `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)")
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
                "`occurredAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX `index_review_events_external_uuid` " +
                "ON `review_events` (`externalUuid`)",
        )
        db.execSQL(
            "CREATE INDEX `index_review_events_lexemeId` ON `review_events` (`lexemeId`)",
        )
        db.execSQL(
            "CREATE INDEX `index_review_events_occurredAt` ON `review_events` (`occurredAt`)",
        )
        db.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '8')",
        )
    }

    private fun seedVersionEightRows(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '66666666-1111-2222-3333-444444444444', '雨上がりのフィルム', " +
                "'Paper Satellites', 225000, 'ja', 1, 'legacy-fingerprint-8', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(1, 1, 1, 1000, NULL, 1, '[00:01.00]昨日の約束が胸に残っている。', " +
                "1000, 3000, 'DERIVED', '昨日の約束が胸に残っている。', 'ja', NULL, 'VALID')",
        )
        db.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('en', '1.0.0-core', 16384, " +
                "'CC0-1.0（自建核心包）', 'INSTALLED', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('ja', '1.0.0-core', 16384, " +
                "'CC0-1.0（自建核心包）', 'INSTALLED', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `lexemes` (`id`, `externalUuid`, `language`, `normalizedForm`, " +
                "`displayForm`, `partOfSpeech`, `ipa`, `reading`, `baseMeaning`, " +
                "`meaningSource`, `createdAt`) " +
                "VALUES(1, '77777777-aaaa-bbbb-cccc-444444444444', 'ja', '残る', '残って', " +
                "'五段動詞', NULL, 'のこる', '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `occurrences` (`id`, `lexemeId`, `lyricLineId`, `language`, `surface`, " +
                "`utf16Start`, `utf16End`, `contextualMeaning`, `provenance`, `createdAt`) " +
                "VALUES(1, 1, 1, 'ja', '残って', 8, 11, '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `user_lexeme_content` (`lexemeId`, `note`, `familiarity`, `hidden`, " +
                "`updatedAt`) VALUES(1, '迁移前的笔记', 'LEARNING', 0, 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `tags` (`tagId`, `name`, `createdAt`) " +
                "VALUES(1, '日语', 1700000000000)",
        )
        db.execSQL("INSERT INTO `lexeme_tags` (`lexemeId`, `tagId`) VALUES(1, 1)")
        db.execSQL(
            "INSERT INTO `user_overrides` (`overrideId`, `lexemeId`, `field`, `value`, " +
                "`updatedAt`) VALUES(1, 1, 'MEANING', '留下（用户纠正）', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `hidden_grammar_points` (`id`, `trackExternalUuid`, `lineKey`, " +
                "`pointKey`, `createdAt`) VALUES(1, " +
                "'66666666-1111-2222-3333-444444444444', 'ja|昨日|1', 'te-form', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `review_events` (`id`, `externalUuid`, `lexemeId`, `initialRating`, " +
                "`finalRating`, `wasRerated`, `detailOpened`, `occurredAt`) VALUES(1, " +
                "'88888888-aaaa-bbbb-cccc-444444444444', 1, 'FUZZY', 'FORGET', 1, 1, " +
                "1700000123456)",
        )
    }
}
