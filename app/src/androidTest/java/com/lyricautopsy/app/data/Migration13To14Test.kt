package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Ticket 04: populated and empty v12/v13 libraries upgrade to the v15 schema. */
@RunWith(AndroidJUnit4::class)
class Migration13To14Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun freshV15DatabaseMatchesGeneratedSchemaAndCreatesVersionAndState() {
        val fresh = openFreshInMemory()
        try {
            val db = fresh.openHelper.writableDatabase
            assertEquals(V15_IDENTITY_HASH, identityHash(db))
            assertEquals(emptyMap<String, List<String>>(), diffSchema(fresh, fresh))
            assertEquals(
                setOf(
                    "tracks", "media_sources", "lyric_lines", "occurrences", "lexemes",
                    "user_lexeme_content", "tags", "lexeme_tags", "user_overrides",
                    "hidden_grammar_points", "review_events", "review_states",
                    "grammar_packs", "grammar_pack_lines", "grammar_pack_points",
                    "practice_clips", "lyric_versions", "lyric_version_sources",
                    "track_lyric_state", "schema_metadata", "language_packs",
                    "vocabulary_entries", "vocabulary_senses", "vocabulary_groups",
                    "vocabulary_memberships", "vocabulary_language_state",
                    "lexeme_study_preferences", "pending_lexeme_extractions",
                    "dictionary_package_receipts", "pronunciation_packs",
                    "pronunciation_recordings", "pronunciation_targets",
                    "pronunciation_links", "pending_pronunciations",
                ),
                tableNames(db) -"room_master_table",
            )
            val track = TrackEntity(
                externalUuid = "fresh-song",
                title = "Fresh",
                artist = null,
                durationMs = 10_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fresh-fp",
                createdAt = 100L,
            )
            runBlocking {
                val trackId = fresh.trackDao().insertTrack(track)
                val versions = fresh.lyricVersionDao().versionsForTrack(trackId)
                assertEquals(1, versions.size)
                val version = versions.single()
                assertEquals("fresh-song", version.versionUuid)
                assertEquals("原有歌词", version.displayName)
                assertEquals("LEGACY", version.splitRule)
                assertEquals("en", version.primaryLanguage)
                assertEquals(100L, version.createdAt)
                val state = fresh.trackLyricStateDao().stateFor(trackId)!!
                assertEquals("fresh-song", state.activeVersionUuid)
                assertTrue(state.showTranslations)
            }
        } finally {
            fresh.close()
        }
    }

    @Test
    fun emptyV13UpgradesToV15WithNoRowsAndMatchingSchema() {
        val fresh = openFreshInMemory()
        val freshSignature = schemaSignature(fresh.openHelper.writableDatabase)
        val migrated = openMigratedV13("empty-v13.db") { }
        try {
            val db = migrated.openHelper.writableDatabase
            assertEquals(V15_IDENTITY_HASH, identityHash(db))
            assertEquals(freshSignature, schemaSignature(db))
            for (table in listOf("lyric_versions", "lyric_version_sources", "track_lyric_state")) {
                assertEquals(0, count(db, table))
            }
        } finally {
            migrated.close()
            fresh.close()
            deleteDb("empty-v13.db")
        }
    }

    @Test
    fun populatedV13UpgradesToV15PreservingIdsAndConservativeClipLinks() = runBlocking {
        val fresh = openFreshInMemory()
        val freshSignature = schemaSignature(fresh.openHelper.writableDatabase)
        val dbName = "populated-v13-to-v15.db"
        val migrated = openMigratedV13(dbName) { seedPopulatedV13(it) }
        try {
            val db = migrated.openHelper.writableDatabase
            assertEquals(V15_IDENTITY_HASH, identityHash(db))
            assertEquals(freshSignature, schemaSignature(db))

            // Count guard / child preservation.
            assertEquals(2, count(db, "tracks"))
            assertEquals(2, count(db, "track_lyric_state"))
            assertEquals(2, count(db, "lyric_versions"))
            assertEquals(0, count(db, "lyric_version_sources"))
            assertEquals(2, count(db, "lyric_lines"))
            assertEquals(2, count(db, "occurrences"))
            assertEquals(6, count(db, "practice_clips"))
            assertEquals(1, count(db, "grammar_packs"))
            assertEquals(1, count(db, "grammar_pack_lines"))
            assertEquals(1, count(db, "grammar_pack_points"))
            assertEquals(2, count(db, "hidden_grammar_points"))
            assertEquals(0L, foreignKeyCheckCount(db))

            // One LEGACY version per old Song, including the zero-line Song.
            val versionsA = migrated.lyricVersionDao().versionsForTrack(7L)
            assertEquals(1, versionsA.size)
            with(versionsA.single()) {
                assertEquals("songA", versionUuid)
                assertEquals(7L, trackId)
                assertEquals("原有歌词", displayName)
                assertNull(fileName)
                assertEquals("en", primaryLanguage)
                assertFalse(isMixedLanguage)
                assertEquals("LEGACY", splitRule)
                assertNull(separator)
                assertNull(contentFingerprint)
                assertEquals(10L, createdAt)
            }
            val versionB = migrated.lyricVersionDao().versionsForTrack(8L).single()
            assertEquals("songB", versionB.versionUuid)
            assertNull(versionB.primaryLanguage)
            assertTrue(versionB.isMixedLanguage)
            assertEquals("LEGACY", versionB.splitRule)
            assertEquals(11L, versionB.createdAt)
            assertEquals(0, migrated.lyricVersionSourceDao().sourceFor("songA")?.length ?: 0)
            assertNull(migrated.lyricVersionSourceDao().sourceFor("songA"))
            assertNull(migrated.lyricVersionSourceDao().sourceFor("songB"))

            val stateA = migrated.trackLyricStateDao().stateFor(7L)!!
            assertEquals("songA", stateA.activeVersionUuid)
            assertTrue(stateA.showTranslations)
            val stateB = migrated.trackLyricStateDao().stateFor(8L)!!
            assertEquals("songB", stateB.activeVersionUuid)
            assertTrue(stateB.showTranslations)
            assertEquals("en", migrated.trackDao().findByExternalUuid("songA")!!.primaryLanguage)
            assertEquals(false, migrated.trackDao().findByExternalUuid("songA")!!.isMixedLanguage)

            // Rebuilt line rows keep every old field and explicit IDs; new fields are null.
            val linesA = migrated.trackDao().observeLyricLines(7L).first()
            assertEquals(listOf(11L, 12L), linesA.map { it.lyricLineId })
            assertEquals(listOf("songA", "songA"), linesA.map { it.versionUuid })
            assertEquals(listOf("Go", "Go"), linesA.map { it.normalizedText })
            assertEquals(listOf("en|Go|1", "en|Go|2"), linesA.map { it.lineKey })
            assertEquals(listOf(12000L, 15000L), linesA.map { it.rawStartTimeMs })
            assertEquals(listOf(2, 3), linesA.map { it.rawLineNumber })
            assertEquals(listOf("12000", null), linesA.map { it.inlineTimingMs })
            assertTrue(linesA.all { it.translationText == null })
            assertTrue(linesA.all { it.translationRow == null })
            assertTrue(linesA.all { it.inlineRangesJson == null })
            assertTrue(migrated.trackDao().observeLyricLines(8L).first().isEmpty())

            // Occurrence IDs and links are untouched.
            val occRows = queryRows(
                db,
                "SELECT id, lexemeId, lyricLineId, language, surface, utf16Start, utf16End, createdAt FROM occurrences ORDER BY id",
            )
            assertEquals(
                listOf(
                    listOf("14", "13", "11", "en", "Go", "0", "2", "12"),
                    listOf("15", "13", "12", "en", "Go", "4", "6", "13"),
                ),
                occRows,
            )

            // Conservative clip recovery: only exact line and owned occurrence links survive.
            val clips = migrated.practiceClipDao().observeTrackClips(7L).first()
                .associateBy { it.externalUuid }
            assertEquals(6, clips.size)
            assertClip(clips.getValue("clip-live"), id = 41, line = 11, occ = 14, version = "songA")
            assertClip(clips.getValue("clip-key-mismatch"), id = 42, line = null, occ = null, version = null)
            assertClip(clips.getValue("clip-text-mismatch"), id = 43, line = null, occ = null, version = null)
            assertClip(clips.getValue("clip-foreign-occ"), id = 44, line = 11, occ = null, version = "songA")
            assertClip(clips.getValue("clip-no-occ"), id = 45, line = 12, occ = null, version = "songA")
            assertClip(clips.getValue("clip-missing-line"), id = 46, line = null, occ = null, version = null)
            assertEquals("Go", clips.getValue("clip-key-mismatch").contextText)
            assertEquals("Past", clips.getValue("clip-text-mismatch").selectedText)
            assertEquals(14000L, clips.getValue("clip-key-mismatch").startMs)
            assertEquals(15000L, clips.getValue("clip-key-mismatch").endMs)

            // Grammar packs / standalone markers are scoped deterministically in place.
            val pack = migrated.grammarPackDao().observePack("songA").first()!!
            assertEquals(31L, pack.id)
            assertEquals("songA", pack.versionUuid)
            assertEquals(listOf("en|Go|1"), migrated.grammarPackDao().observeLines(31L).first().map { it.lineKey })
            assertEquals(listOf("type"), migrated.grammarPackDao().observePoints(32L).first().map { it.type })
            val hidden = queryRows(
                db,
                "SELECT id, versionUuid, trackExternalUuid, lineKey, pointKey FROM hidden_grammar_points ORDER BY id",
            )
            assertEquals(
                listOf(
                    listOf("34", "songA", "songA", "en|Go|1", "point"),
                    listOf("35", "offline", "offline", "other", "external"),
                ),
                hidden,
            )

            // Media evidence is nullable and revision starts at zero, with no probing.
            val media = migrated.trackDao().mediaSourcesForTrack(7L).single()
            assertEquals(4L, media.mediaSourceId)
            assertNull(media.byteSize)
            assertNull(media.audioSha256)
            assertEquals(0, media.recordingRevision)
            assertEquals("content://a", media.locator)

            // Existing children keep their IDs and sequence high-water marks.
            assertEquals(
                listOf("14", "15"),
                queryLongs(db, "SELECT id FROM occurrences ORDER BY id").map { it.toString() },
            )
            assertEquals(7L, migrated.trackDao().findByExternalUuid("songA")!!.trackId)

            db.execSQL(
                "INSERT INTO lyric_lines (trackId, versionUuid, lineOrder, rawStartTimeMs, rawEndTimeMs, " +
                    "rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText, " +
                    "language, inlineTimingMs, validityState, lineKey) VALUES (7, 'songA', 3, 16000, NULL, " +
                    "4, '[00:16]After', 16000, 18000, 'DERIVED', 'After', 'en', NULL, 'VALID', 'en|After|1')",
            )
            val newLineId = queryLong(db, "SELECT MAX(id) FROM lyric_lines")
            assertTrue("new line id $newLineId must exceed preserved high-water 95", newLineId > 95L)
            db.execSQL(
                "INSERT INTO occurrences (lexemeId, lyricLineId, language, surface, utf16Start, utf16End, createdAt) " +
                    "VALUES (13, 12, 'en', 'Go', 8, 10, 20)",
            )
            val newOccId = queryLong(db, "SELECT MAX(id) FROM occurrences")
            assertTrue("new occurrence id $newOccId must exceed preserved high-water 97", newOccId > 97L)
            val newClip = migrated.practiceClipDao().insert(
                PracticeClipEntity(
                    externalUuid = "clip-after",
                    trackId = 7L,
                    sourceVersionUuid = "songA",
                    lyricLineId = 12L,
                    lineKey = "en|Go|2",
                    lineOrder = 2,
                    contextText = "Go",
                    occurrenceId = null,
                    utf16Start = null,
                    utf16End = null,
                    selectedText = null,
                    name = "after",
                    startMs = 15000L,
                    endMs = 16000L,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = 30L,
                ),
            )
            assertTrue("new clip id $newClip must exceed preserved high-water 98", newClip > 98L)

            // Unique / version-scoped indexes accept a second version and reject collisions.
            migrated.lyricVersionDao().createVersion(
                trackId = 7L,
                displayName = "second",
                primaryLanguage = "ja",
                isMixedLanguage = true,
                createdAt = 50L,
            )
            assertEquals(2, migrated.lyricVersionDao().countForTrack(7L))
            try {
                db.execSQL(
                    "INSERT INTO practice_clips (externalUuid, trackId, lineKey, lineOrder, contextText, " +
                        "name, startMs, endMs, source, estimated, createdAt) VALUES " +
                        "('clip-after', 7, 'k', 1, 't', 'n', 0, 1, 's', 0, 1)",
                )
                fail("duplicate clip externalUuid must be rejected")
            } catch (_: SQLiteConstraintException) {
            }
        } finally {
            migrated.close()
            fresh.close()
            deleteDb(dbName)
        }
    }

    @Test
    fun populatedV12UpgradesThroughV13ToV15() = runBlocking {
        val fresh = openFreshInMemory()
        val freshSignature = schemaSignature(fresh.openHelper.writableDatabase)
        val dbName = "populated-v12-to-v15.db"
        val legacy = openRaw(dbName)
        LegacySchemaFixtures.createV12(legacy)
        seedPopulatedV12(legacy)
        legacy.version = 12
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            val db = migrated.openHelper.writableDatabase
            assertEquals(V15_IDENTITY_HASH, identityHash(db))
            assertEquals(freshSignature, schemaSignature(db))
            assertEquals(2, count(db, "tracks"))
            assertEquals(2, count(db, "track_lyric_state"))
            assertEquals(2, count(db, "lyric_versions"))
            assertEquals(2, count(db, "lyric_lines"))
            assertEquals(2, count(db, "occurrences"))
            assertEquals(0, count(db, "practice_clips"))
            assertEquals(1, count(db, "grammar_packs"))
            assertEquals(0L, foreignKeyCheckCount(db))
            val version = migrated.lyricVersionDao().versionsForTrack(7L).single()
            assertEquals("songA", version.versionUuid)
            assertEquals("LEGACY", version.splitRule)
            assertEquals("原有歌词", version.displayName)
            assertEquals("songA", migrated.trackLyricStateDao().stateFor(7L)!!.activeVersionUuid)
            assertEquals(
                listOf("en|Go|1", "en|Go|2"),
                migrated.trackDao().observeLyricLines(7L).first().map { it.lineKey },
            )
            val media = migrated.trackDao().mediaSourcesForTrack(7L).single()
            assertNull(media.byteSize)
            assertNull(media.audioSha256)
            assertEquals(0, media.recordingRevision)
        } finally {
            migrated.close()
            fresh.close()
            deleteDb(dbName)
        }
    }

    @Test
    fun midCopyFailureRollsBackToIntactV13AndRetryCompletes() {
        val dbName = "mid-copy-failure.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) assertTrue(dbPath.delete())
        val legacy = openRaw(dbName)
        LegacySchemaFixtures.createV13(legacy)
        seedPopulatedV13(legacy)
        legacy.execSQL(
            "CREATE TRIGGER fail_mid_copy BEFORE UPDATE ON grammar_packs " +
                "BEGIN SELECT RAISE(ABORT, 'injected mid-copy failure'); END",
        )
        legacy.version = 13
        legacy.close()

        val failing = openMigrated(dbName)
        val failure = try {
            failing.openHelper.writableDatabase
            null
        } catch (expected: Throwable) {
            expected
        } finally {
            failing.close()
        }
        assertNotNull("migration must fail on injected mid-copy trigger", failure)
        assertTrue(
            "failure should name the injected trigger: ${failure!!.message}",
            errorChain(failure).contains("injected mid-copy failure"),
        )

        // Reopen the file raw: the previous v13 schema and every row survived.
        val raw = openExistingRaw(dbName)
        try {
            assertEquals(13, raw.version)
            assertFalse(rawTableExists(raw, "lyric_versions"))
            assertFalse(rawTableExists(raw, "track_lyric_state"))
            assertTrue(rawTableExists(raw, "practice_clips"))
            assertTrue(rawColumnNames(raw, "practice_clips").contains("lyricLineId"))
            assertFalse(rawColumnNames(raw, "practice_clips").contains("sourceVersionUuid"))
            assertEquals(2, rawCount(raw, "tracks"))
            assertEquals(2, rawCount(raw, "lyric_lines"))
            assertEquals(2, rawCount(raw, "occurrences"))
            assertEquals(6, rawCount(raw, "practice_clips"))
            assertEquals(1, rawCount(raw, "grammar_packs"))
            assertEquals(
                "Go",
                rawString(raw, "SELECT normalizedText FROM lyric_lines WHERE id = 11"),
            )
            assertEquals(
                "clip-live",
                rawString(raw, "SELECT externalUuid FROM practice_clips WHERE id = 41"),
            )
            raw.execSQL("DROP TRIGGER fail_mid_copy")
        } finally {
            raw.close()
        }

        val retry = openMigrated(dbName)
        try {
            val db = retry.openHelper.writableDatabase
            assertEquals(V15_IDENTITY_HASH, identityHash(db))
            assertEquals(2, count(db, "lyric_versions"))
            assertEquals(2, count(db, "track_lyric_state"))
            assertEquals(6, count(db, "practice_clips"))
            assertEquals(2, count(db, "lyric_lines"))
            assertEquals(0L, foreignKeyCheckCount(db))
        } finally {
            retry.close()
            deleteDb(dbName)
        }
    }

    @Test
    fun preflightRejectsInconsistentV13WithoutChangingTheOldDatabase() {
        val cases = listOf(
            PreflightCase(
                label = "duplicate clip uuid",
                fragment = "duplicate practice clip externalUuid",
                expectedClipCount = 6,
                mutate = { db ->
                    db.execSQL("UPDATE practice_clips SET externalUuid = 'dup-clip' WHERE id IN (41, 42)")
                },
            ),
            PreflightCase(
                label = "orphan clip",
                fragment = "orphaned from their Song",
                expectedClipCount = 7,
                mutate = { db ->
                    db.execSQL(
                        "INSERT INTO practice_clips (id, externalUuid, trackId, lyricLineId, lineKey, " +
                            "lineOrder, contextText, name, startMs, endMs, source, estimated, createdAt) " +
                            "VALUES (47, 'orphan', 999, 11, 'en|Go|1', 1, 'Go', 'orphan', 1, 2, 'song', 0, 1)",
                    )
                },
            ),
            PreflightCase(
                label = "missing line parent",
                fragment = "lyric_lines missing a track",
                expectedClipCount = 6,
                mutate = { db ->
                    db.execSQL(
                        "INSERT INTO lyric_lines (id, trackId, lineOrder, rawStartTimeMs, rawEndTimeMs, " +
                            "rawLineNumber, rawText, startTimeMs, endTimeMs, timingSource, normalizedText, " +
                            "language, inlineTimingMs, validityState, lineKey) VALUES " +
                            "(90, 999, 1, 0, NULL, 1, '[00:00]X', 0, 1000, 'DERIVED', 'X', 'en', NULL, 'VALID', 'en|X|1')",
                    )
                },
            ),
        )
        for (case in cases) {
            val dbName = "preflight-${case.label.replace(' ', '-')}.db"
            val dbPath = context.getDatabasePath(dbName)
            dbPath.parentFile?.mkdirs()
            if (dbPath.exists()) assertTrue(dbPath.delete())
            val legacy = openRaw(dbName)
            LegacySchemaFixtures.createV13(legacy)
            seedPopulatedV13(legacy)
            case.mutate(legacy)
            legacy.version = 13
            legacy.close()

            val failing = openMigrated(dbName)
            val failure = try {
                failing.openHelper.writableDatabase
                null
            } catch (expected: Throwable) {
                expected
            } finally {
                failing.close()
            }
            assertNotNull("${case.label} must be rejected by preflight", failure)
            assertTrue(
                "${case.label}: ${errorChain(failure!!)}",
                errorChain(failure).contains(case.fragment),
            )

            val raw = openExistingRaw(dbName)
            try {
                assertEquals("${case.label} must leave v13 version", 13, raw.version)
                assertFalse(rawTableExists(raw, "lyric_versions"))
                assertEquals(case.expectedClipCount, rawCount(raw, "practice_clips"))
                assertEquals(
                    "Go",
                    rawString(raw, "SELECT normalizedText FROM lyric_lines WHERE id = 11"),
                )
            } finally {
                raw.close()
                dbPath.delete()
            }
        }
    }

    private fun assertClip(
        clip: PracticeClipEntity,
        id: Long,
        line: Long?,
        occ: Long?,
        version: String?,
    ) {
        assertEquals(id, clip.id)
        assertEquals(line, clip.lyricLineId)
        assertEquals(occ, clip.occurrenceId)
        assertEquals(version, clip.sourceVersionUuid)
    }

    private fun seedPopulatedV12(db: SQLiteDatabase) {
        seedPopulatedV13(db, includeClips = false)
    }

    private fun seedPopulatedV13(db: SQLiteDatabase, includeClips: Boolean = true) {
        db.execSQL(
            "INSERT INTO tracks (id, externalUuid, title, artist, durationMs, primaryLanguage, " +
                "isMixedLanguage, sourceFingerprint, createdAt) VALUES " +
                "(7, 'songA', 'A', 'Artist', 60000, 'en', 0, 'fpA', 10)," +
                "(8, 'songB', 'B', 'Artist', 30000, NULL, 1, 'fpB', 11)",
        )
        db.execSQL(
            "INSERT INTO media_sources (id, trackId, sourceKind, locator, healthState, permissionState, " +
                "permissionDetail, createdAt) VALUES (4, 7, 'LOCAL_FILE', 'content://a', 'HEALTHY', " +
                "'PERSISTED', NULL, 12)",
        )
        db.execSQL(
            "INSERT INTO lyric_lines (id, trackId, lineOrder, rawStartTimeMs, rawEndTimeMs, rawLineNumber, " +
                "rawText, startTimeMs, endTimeMs, timingSource, normalizedText, language, inlineTimingMs, " +
                "validityState, lineKey) VALUES " +
                "(11, 7, 1, 12000, NULL, 2, '[00:12]Go', 12000, 15000, 'DERIVED', 'Go', 'en', '12000', 'VALID', 'en|Go|1')," +
                "(12, 7, 2, 15000, NULL, 3, '[00:15]Go', 15000, 20000, 'DERIVED', 'Go', 'en', NULL, 'VALID', 'en|Go|2')",
        )
        db.execSQL("UPDATE sqlite_sequence SET seq = 95 WHERE name = 'lyric_lines'")
        db.execSQL(
            "INSERT INTO lexemes (id, externalUuid, language, normalizedForm, displayForm, " +
                "partOfSpeech, ipa, reading, baseMeaning, meaningSource, createdAt) " +
                "VALUES (13, 'lex-13', 'en', 'go', 'Go', NULL, NULL, NULL, NULL, NULL, 12)",
        )
        db.execSQL(
            "INSERT INTO occurrences (id, lexemeId, lyricLineId, language, surface, utf16Start, " +
                "utf16End, contextualMeaning, provenance, createdAt) VALUES " +
                "(14, 13, 11, 'en', 'Go', 0, 2, NULL, 'DICTIONARY', 12)," +
                "(15, 13, 12, 'en', 'Go', 4, 6, NULL, 'DICTIONARY', 13)",
        )
        db.execSQL("UPDATE sqlite_sequence SET seq = 97 WHERE name = 'occurrences'")
        db.execSQL(
            "INSERT INTO user_lexeme_content (lexemeId, note, familiarity, hidden, updatedAt) " +
                "VALUES (13, 'note', 'KNOWN', 0, 12)",
        )
        db.execSQL(
            "INSERT INTO review_states (lexemeId, lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt) " +
                "VALUES (13, 'GOOD', 12, 100, 1, 12)",
        )
        db.execSQL(
            "INSERT INTO review_events (id, externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (1, 'evt', 13, 'GOOD', 'GOOD', 0, 1, 12, 300, 'legacy')",
        )
        db.execSQL(
            "INSERT INTO grammar_packs (id, trackExternalUuid, schemaVersion, source, lyricsFingerprint, " +
                "trackFingerprint, importedAt) VALUES (31, 'songA', 1, 'external', 'lf', 'fpA', 12)",
        )
        db.execSQL(
            "INSERT INTO grammar_pack_lines (id, packId, lineKey, lineOrder, text, textHash, language) " +
                "VALUES (32, 31, 'en|Go|1', 1, 'Go', NULL, 'en')",
        )
        db.execSQL(
            "INSERT INTO grammar_pack_points (id, lineId, type, quote, explanation, `order`, pointKey) " +
                "VALUES (33, 32, 'type', 'Go', 'hint', 0, 'point')",
        )
        db.execSQL(
            "INSERT INTO hidden_grammar_points (id, trackExternalUuid, lineKey, pointKey, createdAt) VALUES " +
                "(34, 'songA', 'en|Go|1', 'point', 13), (35, 'offline', 'other', 'external', 14)",
        )
        if (includeClips) {
            db.execSQL(
                "INSERT INTO practice_clips (id, externalUuid, trackId, lyricLineId, lineKey, lineOrder, " +
                    "contextText, occurrenceId, utf16Start, utf16End, selectedText, name, startMs, endMs, " +
                    "source, estimated, createdAt) VALUES " +
                    "(41, 'clip-live', 7, 11, 'en|Go|1', 1, 'Go', 14, 0, 2, 'Go', 'live', 12000, 13000, 'song', 0, 13)," +
                    "(42, 'clip-key-mismatch', 7, 12, 'en|Wrong|1', 2, 'Go', 14, 0, 2, 'Go', 'key', 14000, 15000, 'song', 0, 14)," +
                    "(43, 'clip-text-mismatch', 7, 12, 'en|Go|2', 2, 'Other', 14, 0, 2, 'Past', 'text', 14000, 15000, 'song', 0, 15)," +
                    "(44, 'clip-foreign-occ', 7, 11, 'en|Go|1', 1, 'Go', 15, 0, 2, 'Go', 'occ', 12000, 13000, 'song', 0, 16)," +
                    "(45, 'clip-no-occ', 7, 12, 'en|Go|2', 2, 'Go', NULL, NULL, NULL, NULL, 'plain', 15000, 16000, 'song', 0, 17)," +
                    "(46, 'clip-missing-line', 7, 999, 'en|Go|1', 1, 'Go', NULL, NULL, NULL, NULL, 'gone', 12000, 13000, 'song', 0, 18)",
            )
            db.execSQL("UPDATE sqlite_sequence SET seq = 98 WHERE name = 'practice_clips'")
        }
    }

    private fun openMigratedV13(dbName: String, seed: (SQLiteDatabase) -> Unit): LyricAutopsyDatabase {
        val legacy = openRaw(dbName)
        LegacySchemaFixtures.createV13(legacy)
        seed(legacy)
        legacy.version = 13
        legacy.close()
        return openMigrated(dbName)
    }

    private fun openMigrated(dbName: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()

    private fun openFreshInMemory(): LyricAutopsyDatabase =
        Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    private fun openRaw(dbName: String): SQLiteDatabase {
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) assertTrue(dbPath.delete())
        return SQLiteDatabase.openOrCreateDatabase(dbPath, null)
    }

    private fun openExistingRaw(dbName: String): SQLiteDatabase {
        val dbPath = context.getDatabasePath(dbName)
        return SQLiteDatabase.openDatabase(dbPath.path, null, SQLiteDatabase.OPEN_READWRITE)
    }

    private fun deleteDb(dbName: String) {
        val path: File = context.getDatabasePath(dbName)
        if (path.exists()) path.delete()
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
    }

    private fun errorChain(error: Throwable): String =
        generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" | ")

    private fun identityHash(db: SupportSQLiteDatabase): String =
        db.query("SELECT identity_hash FROM room_master_table WHERE id = 42", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else ""
        }

    private fun tableNames(db: SupportSQLiteDatabase): Set<String> {
        val result = LinkedHashSet<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table', 'android_metadata') " +
                "ORDER BY name",
            emptyArray(),
        ).use { cursor ->
            while (cursor.moveToNext()) result += cursor.getString(0)
        }
        return result
    }

    private fun schemaSignature(db: SupportSQLiteDatabase): Map<String, List<String>> =
        tableNames(db).associateWith { table ->
            val lines = mutableListOf<String>()
            db.query("PRAGMA table_info(`$table`)", emptyArray()).use { cursor ->
                val name = cursor.getColumnIndex("name")
                val type = cursor.getColumnIndex("type")
                val notNull = cursor.getColumnIndex("notnull")
                val def = cursor.getColumnIndex("dflt_value")
                val pk = cursor.getColumnIndex("pk")
                while (cursor.moveToNext()) {
                    lines += "col:${cursor.getString(name)}:${cursor.getString(type)}:" +
                        "${cursor.getInt(notNull)}:${if (cursor.isNull(def)) "null" else cursor.getString(def)}:" +
                        cursor.getInt(pk)
                }
            }
            val indexNames = mutableListOf<Pair<String, Int>>()
            db.query("PRAGMA index_list(`$table`)", emptyArray()).use { cursor ->
                val name = cursor.getColumnIndex("name")
                val unique = cursor.getColumnIndex("unique")
                while (cursor.moveToNext()) {
                    indexNames += cursor.getString(name) to cursor.getInt(unique)
                }
            }
            indexNames.sortedBy { it.first }.forEach { (index, unique) ->
                val cols = mutableListOf<String>()
                db.query("PRAGMA index_info(`$index`)", emptyArray()).use { cursor ->
                    val name = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) cols += cursor.getString(name)
                }
                lines += "idx:$index:$unique:${cols.joinToString(",")}"
            }
            val fks = mutableListOf<String>()
            db.query("PRAGMA foreign_key_list(`$table`)", emptyArray()).use { cursor ->
                val parent = cursor.getColumnIndex("table")
                val from = cursor.getColumnIndex("from")
                val to = cursor.getColumnIndex("to")
                val onDelete = cursor.getColumnIndex("on_delete")
                val onUpdate = cursor.getColumnIndex("on_update")
                while (cursor.moveToNext()) {
                    fks += "fk:${cursor.getString(parent)}:${cursor.getString(from)}:" +
                        "${cursor.getString(to)}:${cursor.getString(onDelete)}:${cursor.getString(onUpdate)}"
                }
            }
            lines + fks.sorted()
        }

    private fun diffSchema(left: LyricAutopsyDatabase, right: LyricAutopsyDatabase): Map<String, List<String>> {
        val a = schemaSignature(left.openHelper.writableDatabase)
        val b = schemaSignature(right.openHelper.writableDatabase)
        return (a.keys + b.keys).associateWith { key ->
            val leftLines = a[key].orEmpty()
            val rightLines = b[key].orEmpty()
            (leftLines - rightLines.toSet()).map { "-$it" } + (rightLines - leftLines.toSet()).map { "+$it" }
        }.filterValues { it.isNotEmpty() }
    }

    private fun count(db: SupportSQLiteDatabase, table: String): Int =
        db.query("SELECT COUNT(*) FROM `$table`", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun foreignKeyCheckCount(db: SupportSQLiteDatabase): Long {
        var count = 0L
        db.query("PRAGMA foreign_key_check", emptyArray()).use { cursor ->
            while (cursor.moveToNext()) count++
        }
        return count
    }

    private fun queryLong(db: SupportSQLiteDatabase, sql: String): Long =
        db.query(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }

    private fun queryLongs(db: SupportSQLiteDatabase, sql: String): List<Long> {
        val result = mutableListOf<Long>()
        db.query(sql, emptyArray()).use { cursor ->
            while (cursor.moveToNext()) result += cursor.getLong(0)
        }
        return result
    }

    private fun queryRows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> {
        val result = mutableListOf<List<String?>>()
        db.query(sql, emptyArray()).use { cursor ->
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                }
            }
        }
        return result
    }

    private fun rawTableExists(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table))
            .use { it.moveToFirst() }

    private fun rawColumnNames(db: SQLiteDatabase, table: String): List<String> =
        db.rawQuery("PRAGMA table_info(`$table`)", emptyArray()).use { cursor ->
            val names = mutableListOf<String>()
            val name = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) names += cursor.getString(name)
            names
        }

    private fun rawCount(db: SQLiteDatabase, table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM `$table`", emptyArray()).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun rawString(db: SQLiteDatabase, sql: String): String? =
        db.rawQuery(sql, emptyArray()).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private data class PreflightCase(
        val label: String,
        val fragment: String,
        val expectedClipCount: Int,
        val mutate: (SQLiteDatabase) -> Unit,
    )

    private companion object {
        const val V15_IDENTITY_HASH = "a1d4c325a16302155b893b10ebc54885"
    }
}
