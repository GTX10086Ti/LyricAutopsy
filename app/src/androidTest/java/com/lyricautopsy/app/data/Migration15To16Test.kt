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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Migration15To16Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "ticket02-v15.db"
    private val newTables = setOf(
        "dictionary_package_receipts",
        "pronunciation_packs",
        "pronunciation_recordings",
        "pronunciation_targets",
        "pronunciation_links",
        "pending_pronunciations",
    )

    @Before
    fun cleanStart() {
        context.deleteDatabase(name)
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    @Test
    fun freshAndEmptyUpgradedV16HaveIdenticalSchemaAndDefaults() {
        var freshSignature: Map<String, List<String>> = emptyMap()
        freshDatabase { room ->
            freshSignature = schemaSignature(room.openHelper.writableDatabase)
        }
        createV15Fixture { }
        withRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(16, db.version)
            assertEquals(freshSignature, schemaSignature(db))
            assertFalse(db.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
            for (table in newTables) {
                assertFalse(table, db.query("SELECT 1 FROM $table").use { it.moveToFirst() })
            }
            assertFalse(db.query("SELECT 1 FROM lexemes").use { it.moveToFirst() })
            assertFalse(db.query("SELECT 1 FROM occurrences").use { it.moveToFirst() })
            assertEquals(
                setOf("index_lexemes_external_uuid", "index_lexemes_recognition"),
                indexNames(db, "lexemes"),
            )
            assertEquals(
                setOf("index_occurrences_lexemeId", "index_occurrences_span"),
                indexNames(db, "occurrences"),
            )
            assertEquals("0", columnDefault(db, "lexemes", "learnerCreated"))
            assertNull(columnDefault(db, "lexemes", "recognitionDefault"))
            assertEquals("0", columnDefault(db, "occurrences", "manuallyAssigned"))
            assertEquals("0", columnDefault(db, "occurrences", "legacySpanSlot"))
            assertEquals("1", columnDefault(db, "pronunciation_packs", "enabled"))
            assertEquals("0", columnDefault(db, "pronunciation_recordings", "sourceOrder"))
            assertEquals("0", columnDefault(db, "pronunciation_targets", "flagged"))
            assertEquals("0", columnDefault(db, "pronunciation_links", "sortOrder"))
        }
    }

    @Test
    fun populatedUpgradePreservesLibraryLinksHistoryAndSchedules() {
        createV15Fixture { seedPopulatedV15(it) }
        val before = rawV15Snapshot()
        var freshSignature: Map<String, List<String>> = emptyMap()
        freshDatabase { room ->
            freshSignature = schemaSignature(room.openHelper.writableDatabase)
        }
        withRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(16, db.version)
            assertEquals(freshSignature, schemaSignature(db))
            assertEquals(before, snapshot(db))
            assertFalse(db.query("PRAGMA foreign_key_check").use { it.moveToFirst() })

            // Every v1.3 lexeme becomes its group's initial recognition default.
            val lexemes = room.lexemeDao().lexemes()
            assertEquals(listOf(1L, 2L, 3L, 4L, 5L), lexemes.map { it.lexemeId })
            assertTrue(lexemes.all { it.recognitionDefault == 1 })
            assertTrue(lexemes.all { !it.learnerCreated && it.recallCue == null })
            assertTrue(room.lexemeDao().recognitionDefaultViolations().isEmpty())
            assertEquals(1L, room.lexemeDao().findLexeme("ja", "生")!!.lexemeId)
            assertEquals("uuid-sei", room.lexemeDao().findLexeme("ja", "生")!!.externalUuid)
            assertEquals("なま", room.lexemeDao().findLexeme("ja", "生")!!.reading)

            // Occurrence IDs and clip links survive; only the extra legacy
            // same-range row gets its old ID as the protected slot.
            val occurrences = room.lexemeDao().occurrences()
            assertEquals(listOf(10L, 11L, 12L, 13L), occurrences.map { it.occurrenceId })
            assertTrue(occurrences.all { !it.manuallyAssigned })
            assertEquals(0L, occurrences.first { it.occurrenceId == 10L }.legacySpanSlot)
            assertEquals(12L, occurrences.first { it.occurrenceId == 12L }.legacySpanSlot)
            assertEquals(0L, occurrences.first { it.occurrenceId == 11L }.legacySpanSlot)
            val collided = room.lexemeDao().occurrencesAtSpan(5L, 0, 1)
            assertEquals(listOf(10L, 12L), collided.map { it.occurrenceId })
            assertEquals(listOf(0L, 12L), collided.map { it.legacySpanSlot })
            assertTrue(room.lexemeDao().spanHasLegacySlot(5L, 0, 1))
            assertFalse(room.lexemeDao().spanHasLegacySlot(5L, 2, 3))

            // Open the linked clip and the next due card.
            val clip = room.practiceClipDao().clipsForTrack(1L).single()
            assertEquals(11L, clip.occurrenceId)
            assertEquals(120L, clip.startMs)
            assertEquals(800L, clip.endMs)
            val linkedOccurrence = room.lexemeDao().occurrences()
                .first { it.occurrenceId == clip.occurrenceId }
            assertEquals(1L, linkedOccurrence.lexemeId)
            val queue = room.lexemeDao().observeLexemeEntries(listOf("ja"), 1_000L).first()
            assertEquals(listOf(1L), queue.map { it.lexemeId })
            assertEquals("生", queue.single().normalizedForm)
            assertEquals(100L, room.reviewStateDao().stateFor(1L)!!.dueAt)

            // Corrections, groups, preferences, tags and history stay attached.
            assertEquals(
                "せい",
                db.query("SELECT value FROM user_overrides WHERE lexemeId = 1 AND field = 'READING'")
                    .use { if (it.moveToFirst()) it.getString(0) else null },
            )
            assertEquals(
                1,
                db.query("SELECT COUNT(*) FROM lexeme_tags WHERE lexemeId = 1").use {
                    if (it.moveToFirst()) it.getInt(0) else 0
                },
            )
            assertEquals(
                "FORCE",
                db.query("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = 1").use {
                    if (it.moveToFirst()) it.getString(0) else null
                },
            )
            assertEquals(2, room.reviewStateDao().count())
            assertEquals(
                "第一组",
                db.query("SELECT displayName FROM vocabulary_groups WHERE language = 'ja' AND groupKey = 'g1'")
                    .use { if (it.moveToFirst()) it.getString(0) else null },
            )

            // High-water marks survive: new rows continue past old sequences.
            val peerId = room.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-new-peer",
                    language = "ja",
                    normalizedForm = "生",
                    displayForm = "生",
                    partOfSpeech = null,
                    ipa = null,
                    reading = "せい",
                    baseMeaning = null,
                    meaningSource = null,
                    createdAt = 2L,
                    recognitionDefault = null,
                ),
            )
            assertEquals(51L, peerId)
            assertEquals(1L, room.lexemeDao().findLexeme("ja", "生")!!.lexemeId)
            assertTrue(room.lexemeDao().recognitionDefaultViolations().isEmpty())
            val newOccurrenceId = room.lexemeDao().insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = peerId,
                        lyricLineId = 5L,
                        language = "ja",
                        surface = "と",
                        utf16Start = 1,
                        utf16End = 2,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 2L,
                    ),
                ),
            ).single()
            assertEquals(71L, newOccurrenceId)

            // A new same-range occurrence is rejected even for another lexeme.
            val collision = room.lexemeDao().insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = peerId,
                        lyricLineId = 5L,
                        language = "ja",
                        surface = "生",
                        utf16Start = 2,
                        utf16End = 3,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 2L,
                    ),
                ),
            )
            assertEquals(listOf(-1L), collision)
            val protected = room.lexemeDao().insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = peerId,
                        lyricLineId = 5L,
                        language = "ja",
                        surface = "生",
                        utf16Start = 0,
                        utf16End = 1,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 2L,
                    ),
                ),
            )
            assertEquals(listOf(-1L), protected)
            val rawRejected = runCatching {
                db.execSQL(
                    "INSERT INTO occurrences (lexemeId, lyricLineId, language, surface, " +
                        "utf16Start, utf16End, createdAt) VALUES ($peerId, 5, 'ja', '生', 2, 3, 2)",
                )
            }.exceptionOrNull()
            assertTrue(rawRejected is SQLiteConstraintException)
        }
    }

    @Test
    fun injectedFailureLeavesIntactV15AndRetrySucceeds() {
        createV15Fixture { seedPopulatedV15(it) }
        val before = rawV15Snapshot()
        val failing = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lexemes ADD COLUMN learnerCreated INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lexemes ADD COLUMN recallCue TEXT")
                db.execSQL("ALTER TABLE lexemes ADD COLUMN recognitionDefault INTEGER")
                db.execSQL("UPDATE lexemes SET recognitionDefault = 1")
                db.execSQL("ALTER TABLE occurrences ADD COLUMN manuallyAssigned INTEGER NOT NULL DEFAULT 0")
                error("injected failure mid-upgrade")
            }
        }
        val failure = runCatching {
            withRoom(failing) { it.openHelper.writableDatabase }
        }.exceptionOrNull()
        assertTrue(
            "failure should name the injected error: $failure",
            generateSequence(failure) { it.cause }.any { it.message == "injected failure mid-upgrade" },
        )

        val raw = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        raw.use { db ->
            assertEquals(15, db.version)
            assertFalse(rawColumnNames(db, "lexemes").contains("learnerCreated"))
            assertFalse(rawColumnNames(db, "lexemes").contains("recognitionDefault"))
            assertFalse(rawColumnNames(db, "occurrences").contains("legacySpanSlot"))
            assertEquals(before, rawSnapshot(db))
            assertFalse(
                db.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'pronunciation_links'",
                    emptyArray(),
                ).use { it.moveToFirst() },
            )
        }

        withRoom { room ->
            val db = room.openHelper.writableDatabase
            assertEquals(16, db.version)
            assertEquals(before, snapshot(db))
            assertTrue(room.lexemeDao().recognitionDefaultViolations().isEmpty())
        }
    }

    @Test
    fun freshV16EnforcesConstraintsAndCascades() {
        freshDatabase { room ->
            val db = room.openHelper.writableDatabase
            db.execSQL(
                "INSERT INTO tracks (id, externalUuid, sourceFingerprint, createdAt) " +
                    "VALUES (1, 't', 'fp', 1)",
            )
            db.execSQL(
                "INSERT INTO lyric_versions (versionUuid, trackId, displayName, splitRule, createdAt) " +
                    "VALUES ('v', 1, 'v', 'NONE', 1)",
            )
            db.execSQL(
                "INSERT INTO lyric_lines (id, trackId, versionUuid, lineOrder, rawStartTimeMs, " +
                    "rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText, " +
                    "validityState, lineKey) VALUES (5, 1, 'v', 0, 100, 1, '生', 100, 900, " +
                    "'LINE', '生', 'VALID', 'l')",
            )
            db.execSQL(
                "INSERT INTO lexemes (id, externalUuid, language, normalizedForm, displayForm, " +
                    "createdAt, recognitionDefault) VALUES (1, 'l1', 'ja', '生', '生', 1, 1), " +
                    "(2, 'l2', 'ja', '生', '生', 1, NULL)",
            )
            // A second designated default is rejected; NULL peers are allowed.
            val duplicateDefault = runCatching {
                db.execSQL(
                    "INSERT INTO lexemes (externalUuid, language, normalizedForm, displayForm, " +
                        "createdAt, recognitionDefault) VALUES ('l3', 'ja', '生', '生', 1, 1)",
                )
            }.exceptionOrNull()
            assertTrue(duplicateDefault is SQLiteConstraintException)

            // Unique span rejects a duplicate slot 0 even for a different lexeme.
            db.execSQL(
                "INSERT INTO occurrences (id, lexemeId, lyricLineId, language, surface, " +
                    "utf16Start, utf16End, createdAt) VALUES (1, 1, 5, 'ja', '生', 0, 1, 1)",
            )
            val duplicateSpan = runCatching {
                db.execSQL(
                    "INSERT INTO occurrences (lexemeId, lyricLineId, language, surface, " +
                        "utf16Start, utf16End, createdAt) VALUES (2, 5, 'ja', '生', 0, 1, 1)",
                )
            }.exceptionOrNull()
            assertTrue(duplicateSpan is SQLiteConstraintException)

            // Pronunciation constraints: one preferred link per target, NULLs allowed.
            db.execSQL(
                "INSERT INTO pronunciation_packs (packUuid, language, displayName, priority) " +
                    "VALUES ('p', 'ja', 'Pack', 0)",
            )
            db.execSQL(
                "INSERT INTO pronunciation_recordings (recordingUuid, packUuid, label, " +
                    "contentSha256, byteSize, durationMs) VALUES ('a', 'p', 'A', 'h', 1, 1), " +
                    "('b', 'p', 'B', 'h', 1, 1)",
            )
            db.execSQL(
                "INSERT INTO pronunciation_targets (id, lexemeId, language, normalizedForm, " +
                    "displayForm) VALUES (1, 1, 'ja', '生', '生')",
            )
            db.execSQL(
                "INSERT INTO pronunciation_links (targetId, recordingUuid, kind, preferred) " +
                    "VALUES (1, 'a', 'PERSONAL', 1), (1, 'b', 'PERSONAL', NULL)",
            )
            val secondPreferred = runCatching {
                db.execSQL("UPDATE pronunciation_links SET preferred = 1 WHERE recordingUuid = 'b'")
            }.exceptionOrNull()
            assertTrue(secondPreferred is SQLiteConstraintException)

            // Deleting a pack cascades its recordings; deleting a lexeme keeps
            // pending requests with a null lexeme reference.
            db.execSQL(
                "INSERT INTO pending_pronunciations (requestUuid, language, selectedText, " +
                    "lexemeId, createdAt) VALUES ('req', 'ja', '生', 1, 1)",
            )
            db.execSQL("DELETE FROM pronunciation_packs WHERE packUuid = 'p'")
            assertFalse(db.query("SELECT 1 FROM pronunciation_recordings").use { it.moveToFirst() })
            db.execSQL("DELETE FROM lexemes WHERE id = 1")
            assertFalse(db.query("SELECT 1 FROM occurrences").use { it.moveToFirst() })
            assertNull(
                db.query("SELECT lexemeId FROM pending_pronunciations WHERE requestUuid = 'req'")
                    .use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null },
            )
        }
    }

    private fun createV15Fixture(seed: (SupportSQLiteDatabase) -> Unit) {
        val path = context.getDatabasePath(name)
        path.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(path, null).use {
            LegacySchemaFixtures.createV13(it)
            it.version = 13
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(15) {
                    override fun onCreate(db: SupportSQLiteDatabase) = error("Expected legacy database")
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        if (oldVersion < 14) LyricAutopsyMigrations.MIGRATION_13_14.migrate(db)
                        if (oldVersion < 15) LyricAutopsyMigrations.MIGRATION_14_15.migrate(db)
                    }
                }).build(),
        )
        helper.use {
            val db = it.writableDatabase
            assertEquals(15, db.version)
            seed(db)
        }
    }

    private fun withRoom(
        migration: Migration = LyricAutopsyMigrations.MIGRATION_15_16,
        block: suspend (LyricAutopsyDatabase) -> Unit,
    ) {
        val room = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .addMigrations(migration)
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking { block(room) }
        } finally {
            room.close()
        }
    }

    private fun freshDatabase(block: (LyricAutopsyDatabase) -> Unit) {
        val room = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            block(room)
        } finally {
            room.close()
        }
    }

    private fun seedPopulatedV15(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO tracks (id, externalUuid, title, artist, durationMs, primaryLanguage, " +
                "isMixedLanguage, sourceFingerprint, createdAt) " +
                "VALUES (1, 'song', 'Test', NULL, 25000, 'ja', 0, 'fp', 1)",
        )
        db.execSQL(
            "INSERT INTO lyric_versions (versionUuid, trackId, displayName, fileName, " +
                "primaryLanguage, isMixedLanguage, splitRule, separator, contentFingerprint, createdAt) " +
                "VALUES ('V1', 1, 'orig', NULL, 'ja', 0, 'NONE', NULL, NULL, 1), " +
                "('V2', 1, 'alt', NULL, 'ja', 0, 'NONE', NULL, NULL, 2)",
        )
        db.execSQL(
            "INSERT INTO track_lyric_state (trackId, activeVersionUuid, showTranslations) " +
                "VALUES (1, 'V1', 1)",
        )
        db.execSQL(
            "INSERT INTO lyric_lines (id, trackId, versionUuid, lineOrder, rawStartTimeMs, " +
                "rawEndTimeMs, rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, " +
                "normalizedText, language, inlineTimingMs, validityState, lineKey, translationText, " +
                "translationRow, inlineRangesJson) VALUES " +
                "(5, 1, 'V1', 0, 100, NULL, 1, '生と生', 100, 900, 'LINE', '生と生', 'ja', NULL, " +
                "'VALID', 'ja|生と生|1', NULL, NULL, NULL), " +
                "(6, 1, 'V2', 0, 100, NULL, 1, '明日', 100, 900, 'LINE', '明日', 'ja', NULL, " +
                "'VALID', 'ja|明日|1', NULL, NULL, NULL)",
        )
        db.execSQL(
            "INSERT INTO lexemes (id, externalUuid, language, normalizedForm, displayForm, " +
                "partOfSpeech, ipa, reading, baseMeaning, meaningSource, createdAt) VALUES " +
                "(1, 'uuid-sei', 'ja', '生', '生', '名詞', NULL, 'なま', '生', 'DICTIONARY', 1), " +
                "(2, 'uuid-ikiru', 'ja', '生きる', '生きる', '動詞', NULL, 'いきる', '活着', 'DICTIONARY', 1), " +
                "(3, 'uuid-happy', 'en', 'happy', 'Happy', 'adjective', '/ˈhæpi/', NULL, '快乐', 'DICTIONARY', 1), " +
                "(4, 'uuid-ashita', 'ja', '明日', '明日', '名詞', NULL, 'あした', '明天', 'DICTIONARY', 1), " +
                "(5, 'uuid-mirai', 'ja', '未来', '未来', '名詞', NULL, 'みらい', '未来', 'DICTIONARY', 1)",
        )
        db.execSQL(
            "INSERT INTO occurrences (id, lexemeId, lyricLineId, language, surface, utf16Start, " +
                "utf16End, contextualMeaning, provenance, createdAt) VALUES " +
                "(10, 1, 5, 'ja', '生', 0, 1, '生', 'DICTIONARY', 1), " +
                "(11, 1, 5, 'ja', '生', 2, 3, '生', 'DICTIONARY', 1), " +
                "(12, 2, 5, 'ja', '生', 0, 1, '活着', 'DICTIONARY', 1), " +
                "(13, 4, 6, 'ja', '明日', 0, 2, '明天', 'DICTIONARY', 1)",
        )
        db.execSQL(
            "INSERT INTO practice_clips (id, externalUuid, trackId, sourceVersionUuid, lyricLineId, " +
                "lineKey, lineOrder, contextText, occurrenceId, utf16Start, utf16End, selectedText, " +
                "name, startMs, endMs, source, estimated, createdAt) VALUES " +
                "(1, 'clip-1', 1, 'V1', 5, 'ja|生と生|1', 0, '生と生', 11, 2, 3, '生', 'second 生', " +
                "120, 800, '歌曲精听', 0, 1)",
        )
        db.execSQL(
            "INSERT INTO user_lexeme_content (lexemeId, note, familiarity, hidden, updatedAt) " +
                "VALUES (1, 'note 生', 'LEARNING', 1, 1)",
        )
        db.execSQL("INSERT INTO tags (tagId, name, createdAt) VALUES (1, 'food', 1)")
        db.execSQL("INSERT INTO lexeme_tags (lexemeId, tagId) VALUES (1, 1)")
        db.execSQL(
            "INSERT INTO user_overrides (overrideId, lexemeId, field, value, updatedAt) " +
                "VALUES (1, 1, 'READING', 'せい', 1)",
        )
        db.execSQL(
            "INSERT INTO review_states (lexemeId, lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt) " +
                "VALUES (1, 'GOOD', 100, 100, 1, 100), (4, 'GOOD', 50, 5000, 2, 50)",
        )
        db.execSQL(
            "INSERT INTO review_events (id, externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (1, 'ev-1', 1, 'GOOD', 'GOOD', 0, 0, 100, 50, 'v1')",
        )
        db.execSQL("INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (1, 'FORCE')")
        db.execSQL(
            "INSERT INTO vocabulary_entries (language, normalizedForm, displayForm, searchKey) " +
                "VALUES ('ja', '明日', '明日', '明日'), ('ja', '生', '生', '生')",
        )
        db.execSQL(
            "INSERT INTO vocabulary_senses (language, normalizedForm, senseOrder, partOfSpeech, " +
                "meaning, ipa, reading) VALUES ('ja', '明日', 0, NULL, '明天', NULL, 'あした'), " +
                "('ja', '生', 0, '名詞', '生命', NULL, 'せい')",
        )
        db.execSQL(
            "INSERT INTO vocabulary_groups (language, groupKey, displayName, selected) " +
                "VALUES ('ja', 'g1', '第一组', 1)",
        )
        db.execSQL(
            "INSERT INTO vocabulary_memberships (language, groupKey, normalizedForm) " +
                "VALUES ('ja', 'g1', '明日')",
        )
        db.execSQL(
            "INSERT INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
                "VALUES ('ja', 'SELECTED', 1)",
        )
        db.execSQL("INSERT INTO pending_lexeme_extractions (versionUuid, language) VALUES ('V2', 'ja')")
        db.execSQL(
            "INSERT INTO language_packs (language, version, sizeBytes, license, installationState, " +
                "updatedAt) VALUES ('ja', '1.0.0-core', 16384, 'CC0-1.0', 'INSTALLED', 1)",
        )
        db.execSQL("UPDATE sqlite_sequence SET seq = 50 WHERE name = 'lexemes'")
        db.execSQL("UPDATE sqlite_sequence SET seq = 70 WHERE name = 'occurrences'")
        db.execSQL("UPDATE sqlite_sequence SET seq = 9 WHERE name = 'practice_clips'")
        db.execSQL("UPDATE sqlite_sequence SET seq = 3 WHERE name = 'tags'")
        db.execSQL("UPDATE sqlite_sequence SET seq = 4 WHERE name = 'review_events'")
        db.execSQL("UPDATE sqlite_sequence SET seq = 1 WHERE name = 'user_overrides'")
    }

    private fun rawV15Snapshot(): Map<String, List<List<String?>>> {
        val raw = SQLiteDatabase.openDatabase(
            context.getDatabasePath(name).path,
            null,
            SQLiteDatabase.OPEN_READONLY,
        )
        return raw.use { rawSnapshot(it) }
    }

    private fun rawSnapshot(db: SQLiteDatabase): Map<String, List<List<String?>>> =
        snapshotTables().associate { (table, columns) ->
            table to db.rawQuery("SELECT $columns FROM `$table` ORDER BY rowid", emptyArray()).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            List(cursor.columnCount) { index ->
                                if (cursor.isNull(index)) null else cursor.getString(index)
                            },
                        )
                    }
                }
            }
        }

    private fun snapshot(db: SupportSQLiteDatabase): Map<String, List<List<String?>>> =
        snapshotTables().associate { (table, columns) ->
            table to db.query("SELECT $columns FROM `$table` ORDER BY rowid").use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            List(cursor.columnCount) { index ->
                                if (cursor.isNull(index)) null else cursor.getString(index)
                            },
                        )
                    }
                }
            }
        }

    private fun snapshotTables(): List<Pair<String, String>> = listOf(
        "tracks" to "*",
        "lyric_versions" to "*",
        "track_lyric_state" to "*",
        "lyric_lines" to "*",
        "lexemes" to "id, externalUuid, language, normalizedForm, displayForm, partOfSpeech, " +
            "ipa, reading, baseMeaning, meaningSource, createdAt",
        "occurrences" to "id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End, " +
            "contextualMeaning, provenance, createdAt",
        "practice_clips" to "*",
        "user_lexeme_content" to "*",
        "tags" to "*",
        "lexeme_tags" to "*",
        "user_overrides" to "*",
        "review_states" to "*",
        "review_events" to "*",
        "lexeme_study_preferences" to "*",
        "vocabulary_entries" to "*",
        "vocabulary_senses" to "*",
        "vocabulary_groups" to "*",
        "vocabulary_memberships" to "*",
        "vocabulary_language_state" to "*",
        "pending_lexeme_extractions" to "*",
        "language_packs" to "*",
    )

    private fun schemaSignature(db: SupportSQLiteDatabase): Map<String, List<String>> {
        val tables = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table', 'android_metadata') " +
                "ORDER BY name",
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        return tables.associateWith { table ->
            val lines = mutableListOf<String>()
            db.query("PRAGMA table_info(`$table`)").use { cursor ->
                while (cursor.moveToNext()) {
                    lines += "col:${cursor.getString(1)}:${cursor.getString(2)}:" +
                        "${cursor.getInt(3)}:${if (cursor.isNull(4)) "null" else cursor.getString(4)}:" +
                        cursor.getInt(5)
                }
            }
            val indices = mutableListOf<Pair<String, Int>>()
            db.query("PRAGMA index_list(`$table`)").use { cursor ->
                while (cursor.moveToNext()) indices += cursor.getString(1) to cursor.getInt(2)
            }
            indices.sortedBy { it.first }.forEach { (index, unique) ->
                val columns = mutableListOf<String>()
                db.query("PRAGMA index_info(`$index`)").use { cursor ->
                    while (cursor.moveToNext()) columns += cursor.getString(2)
                }
                lines += "idx:$index:$unique:${columns.joinToString(",")}"
            }
            val fks = mutableListOf<String>()
            db.query("PRAGMA foreign_key_list(`$table`)").use { cursor ->
                while (cursor.moveToNext()) {
                    fks += "fk:${cursor.getString(2)}:${cursor.getString(3)}:" +
                        "${cursor.getString(4)}:${cursor.getString(6)}:${cursor.getString(5)}"
                }
            }
            lines + fks.sorted()
        }
    }

    private fun indexNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = LinkedHashSet<String>()
        db.query("PRAGMA index_list(`$table`)").use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(1)
        }
        return names
    }

    private fun columnDefault(db: SupportSQLiteDatabase, table: String, column: String): String? =
        db.query("PRAGMA table_info(`$table`)").use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == column) {
                    return@use if (cursor.isNull(4)) null else cursor.getString(4)
                }
            }
            null
        }

    private fun rawColumnNames(db: SQLiteDatabase, table: String): List<String> {
        val names = mutableListOf<String>()
        db.rawQuery("PRAGMA table_info(`$table`)", emptyArray()).use { cursor ->
            while (cursor.moveToNext()) names += cursor.getString(1)
        }
        return names
    }
}
