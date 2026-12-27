package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 10 -> 11: every lyric line gains its stable key.
 *
 * The key is `<language>|<normalizedText>|<duplicateOrdinal>` and contains no
 * auto-increment id, so a re-parse or a restart reproduces it. Rows that already
 * exist are backfilled (never dropped), a repeated line inside one track gets
 * `...|1` / `...|2`, and the new unique index makes a duplicate key inside one
 * track impossible.
 */
@RunWith(AndroidJUnit4::class)
class LineKeyMigrationTest {
    @Test
    fun migrationFromTenToElevenBackfillsStableKeysAndKeepsEveryLine() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_10_to_11_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        createVersionTenSchema(legacy)
        seedVersionTenRows(legacy)
        legacy.version = 10
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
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
                val lines = migrated.trackDao().observeLyricLines(TRACK_ID).first()

                // No row is lost and the order is untouched.
                assertEquals(listOf(1, 2, 3), lines.map { it.lineOrder })
                assertEquals(
                    listOf(
                        "en|Every memory seems to linger|1",
                        "en|Every memory seems to linger|2",
                        "en|In the dark|1",
                    ),
                    lines.map { it.lineKey },
                )

                // Every pre-v11 column reads back exactly as it was seeded.
                val first = lines[0]
                assertEquals(1L, first.lyricLineId)
                assertEquals(TRACK_ID, first.trackId)
                assertEquals(1_000L, first.rawStartTimeMs)
                assertNull(first.rawEndTimeMs)
                assertEquals(1, first.rawLineNumber)
                assertEquals("[00:01.00]Every memory seems to linger", first.rawText)
                assertEquals(1_000L, first.startTimeMs)
                assertEquals(3_000L, first.endTimeMs)
                assertEquals(LyricTimingSource.DERIVED.storageKey, first.timingSource)
                assertEquals("Every memory seems to linger", first.normalizedText)
                assertEquals("en", first.language)
                assertNull(first.inlineTimingMs)
                assertEquals(LyricLineValidityState.VALID.storageKey, first.validityState)
                assertEquals("en|In the dark|1", lines[2].lineKey)
                assertEquals("In the dark", lines[2].normalizedText)

                // The key is stable: re-reading the same rows yields the same keys.
                assertEquals(
                    lines.map { it.lineKey },
                    migrated.trackDao().observeLyricLines(TRACK_ID).first().map { it.lineKey },
                )
            }

            // A second row with an existing key in the same track is rejected by
            // the unique index, so a re-parse cannot duplicate a line.
            try {
                migrated.openHelper.writableDatabase.execSQL(
                    "INSERT INTO `lyric_lines` (`trackId`, `versionUuid`, `lineOrder`, `rawStartTimeMs`, " +
                        "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, " +
                        "`endTimeMs`, `timingSource`, `normalizedText`, `language`, " +
                        "`inlineTimingMs`, `validityState`, `lineKey`) " +
                        "VALUES($TRACK_ID, '$TRACK_UUID', 4, 7000, NULL, 4, '[00:07.00]Every memory seems to linger', " +
                        "7000, 8000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, " +
                        "'VALID', 'en|Every memory seems to linger|1')",
                )
                fail("a duplicate (versionUuid, lineKey) pair must be rejected")
            } catch (expected: SQLiteConstraintException) {
                // The unique index did its job.
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    /**
     * The write seam fills a blank key on the way in, so no persisted row is left
     * with `""` (the value old rows and construction sites carry), and a repeated
     * line arriving in the same batch is numbered instead of rejected.
     */
    @Test
    fun theWriteSeamFillsBlankKeysBeforeInsert() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_10_to_11_write_seam_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        createVersionTenSchema(legacy)
        seedVersionTenRows(legacy)
        legacy.version = 10
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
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
                val trackDao = migrated.trackDao()
                // A second track: its own counter, starting from 1.
                val trackId = trackDao.insertTrackWithMediaSource(
                    track = TrackEntity(
                        externalUuid = "66666666-1111-2222-3333-555555555555",
                        title = "Another Song",
                        artist = "Paper Satellites",
                        durationMs = 30_000L,
                        primaryLanguage = "en",
                        sourceFingerprint = "fingerprint-11-write-seam",
                        createdAt = 1_700_000_000_000L,
                    ),
                    mediaSource = MediaSourceEntity(
                        trackId = 0L,
                        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                        locator = "content://seam/song.mp3",
                        healthState = MediaHealthState.HEALTHY.storageKey,
                        permissionState = "PERSISTED",
                        permissionDetail = null,
                        createdAt = 1_700_000_000_000L,
                    ),
                    lyricLines = listOf(
                        lyricLine(order = 1, text = "Every memory seems to linger"),
                        lyricLine(order = 2, text = "Every memory seems to linger"),
                    ),
                )

                val stored = trackDao.observeLyricLines(trackId).first()
                assertEquals(
                    listOf(
                        "en|Every memory seems to linger|1",
                        "en|Every memory seems to linger|2",
                    ),
                    stored.map { it.lineKey },
                )
                // The old track keeps its own, independently numbered keys.
                assertEquals(
                    listOf(
                        "en|Every memory seems to linger|1",
                        "en|Every memory seems to linger|2",
                        "en|In the dark|1",
                    ),
                    trackDao.observeLyricLines(TRACK_ID).first().map { it.lineKey },
                )
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    private fun lyricLine(order: Int, text: String) = LyricLineEntity(
        trackId = 0L,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    /**
     * Exactly the v10 schema: v9 plus the two T11.8 event columns. The
     * `lyric_lines` table is the pre-v11 shape — no `lineKey` column and no
     * `(trackId, lineKey)` index — so the migration has to add both.
     */
    private fun createVersionTenSchema(db: SQLiteDatabase) {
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
                "`occurredAt` INTEGER NOT NULL, `responseTimeMs` INTEGER, " +
                "`schedulerVersion` TEXT NOT NULL DEFAULT 'legacy', " +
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
            "CREATE TABLE `review_states` (`lexemeId` INTEGER NOT NULL, " +
                "`lastRating` TEXT NOT NULL, `lastReviewedAt` INTEGER NOT NULL, " +
                "`dueAt` INTEGER NOT NULL, `reviewCount` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`lexemeId`), " +
                "FOREIGN KEY(`lexemeId`) REFERENCES `lexemes`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        db.execSQL("CREATE INDEX `index_review_states_dueAt` ON `review_states` (`dueAt`)")
        db.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '10')",
        )
    }

    /** One track with three lines, of which the first two carry the same text. */
    private fun seedVersionTenRows(db: SQLiteDatabase) {
        db.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES($TRACK_ID, '66666666-1111-2222-3333-444444444444', " +
                "'Every Memory', 'Paper Satellites', 200000, 'en', 0, " +
                "'legacy-fingerprint-10', 1700000000000)",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(1, $TRACK_ID, 1, 1000, NULL, 1, '[00:01.00]Every memory seems to linger', " +
                "1000, 3000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, 'VALID')",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(2, $TRACK_ID, 2, 3000, NULL, 2, '[00:03.00]Every memory seems to linger', " +
                "3000, 5000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, 'VALID')",
        )
        db.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(3, $TRACK_ID, 3, 5000, 6500, 3, '[00:05.00]In the dark<00:06.50>', " +
                "5000, 6500, 'RAW', 'In the dark', 'en', '6500', 'VALID')",
        )
    }

    private companion object {
        const val TRACK_ID = 1L
        const val TRACK_UUID = "66666666-1111-2222-3333-444444444444"
    }
}
