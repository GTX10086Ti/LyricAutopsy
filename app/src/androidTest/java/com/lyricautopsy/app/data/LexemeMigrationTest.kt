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
 * 4 -> 5 -> 6: keeps existing learning data, adds the lexeme tables, promotes
 * the EN core pack and (with 5 -> 6) the JA core pack plus the reading column.
 * [LexemeReadingMigrationTest] pins the 5 -> 6 step on its own.
 */
@RunWith(AndroidJUnit4::class)
class LexemeMigrationTest {
    @Test
    fun migrationFromFourKeepsDataAndInstallsCorePacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_4_to_5_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        legacy.execSQL(
            "CREATE TABLE `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        )
        legacy.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        legacy.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                "VALUES(42, 'cd47462634c62a1387e64d2985499471')",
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
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '4')",
        )
        legacy.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `isMixedLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '55555555-1111-2222-3333-444444444444', 'Midnight Static', " +
                "'Paper Satellites', 225000, 'en', 0, 'legacy-fingerprint-4', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `media_sources` (`trackId`, `sourceKind`, `locator`, `healthState`, " +
                "`permissionState`, `permissionDetail`, `createdAt`) " +
                "VALUES(1, 'LOCAL_FILE', 'content://provider/audio/legacy4', 'HEALTHY', " +
                "'PERSISTED', NULL, 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `lyric_lines` (`id`, `trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(1, 1, 1, 1000, NULL, 1, '[00:01.00]Every memory seems to linger', " +
                "1000, 3000, 'DERIVED', 'Every memory seems to linger', 'en', NULL, 'VALID')",
        )
        legacy.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('en', '0.1.0-placeholder', 9437184, " +
                "'CC-BY-SA-4.0（占位，待真实词典发布时确认）', 'MISSING', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `language_packs` (`language`, `version`, `sizeBytes`, `license`, " +
                "`installationState`, `updatedAt`) VALUES('ja', '0.1.0-placeholder', 11010048, " +
                "'CC-BY-SA-4.0（占位，待真实词典发布时确认）', 'MISSING', 1700000000000)",
        )
        legacy.version = 4
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_4_5,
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
                val library = migrated.trackDao().observeLibrary().first().single()
                assertEquals("Midnight Static", library.title)
                assertEquals("en", library.primaryLanguage)
                assertEquals(
                    listOf("Every memory seems to linger"),
                    migrated.trackDao().observeLyricLines(1L).first().map { it.normalizedText },
                )
                assertEquals(
                    1,
                    migrated.trackDao().mediaSourcesForTrack(1L).size,
                )

                val packs = migrated.languagePackDao().packs()
                val english = packs.first { it.language == "en" }
                assertTrue(english.isInstalled)
                assertEquals("1.0.0-core", english.version)
                assertEquals(LanguagePackCatalog.ENGLISH_CORE_SIZE_BYTES, english.sizeBytes)
                // The migrated row is stamped like a freshly seeded one; the exact
                // value is the migration's clock, so only its presence is asserted.
                assertTrue(english.updatedAt > 0L)
                // The Japanese row was a placeholder at v4; 5 -> 6 promotes it to
                // the built-in core pack. English is promoted by 4 -> 5.
                val japanese = packs.first { it.language == "ja" }
                assertTrue(japanese.isInstalled)
                assertEquals("1.0.0-core", japanese.version)

                // New tables exist and are usable right away.
                assertTrue(migrated.lexemeDao().lexemes().isEmpty())
                assertTrue(migrated.lexemeDao().occurrences().isEmpty())
                val lexemeId = migrated.lexemeDao().insertLexeme(
                    LexemeEntity(
                        externalUuid = "44444444-aaaa-bbbb-cccc-444444444444",
                        language = "en",
                        normalizedForm = "linger",
                        displayForm = "linger",
                        partOfSpeech = "verb",
                        ipa = "/ˈlɪŋɡər/",
                        // A migrated DB has the reading column; English leaves it null.
                        reading = null,
                        baseMeaning = "逗留；萦绕不去",
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        createdAt = 1700000000000L,
                    ),
                )
                assertTrue(lexemeId > 0L)
                assertEquals(
                    "4",
                    migrated.schemaMetadataDao().observeAll().first()
                        .first { it.key == "contract_version" }
                        .value,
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
