package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 6 -> 7: the user-content layer arrives as five empty tables; every existing
 * row (tracks, lyric lines, lexemes with readings, occurrences, language packs)
 * survives untouched, and the new tables are immediately usable.
 */
@RunWith(AndroidJUnit4::class)
class UserContentMigrationTest {
    @Test
    fun migrationFromSixToSevenKeepsAllDataAndAddsAnEmptyUserLayer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_6_to_7_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        // Exactly the v6 schema (lexemes already carry `reading`).
        legacy.execSQL(
            "CREATE TABLE `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, " +
                "PRIMARY KEY(`key`))",
        )
        legacy.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        legacy.execSQL(
            "CREATE TABLE `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, " +
                "`durationMs` INTEGER, `primaryLanguage` TEXT, " +
                "`isMixedLanguage` INTEGER NOT NULL DEFAULT 0, " +
                "`sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_source_fingerprint` " +
                "ON `tracks` (`sourceFingerprint`)",
        )
        legacy.execSQL(
            "CREATE TABLE `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, " +
                "`locator` TEXT NOT NULL, `healthState` TEXT NOT NULL, " +
                "`permissionState` TEXT NOT NULL, `permissionDetail` TEXT, " +
                "`createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        legacy.execSQL("CREATE INDEX `index_media_sources_trackId` ON `media_sources` (`trackId`)")
        legacy.execSQL(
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
        legacy.execSQL("CREATE INDEX `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)")
        legacy.execSQL("CREATE INDEX `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)")
        legacy.execSQL(
            "CREATE TABLE `language_packs` (`language` TEXT NOT NULL, " +
                "`version` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, " +
                "`license` TEXT NOT NULL, `installationState` TEXT NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`language`))",
        )
        legacy.execSQL(
            "CREATE TABLE `lexemes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `language` TEXT NOT NULL, " +
                "`normalizedForm` TEXT NOT NULL, `displayForm` TEXT NOT NULL, " +
                "`partOfSpeech` TEXT, `ipa` TEXT, `reading` TEXT, `baseMeaning` TEXT, " +
                "`meaningSource` TEXT, `createdAt` INTEGER NOT NULL)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_lexemes_external_uuid` ON `lexemes` (`externalUuid`)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_lexemes_language_normalized_form` " +
                "ON `lexemes` (`language`, `normalizedForm`)",
        )
        legacy.execSQL(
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
        legacy.execSQL("CREATE INDEX `index_occurrences_lexemeId` ON `occurrences` (`lexemeId`)")
        legacy.execSQL(
            "CREATE INDEX `index_occurrences_lyricLineId` ON `occurrences` (`lyricLineId`)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_occurrences_identity` " +
                "ON `occurrences` (`lexemeId`, `lyricLineId`, `utf16Start`)",
        )
        legacy.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '6')",
        )
        legacy.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '66666666-1111-2222-3333-444444444444', '雨上がりのフィルム', " +
                "'Paper Satellites', 225000, 'ja', 1, 'legacy-fingerprint-6', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(1, 1, 1, 1000, NULL, 1, '[00:01.00]昨日の約束が胸に残っている。', " +
                "1000, 3000, 'DERIVED', '昨日の約束が胸に残っている。', 'ja', NULL, 'VALID')",
        )
        legacy.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('en', '1.0.0-core', 16384, " +
                "'CC0-1.0（自建核心包）', 'INSTALLED', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('ja', '1.0.0-core', 16384, " +
                "'CC0-1.0（自建核心包）', 'INSTALLED', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `lexemes` (`id`, `externalUuid`, `language`, `normalizedForm`, " +
                "`displayForm`, `partOfSpeech`, `ipa`, `reading`, `baseMeaning`, " +
                "`meaningSource`, `createdAt`) " +
                "VALUES(1, '77777777-aaaa-bbbb-cccc-444444444444', 'ja', '残る', '残って', " +
                "'五段動詞', NULL, 'のこる', '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `occurrences` (`id`, `lexemeId`, `lyricLineId`, `language`, `surface`, " +
                "`utf16Start`, `utf16End`, `contextualMeaning`, `provenance`, `createdAt`) " +
                "VALUES(1, 1, 1, 'ja', '残って', 8, 11, '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        legacy.version = 6
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_6_7,
                LyricAutopsyMigrations.MIGRATION_7_8,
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
                // Existing learning data, including the kana reading, is intact.
                val lexemes = migrated.lexemeDao().lexemes()
                assertEquals(1, lexemes.size)
                val stored = lexemes.single()
                assertEquals("残る", stored.normalizedForm)
                assertEquals("のこる", stored.reading)
                assertEquals("留下；残留", stored.baseMeaning)
                assertEquals(1, migrated.lexemeDao().occurrences().size)
                assertEquals(2, migrated.languagePackDao().packs().size)

                // The new layer starts empty...
                val userContentDao = migrated.userContentDao()
                assertTrue(userContentDao.contents().isEmpty())
                assertTrue(userContentDao.tags().isEmpty())
                assertTrue(userContentDao.overrides().isEmpty())
                assertTrue(userContentDao.hiddenGrammarPoints().isEmpty())

                // ...and is writable immediately, without touching the source row.
                val repository = UserContentRepositoryImpl(userContentDao, migrated.lexemeDao())
                repository.setNote(stored.lexemeId, "迁移后写笔记")
                repository.addTag(stored.lexemeId, "日语")
                repository.setFamiliarity(stored.lexemeId, Familiarity.LEARNING)
                repository.setOverride(
                    stored.lexemeId,
                    UserOverrideField.MEANING,
                    "留下（用户纠正）",
                )

                val content = repository.observeContent(stored.lexemeId).first()!!
                assertEquals("迁移后写笔记", content.note)
                assertEquals(Familiarity.LEARNING, content.familiarity)
                assertFalse(content.hidden)
                assertEquals(listOf("日语"), repository.observeTags(stored.lexemeId).first())
                assertEquals(
                    stored.copy(),
                    migrated.lexemeDao().lexemes().single(),
                )
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }
}
