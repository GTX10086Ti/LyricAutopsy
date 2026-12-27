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
 * 5 -> 6: adds the kana reading column to lexemes and promotes the Japanese
 * core pack. Existing learning data must survive untouched.
 */
@RunWith(AndroidJUnit4::class)
class LexemeReadingMigrationTest {
    @Test
    fun migrationFromFiveToSixKeepsLearningDataAndInstallsJapaneseCorePack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_5_to_6_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        // Exactly the v5 schema, including the lexemes table without `reading`.
        legacy.execSQL(
            "CREATE TABLE `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        )
        legacy.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        legacy.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                "VALUES(42, '0f08ba5affff1c726fbb11a02f279189')",
        )
        legacy.execSQL(
            "CREATE TABLE `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, " +
                "`durationMs` INTEGER, `primaryLanguage` TEXT, " +
                "`isMixedLanguage` INTEGER NOT NULL DEFAULT 0, " +
                "`sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        legacy.execSQL("CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)")
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_source_fingerprint` ON `tracks` (`sourceFingerprint`)",
        )
        legacy.execSQL(
            "CREATE TABLE `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, " +
                "`healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, " +
                "`permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, " +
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
            "CREATE TABLE `language_packs` (`language` TEXT NOT NULL, `version` TEXT NOT NULL, " +
                "`sizeBytes` INTEGER NOT NULL, `license` TEXT NOT NULL, " +
                "`installationState` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, " +
                "PRIMARY KEY(`language`))",
        )
        legacy.execSQL(
            "CREATE TABLE `lexemes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `language` TEXT NOT NULL, " +
                "`normalizedForm` TEXT NOT NULL, `displayForm` TEXT NOT NULL, " +
                "`partOfSpeech` TEXT, `ipa` TEXT, `baseMeaning` TEXT, " +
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
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '5')",
        )
        legacy.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '66666666-1111-2222-3333-444444444444', '雨上がりのフィルム', " +
                "'Paper Satellites', 225000, 'ja', 1, 'legacy-fingerprint-5', 1700000000000)",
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
                "`installationState`, `updatedAt`) VALUES('ja', '0.1.0-placeholder', 11010048, " +
                "'CC-BY-SA-4.0（占位，待真实词典发布时确认）', 'MISSING', 1700000000000)",
        )
        // Existing learning data without a reading (the column does not exist yet).
        legacy.execSQL(
            "INSERT INTO `lexemes` (`id`, `externalUuid`, `language`, `normalizedForm`, " +
                "`displayForm`, `partOfSpeech`, `ipa`, `baseMeaning`, `meaningSource`, `createdAt`) " +
                "VALUES(1, '77777777-aaaa-bbbb-cccc-444444444444', 'ja', '残る', '残って', " +
                "'五段動詞', NULL, '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `occurrences` (`id`, `lexemeId`, `lyricLineId`, `language`, `surface`, " +
                "`utf16Start`, `utf16End`, `contextualMeaning`, `provenance`, `createdAt`) " +
                "VALUES(1, 1, 1, 'ja', '残って', 8, 11, '留下；残留', 'DICTIONARY', 1700000000000)",
        )
        legacy.version = 5
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_5_6,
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
                // Learning data is untouched, and the new column defaults to null.
                val lexemes = migrated.lexemeDao().lexemes()
                assertEquals(1, lexemes.size)
                val stored = lexemes.single()
                assertEquals("残る", stored.normalizedForm)
                assertEquals("残って", stored.displayForm)
                assertEquals("五段動詞", stored.partOfSpeech)
                assertEquals("留下；残留", stored.baseMeaning)
                assertEquals(LexemeProvenance.DICTIONARY.storageKey, stored.meaningSource)
                assertNull(stored.reading)

                val occurrences = migrated.lexemeDao().occurrences()
                assertEquals(1, occurrences.size)
                assertEquals(8, occurrences.single().utf16Start)
                assertEquals("残って", occurrences.single().surface)

                // The new column is writable through the DAO.
                val newId = migrated.lexemeDao().insertLexeme(
                    LexemeEntity(
                        externalUuid = "88888888-aaaa-bbbb-cccc-444444444444",
                        language = "ja",
                        normalizedForm = "心に残る",
                        displayForm = "心に残っている",
                        partOfSpeech = "PHRASE",
                        ipa = null,
                        reading = "こころにのこる",
                        baseMeaning = "留在心里；难以忘怀",
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        createdAt = 1700000000000L,
                    ),
                )
                assertTrue(newId > 0L)
                assertEquals(
                    "こころにのこる",
                    migrated.lexemeDao().findLexeme("ja", "心に残る")!!.reading,
                )

                // Japanese is now an installed core pack; English keeps its row.
                val packs = migrated.languagePackDao().packs()
                val japanese = packs.first { it.language == "ja" }
                assertTrue(japanese.isInstalled)
                assertEquals("1.0.0-core", japanese.version)
                assertEquals(16_384L, japanese.sizeBytes)
                assertEquals("CC0-1.0（自建核心包）", japanese.license)
                assertTrue(japanese.updatedAt > 0L)
                val english = packs.first { it.language == "en" }
                assertEquals("1.0.0-core", english.version)
                assertTrue(english.isInstalled)
            }
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }
}
