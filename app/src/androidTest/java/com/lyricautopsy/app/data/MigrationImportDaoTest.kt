package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.migration.ExportedAudioFile
import com.lyricautopsy.app.migration.ExportedGrammarLine
import com.lyricautopsy.app.migration.ExportedGrammarPack
import com.lyricautopsy.app.migration.ExportedGrammarPackMetadata
import com.lyricautopsy.app.migration.ExportedGrammarPoint
import com.lyricautopsy.app.migration.ExportedHiddenGrammarPoint
import com.lyricautopsy.app.migration.ExportedLanguagePack
import com.lyricautopsy.app.migration.ExportedLexeme
import com.lyricautopsy.app.migration.ExportedLyricVersion
import com.lyricautopsy.app.migration.ExportedLyricLine
import com.lyricautopsy.app.migration.ExportedMediaSource
import com.lyricautopsy.app.migration.ExportedOccurrence
import com.lyricautopsy.app.migration.ExportedReviewEvent
import com.lyricautopsy.app.migration.ExportedReviewState
import com.lyricautopsy.app.migration.ExportedTrack
import com.lyricautopsy.app.migration.ExportedUserContent
import com.lyricautopsy.app.migration.ExportedUserOverride
import com.lyricautopsy.app.migration.MigrationAudioExport
import com.lyricautopsy.app.migration.MigrationChecksums
import com.lyricautopsy.app.migration.MigrationDataSummary
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportSnapshot
import com.lyricautopsy.app.migration.MigrationManifest
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackage
import com.lyricautopsy.app.migration.MigrationTrackExport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** T17 — transactional local import: identity preservation, merge/replace, retry. */
@RunWith(AndroidJUnit4::class)
class MigrationImportDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: MigrationImportDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.migrationImportDao()
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun identityReadsDoNotModifyAnyTable() = runBlocking {
        val before = rowCounts()
        repeat(3) { dao.librarySnapshot() }
        assertEquals(before, rowCounts())
    }

    @Test
    fun mergeKeepsExistingRowsAndInsertsNewIdentitiesWithUuidAndFingerprintPreserved() = runBlocking {
        dao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_A,
                title = "Local title",
                artist = "Local artist",
                durationMs = 10L,
                primaryLanguage = "en",
                sourceFingerprint = "fp-$TRACK_A",
                createdAt = 1L,
            ),
        )
        dao.insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = null,
                ipa = null,
                baseMeaning = "Local meaning",
                meaningSource = null,
                createdAt = 1L,
            ),
        )

        val result = dao.applyImport(snapshot(), MigrationImportMode.MERGE, emptyMap(), relinkReasons())

        assertEquals(1, result.insertedTracks)
        assertEquals(1, result.keptTracks)
        val tracks = database.openHelper.readableDatabase.query("SELECT externalUuid, title, sourceFingerprint FROM tracks ORDER BY externalUuid", arrayOf<String>())
        tracks.use { cursor ->
            val rows = mutableListOf<Triple<String, String, String>>()
            while (cursor.moveToNext()) {
                rows += Triple(cursor.getString(0), cursor.getString(1), cursor.getString(2))
            }
            assertEquals(
                listOf(
                    Triple(TRACK_A, "Local title", "fp-$TRACK_A"),
                    Triple(TRACK_B, "Incoming B", "fp-$TRACK_B"),
                ),
                rows,
            )
        }
        val lexemes = database.openHelper.readableDatabase.query("SELECT externalUuid, baseMeaning FROM lexemes", arrayOf<String>())
        lexemes.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(LEXEME, cursor.getString(0))
            assertEquals("Local meaning", cursor.getString(1))
        }
    }

    @Test
    fun replaceUpdatesConflictingSourceRowsInPlaceAndKeepsTheirLocalIds() = runBlocking {
        val localTrackId = dao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_A,
                title = "Local title",
                artist = null,
                durationMs = 10L,
                primaryLanguage = null,
                sourceFingerprint = "fp-$TRACK_A",
                createdAt = 1L,
            ),
        )
        val localLexemeId = dao.insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = null,
                ipa = null,
                baseMeaning = "Local meaning",
                meaningSource = null,
                createdAt = 1L,
            ),
        )

        val result = dao.applyImport(snapshot(), MigrationImportMode.REPLACE, emptyMap(), relinkReasons())

        assertEquals(1, result.keptTracks)
        assertEquals(1, result.keptLexemes)
        assertEquals(localTrackId, dao.trackIdFor(TRACK_A))
        assertEquals(localLexemeId, dao.lexemeIdFor(LEXEME))
        database.openHelper.readableDatabase.query("SELECT title, durationMs FROM tracks WHERE externalUuid = ?", arrayOf(TRACK_A)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("Incoming A", cursor.getString(0))
            assertEquals(120_000L, cursor.getLong(1))
        }
        database.openHelper.readableDatabase.query("SELECT baseMeaning FROM lexemes WHERE externalUuid = ?", arrayOf(LEXEME)).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("停留", cursor.getString(0))
        }
    }

    @Test
    fun aFailedImportRollsBackCompletelyAndARetrySucceeds() = runBlocking {
        val broken = snapshot().copy(
            lyricLines = snapshot().lyricLines + snapshot().lyricLines.first(),
        )
        val before = rowCounts()
        try {
            dao.applyImport(broken, MigrationImportMode.MERGE, emptyMap(), relinkReasons())
            throw AssertionError("duplicate lineKey should abort the transaction")
        } catch (expected: android.database.sqlite.SQLiteConstraintException) {
            // expected: unique (trackId, lineKey)
        }
        assertEquals(before, rowCounts())

        val result = dao.applyImport(snapshot(), MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        assertEquals(2, result.insertedTracks)
        assertEquals(2, rowCounts().getValue("tracks"))
        assertEquals(2, rowCounts().getValue("lyric_lines"))
    }

    @Test
    fun missingAudioIsStoredAsAnExplicitRelinkingStateInsteadOfAHealthySource() = runBlocking {
        dao.applyImport(snapshot(), MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        val trackId = dao.trackIdFor(TRACK_A)!!
        val source = database.trackDao().mediaSourcesForTrack(trackId).single()

        assertEquals(MediaHealthState.STALE_PERMISSION.storageKey, source.healthState)
        assertEquals("RELINK_REQUIRED", source.permissionState)
        assertTrue(source.permissionDetail.orEmpty().contains("重新关联"))
        assertEquals("content://fixture/audio/a", source.locator)
    }

    @Test
    fun pronunciationOverridesSurviveFullPackageImportAlongsideMeaning() = runBlocking {
        val base = snapshot()
        val entry = base.userContent.single().copy(
            overrides = listOf(
                ExportedUserOverride(UserOverrideField.IPA.storageKey, "/ˈlɪŋɡə/", 2L),
                ExportedUserOverride(UserOverrideField.MEANING.storageKey, "久久不散", 2L),
            ),
        )
        dao.applyImport(
            base.copy(userContent = listOf(entry)),
            MigrationImportMode.MERGE,
            emptyMap(),
            relinkReasons(),
        )

        val overrides = database.userContentDao().overrides().associate { it.field to it.value }
        assertEquals("/ˈlɪŋɡə/", overrides[UserOverrideField.IPA.storageKey])
        assertEquals("久久不散", overrides[UserOverrideField.MEANING.storageKey])
    }

    @Test
    fun packedAudioUsesTheCopiedLocatorAndAHealthyState() = runBlocking {
        dao.applyImport(
            snapshot(),
            MigrationImportMode.MERGE,
            mapOf(TRACK_A to "file:///app/migration-import-audio/a.mp3"),
            emptyMap(),
        )
        val trackId = dao.trackIdFor(TRACK_A)!!
        val source = database.trackDao().mediaSourcesForTrack(trackId).single()
        assertEquals("file:///app/migration-import-audio/a.mp3", source.locator)
        assertEquals(MediaHealthState.HEALTHY.storageKey, source.healthState)
        assertEquals("APP_PRIVATE", source.permissionState)
    }

    @Test
    fun replaceRestoresAnExportedReviewStateWhenTheLocalLexemeHasNone() = runBlocking {
        dao.insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = null,
                ipa = null,
                baseMeaning = "Local meaning",
                meaningSource = null,
                createdAt = 1L,
            ),
        )
        val lexemeId = dao.lexemeIdFor(LEXEME)!!
        assertFalse(dao.hasReviewState(lexemeId))

        dao.applyImport(snapshot(), MigrationImportMode.REPLACE, emptyMap(), relinkReasons())

        // REPLACE 不能因为 UPDATE 命中 0 行而丢掉导出的复习状态。
        assertTrue(dao.hasReviewState(lexemeId))
        database.openHelper.readableDatabase.query(
            "SELECT lastRating, lastReviewedAt, dueAt, reviewCount, updatedAt FROM review_states WHERE lexemeId = ?",
            arrayOf(lexemeId.toString()),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals("KNOW", cursor.getString(0))
            assertEquals(2L, cursor.getLong(1))
            assertEquals(3L, cursor.getLong(2))
            assertEquals(1, cursor.getInt(3))
            assertEquals(2L, cursor.getLong(4))
        }
    }

    @Test
    fun mergeRestoresLegacyVersionsStatesLinesAndVersionScopedGrammar() = runBlocking {
        val result = dao.applyImport(snapshot(), MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        assertEquals(2, result.insertedTracks)
        for ((uuid, expectedLineKey) in listOf(TRACK_A to LINE_A, TRACK_B to LINE_B)) {
            val trackId = dao.trackIdFor(uuid)!!
            val versions = database.lyricVersionDao().versionsForTrack(trackId)
            assertEquals(1, versions.size)
            val version = versions.single()
            assertEquals(uuid, version.versionUuid)
            assertEquals("原有歌词", version.displayName)
            assertNull(version.fileName)
            assertEquals("LEGACY", version.splitRule)
            assertNull(version.separator)
            assertNull(version.contentFingerprint)
            assertEquals("en", version.primaryLanguage)
            assertFalse(version.isMixedLanguage)
            assertEquals(1L, version.createdAt)
            assertNull(database.lyricVersionSourceDao().sourceFor(version.versionUuid))
            val state = database.trackLyricStateDao().stateFor(trackId)!!
            assertEquals(uuid, state.activeVersionUuid)
            assertTrue(state.showTranslations)
            val line = database.trackDao().observeLyricLines(trackId).first().single()
            assertEquals(expectedLineKey, line.lineKey)
            assertEquals(uuid, line.versionUuid)
            assertNull(line.translationText)
            assertNull(line.translationRow)
            assertNull(line.inlineRangesJson)
        }
        val pack = database.grammarPackDao().observePack(TRACK_A).first()!!
        assertEquals(TRACK_A, pack.versionUuid)
        assertEquals("grammar schema version stays independent of package/Room", 1, pack.schemaVersion)
        assertEquals(
            TRACK_A,
            database.openHelper.readableDatabase.query(
                "SELECT versionUuid FROM hidden_grammar_points WHERE trackExternalUuid = ?",
                arrayOf(TRACK_A),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getString(0)
            },
        )
        assertEquals(1, database.lexemeDao().occurrences().size)
        val restoredLanguagePack = database.languagePackDao().find("en")
        assertNotNull("language pack descriptor must be restored with the v1 backup", restoredLanguagePack)
        assertEquals("v1", restoredLanguagePack!!.version)
        assertEquals("license", restoredLanguagePack.license)
        assertEquals(LanguagePackInstallationState.INSTALLED.storageKey, restoredLanguagePack.installationState)
    }

    @Test
    fun unresolvedOccurrenceParentThrowsAndRollsBackEveryRow() = runBlocking {
        val valid = snapshot()
        val broken = valid.copy(
            occurrences = valid.occurrences.map { it.copy(lineKey = "en|Missing|99") },
        )
        val before = rowCounts()
        var failure: Throwable? = null
        try {
            dao.applyImport(broken, MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue(
            "an occurrence whose line cannot be resolved must not be skipped silently: $failure",
            failure is IllegalStateException,
        )
        assertTrue(
            "failure should name the unresolved link: ${failure?.message}",
            failure?.message.orEmpty().contains("en|Missing|99"),
        )
        assertEquals(before, rowCounts())

        val retry = dao.applyImport(valid, MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        assertEquals(2, retry.insertedTracks)
        assertEquals(2, rowCounts().getValue("lyric_lines"))
        assertEquals(1, rowCounts().getValue("occurrences"))
    }

    @Test
    fun occurrencesAndGrammarResolveTheLegacyVersionExactlyWhenAnotherVersionIsActive() = runBlocking {
        val trackId = dao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_A,
                title = "Incoming A",
                artist = "Artist",
                durationMs = 120_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$TRACK_A",
                createdAt = 1L,
            ),
        )
        val legacyLineId = insertLine(
            trackId = trackId,
            versionUuid = TRACK_A,
            lineKey = LINE_A,
            normalizedText = "Every memory seems to linger",
            lineOrder = 1,
        )
        val second = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "second",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2L,
        )
        val activeLineId = insertLine(
            trackId = trackId,
            versionUuid = second.versionUuid,
            lineKey = LINE_A,
            normalizedText = "Every memory seems to linger",
            lineOrder = 1,
        )
        assertEquals(
            1,
            database.trackLyricStateDao().activate(
                trackId = trackId,
                expectedActiveVersionUuid = TRACK_A,
                nextVersionUuid = second.versionUuid,
            ),
        )

        val result = dao.applyImport(snapshot(), MigrationImportMode.MERGE, emptyMap(), relinkReasons())
        assertEquals(1, result.keptTracks)
        assertEquals(1, result.insertedTracks)

        val occurrence = database.lexemeDao().occurrences().single()
        assertEquals(legacyLineId, occurrence.lyricLineId)
        assertNotEquals(activeLineId, occurrence.lyricLineId)

        val pack = database.grammarPackDao().observePackForVersion(TRACK_A, TRACK_A).first()
        assertNotNull("v1 Grammar Pack belongs to the deterministic LEGACY version", pack)
        assertEquals(TRACK_A, pack!!.versionUuid)
        assertNull(database.grammarPackDao().observePackForVersion(TRACK_A, second.versionUuid).first())
        database.openHelper.readableDatabase.query(
            "SELECT versionUuid FROM hidden_grammar_points WHERE trackExternalUuid = ?",
            arrayOf(TRACK_A),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(TRACK_A, cursor.getString(0))
        }
    }

    private suspend fun insertLine(
        trackId: Long,
        versionUuid: String,
        lineKey: String,
        normalizedText: String,
        lineOrder: Int,
    ): Long {
        database.trackDao().insertLyricLinesForVersion(
            trackId = trackId,
            versionUuid = versionUuid,
            lyricLines = listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = lineOrder,
                    rawStartTimeMs = 0L,
                    rawEndTimeMs = null,
                    rawLineNumber = lineOrder,
                    rawText = normalizedText,
                    startTimeMs = 0L,
                    endTimeMs = 1_000L,
                    timingSource = "RAW",
                    normalizedText = normalizedText,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = "VALID",
                    lineKey = lineKey,
                ),
            ),
        )
        return database.openHelper.readableDatabase.query(
            "SELECT id FROM lyric_lines WHERE trackId = ? AND versionUuid = ? AND lineKey = ? LIMIT 1",
            arrayOf(trackId.toString(), versionUuid, lineKey),
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getLong(0)
        }
    }

    private fun relinkReasons(): Map<String, String> = mapOf(
        TRACK_A to "音频未打包，导入后需要重新关联",
        TRACK_B to "音频未打包，导入后需要重新关联",
    )

    private fun rowCounts(): Map<String, Long> {
        val db = database.openHelper.readableDatabase
        return listOf(
            "tracks", "media_sources", "lyric_lines", "lexemes", "occurrences",
            "review_states", "review_events", "grammar_packs", "grammar_pack_lines",
            "grammar_pack_points", "user_lexeme_content", "tags", "lexeme_tags",
            "user_overrides", "hidden_grammar_points", "lyric_versions",
            "lyric_version_sources", "track_lyric_state", "practice_clips",
            "language_packs",
        ).associateWith { table ->
            db.query("SELECT COUNT(*) FROM $table", arrayOf<String>()).use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }
        }
    }

    private fun snapshot(): MigrationImportSnapshot {
        val trackA = ExportedTrack(
            externalUuid = TRACK_A,
            title = "Incoming A", artist = "Artist", durationMs = 120_000L,
            primaryLanguage = "en", isMixedLanguage = false,
            sourceFingerprint = "fp-$TRACK_A", createdAt = 1L,
            mediaSources = listOf(
                ExportedMediaSource(
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = MigrationTrackExport.exportedLocator("content://fixture/audio/a"),
                    healthState = MediaHealthState.HEALTHY.storageKey,
                    permissionState = "persisted", permissionDetail = null, createdAt = 1L,
                ),
            ),
        )
        val trackB = trackA.copy(
            externalUuid = TRACK_B, title = "Incoming B",
            sourceFingerprint = "fp-$TRACK_B", mediaSources = emptyList(),
            activeVersionUuid = TRACK_B,
        )
        val lines = listOf(
            audioLine(TRACK_A, LINE_A, "Every memory seems to linger"),
            audioLine(TRACK_B, LINE_B, "Linger again"),
        )
        val versions = listOf(TRACK_A, TRACK_B).map { uuid ->
            ExportedLyricVersion(
                trackUuid = uuid,
                versionUuid = uuid,
                displayName = "原有歌词",
                fileName = null,
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = "LEGACY",
                separator = null,
                contentFingerprint = null,
                createdAt = 1L,
                sourceText = null,
            )
        }
        val lexeme = ExportedLexeme(
            externalUuid = LEXEME, language = "en", normalizedForm = "linger",
            displayForm = "linger", partOfSpeech = "verb", ipa = "/ˈlɪŋɡər/",
            reading = null, baseMeaning = "停留", meaningSource = "DICTIONARY", createdAt = 1L,
        )
        val occurrence = ExportedOccurrence(
            lexemeUuid = LEXEME, trackUuid = TRACK_A, lineKey = LINE_A, language = "en",
            surface = "linger", utf16Start = 24, utf16End = 30,
            contextualMeaning = "上下文", provenance = null, createdAt = 1L,
        )
        val point = ExportedGrammarPoint(
            type = "tense", quote = "linger", explanation = "说明", order = 1,
            pointKey = grammarPointKey(LINE_A, "tense", "linger", 1),
        )
        val pack = ExportedGrammarPack(
            metadata = ExportedGrammarPackMetadata(
                trackExternalUuid = TRACK_A, schemaVersion = 1, source = "external-llm-request",
                model = null, promptVersion = null, explanationLanguage = "zh",
                lyricsFingerprint = "lyrics-a", trackFingerprint = "fp-$TRACK_A",
                primaryLanguage = "en", batchIndex = 1, batchTotal = 1,
                packGeneratedAt = 1L, importedAt = 2L,
            ),
            lines = listOf(
                ExportedGrammarLine(LINE_A, 1, "Every memory seems to linger", "hash", "en", listOf(point)),
            ),
            hiddenPointKeys = listOf(ExportedHiddenGrammarPoint(LINE_A, point.pointKey)),
            stateAtExport = "READY",
        )
        val sections = linkedMapOf<String, String>()
        val summary = MigrationDataSummary(tracks = 2)
        return MigrationImportSnapshot(
            packageValue = MigrationPackage(
                // This fixture covers the legacy v2 portable package; v3
                // packages require vocabulary sections and are covered by
                // MigrationV3RestoreDeviceTest.
                MigrationManifest(1L, "test", 1L, MigrationChecksums.compute(sections), summary,
                    MigrationMediaPolicy.METADATA_ONLY, schemaVersion = 2),
                sections,
            ),
            tracks = listOf(trackA, trackB),
            lyricLines = lines,
            lyricVersions = versions,
            lexemes = listOf(lexeme),
            occurrences = listOf(occurrence),
            languagePacks = listOf(ExportedLanguagePack("en", "v1", 1L, "license", "INSTALLED", 1L)),
            reviewStates = listOf(ExportedReviewState(LEXEME, "KNOW", 2L, 3L, 1, 2L)),
            reviewEvents = listOf(ExportedReviewEvent(LEXEME, "event-1", "FUZZY", "KNOW", true, true, 2L, 100L, "v1")),
            grammarPacks = listOf(pack),
            userContent = listOf(
                ExportedUserContent(LEXEME, "note", Familiarity.LEARNING.storageKey, false,
                    listOf("tag"), emptyList(), 2L),
            ),
            audioFiles = listOf(
                ExportedAudioFile(
                    trackUuid = TRACK_A,
                    sourceLocator = MigrationTrackExport.exportedLocator("content://fixture/audio/a"),
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    originalFileName = null, entryName = null, byteSize = 0L, sha256 = null,
                    status = MigrationAudioExport.MISSING, reason = "需要重新关联",
                ),
            ),
        )
    }

    private fun audioLine(trackUuid: String, lineKey: String, text: String) = ExportedLyricLine(
        trackUuid = trackUuid, lineKey = lineKey, language = "en", lineOrder = 1,
        rawText = text, rawStartTimeMs = 0L, rawEndTimeMs = null, rawLineNumber = 1,
        normalizedText = text, startTimeMs = 0L, endTimeMs = 1_000L,
        timingSource = "RAW", validityState = "VALID", inlineTimingMs = null,
    )

    private companion object {
        const val TRACK_A = "track-a"
        const val TRACK_B = "track-b"
        const val LEXEME = "lexeme-a"
        const val LINE_A = "en|Every memory seems to linger|1"
        const val LINE_B = "en|Linger again|1"
    }
}
