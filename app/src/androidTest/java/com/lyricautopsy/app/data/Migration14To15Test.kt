package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration14To15Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "ticket01-v14.db"
    private val newTables = setOf(
        "vocabulary_entries", "vocabulary_senses", "vocabulary_groups", "vocabulary_memberships",
        "vocabulary_language_state", "lexeme_study_preferences", "pending_lexeme_extractions",
    )

    @Before
    fun createLegacyDatabase() {
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use {
            LegacySchemaFixtures.createV13(it)
            it.version = 13
        }
        legacyHelper().use { assertEquals(14, it.writableDatabase.version) }
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    @Test
    fun v14UpgradeCreatesVocabularyTablesWithForeignKeysAndDefaults() {
        withRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(16, db.version)
            assertEquals(newTables, vocabularyTables(db))
            assertFalse(db.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
            val defaults = db.query("PRAGMA table_info(vocabulary_groups)").use { cursor ->
                var selectedDefault: String? = null
                while (cursor.moveToNext()) if (cursor.getString(1) == "selected") selectedDefault = cursor.getString(4)
                selectedDefault
            }
            assertEquals("0", defaults)
        }
    }

    @Test
    fun populatedUpgradePreservesLibraryAndLeavesScopeAndStudyPreferencesUnset() {
        val before = populateV14()
        repeat(2) {
            withRoom { room ->
                val db = room.openHelper.writableDatabase
                assertEquals(16, db.version)
                assertEquals(before, snapshot(db))
                // WAL reads can use a different connection. Exercise the writer directly.
                try {
                    db.execSQL("INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (999, 'FORCE')")
                    throw AssertionError("Accepted a preference for a missing Lexeme")
                } catch (failure: SQLiteConstraintException) {
                    assertTrue(failure.message.orEmpty().contains("FOREIGN KEY", ignoreCase = true))
                }
                assertFalse(db.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
                for (table in newTables) {
                    assertFalse(table, db.query("SELECT 1 FROM $table").use { it.moveToFirst() })
                }
            }
        }
    }

    @Test
    fun failedRoomUpgradeRollsBackSchemaAndDataAndCanRetry() {
        val before = populateV14()
        val failing = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                LyricAutopsyMigrations.MIGRATION_14_15.migrate(db)
                db.execSQL("DELETE FROM review_events")
                error("injected failure after migration")
            }
        }
        val failure = runCatching { withRoom(failing) { it.openHelper.writableDatabase } }.exceptionOrNull()
        assertTrue(generateSequence(failure) { it.cause }.any { it.message == "injected failure after migration" })
        legacyHelper().use { helper ->
            val db = helper.writableDatabase
            assertEquals(14, db.version)
            assertTrue(vocabularyTables(db).isEmpty())
            assertEquals(before, snapshot(db))
        }
        withRoom { assertEquals(before, snapshot(it.openHelper.writableDatabase)) }
    }

    private fun legacyHelper() = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(14) {
                override fun onCreate(db: SupportSQLiteDatabase) = error("Expected a legacy database")
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    assertEquals(13, oldVersion)
                    LyricAutopsyMigrations.MIGRATION_13_14.migrate(db)
                }
            }).build(),
    )

    private fun withRoom(
        migration: Migration? = null,
        block: (LyricAutopsyDatabase) -> Unit,
    ) {
        val migrations = listOfNotNull(
            migration ?: LyricAutopsyMigrations.MIGRATION_14_15,
            LyricAutopsyMigrations.MIGRATION_15_16,
        ).toTypedArray()
        val room = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .addMigrations(*migrations)
            .allowMainThreadQueries()
            .build()
        try {
            block(room)
        } finally {
            room.close()
        }
    }

    private fun vocabularyTables(db: SupportSQLiteDatabase) =
        db.query("SELECT name FROM sqlite_master WHERE type='table'").use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }.intersect(newTables)
        }

    private fun snapshot(db: SupportSQLiteDatabase) = listOf(
        "tracks", "lyric_versions", "track_lyric_state", "lyric_lines", "lexemes", "occurrences",
        "practice_clips", "user_lexeme_content", "user_overrides", "tags", "lexeme_tags",
        "review_states", "review_events",
    ).associateWith { table ->
        // Compare the original v14 column set; v16 appends new lexeme/occurrence columns.
        val columns = when (table) {
            "lexemes" -> "id, externalUuid, language, normalizedForm, displayForm, partOfSpeech, " +
                "ipa, reading, baseMeaning, meaningSource, createdAt"
            "occurrences" -> "id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End, " +
                "contextualMeaning, provenance, createdAt"
            else -> "*"
        }
        db.query("SELECT $columns FROM $table ORDER BY rowid").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) })
            }
        }
    }

    private fun populateV14() = legacyHelper().use { helper ->
        val db = helper.writableDatabase

        db.execSQL("""INSERT INTO tracks (
            id, externalUuid, title, artist, durationMs, primaryLanguage, isMixedLanguage,
            sourceFingerprint, createdAt) VALUES
            (1,'song','Test',NULL,25000,'en',0,'fp',1)""")
        db.execSQL("""INSERT INTO lyric_versions (
            versionUuid, trackId, displayName, fileName, primaryLanguage, isMixedLanguage, splitRule,
            separator, contentFingerprint, createdAt) VALUES
            ('A',1,'A',NULL,'en',0,'LEGACY',NULL,NULL,1),
            ('B',1,'B',NULL,'en',0,'LEGACY',NULL,NULL,2)""")
        db.execSQL("""INSERT INTO track_lyric_state (
            trackId, activeVersionUuid, showTranslations) VALUES
            (1,'A',1)""")
        db.execSQL("""INSERT INTO lyric_lines (
            id, trackId, versionUuid, lineOrder, rawStartTimeMs, rawEndTimeMs, rawLineNumber, rawText,
            startTimeMs, endTimeMs, timingSource, normalizedText, language, inlineTimingMs,
            validityState, lineKey, translationText, translationRow, inlineRangesJson) VALUES
            (1,1,'A',1,1000,NULL,1,'happy happy',1000,3000,'DERIVED','happy happy','en',NULL,'VALID','line',NULL,NULL,NULL)""")
        db.execSQL("""INSERT INTO lexemes (
            id, externalUuid, language, normalizedForm, displayForm, partOfSpeech, ipa, reading,
            baseMeaning, meaningSource, createdAt) VALUES
            (1,'word1','en','happy','Happy',NULL,NULL,NULL,'glad','DICTIONARY',1),
            (2,'word2','en','future','future',NULL,NULL,NULL,NULL,NULL,1),
            (3,'word3','en','known','known',NULL,NULL,NULL,NULL,NULL,1),
            (4,'word4','ja','happy','happy',NULL,NULL,NULL,NULL,NULL,1),
            (5,'word5','en','due','due',NULL,NULL,NULL,NULL,NULL,1)""")
        db.execSQL("""INSERT INTO occurrences (
            id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End, contextualMeaning,
            provenance, createdAt) VALUES
            (1,1,1,'en','happy',0,5,'glad','DICTIONARY',1),
            (2,1,1,'en','happy',6,11,'glad','DICTIONARY',1)""")
        db.execSQL("""INSERT INTO practice_clips (
            id, externalUuid, trackId, sourceVersionUuid, lyricLineId, lineKey, lineOrder, contextText,
            occurrenceId, utf16Start, utf16End, selectedText, name, startMs, endMs, source, estimated,
            createdAt) VALUES
            (1,'clip',1,'A',1,'line',1,'happy happy',2,6,11,'happy','second',2000,3000,'歌曲精听',0,1)""")
        db.execSQL("""INSERT INTO user_lexeme_content (
            lexemeId, note, familiarity, hidden, updatedAt) VALUES
            (1,'keep','LEARNING',1,1),(3,NULL,'KNOWN',0,1),(5,NULL,'KNOWN',0,1)""")
        db.execSQL("""INSERT INTO user_overrides (
            overrideId, lexemeId, field, value, updatedAt) VALUES
            (1,1,'MEANING','my meaning',1)""")
        db.execSQL("""INSERT INTO tags (
            tagId, name, createdAt) VALUES
            (1,'ielts',1)""")
        db.execSQL("""INSERT INTO lexeme_tags (
            lexemeId, tagId) VALUES
            (1,1)""")
        db.execSQL("""INSERT INTO review_states (
            lexemeId, lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt) VALUES
            (2,'KNOW',1,101,1,1),(5,'KNOW',1,100,1,1)""")
        db.execSQL("""INSERT INTO review_events (
            id, externalUuid, lexemeId, initialRating, finalRating, wasRerated, detailOpened,
            occurredAt, responseTimeMs, schedulerVersion) VALUES
            (1,'event',5,'KNOW','KNOW',0,1,1,100,'legacy')""")
        snapshot(db)
    }
}
