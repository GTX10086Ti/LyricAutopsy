package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.8 AC1–AC3 against a real Room database: the import session writes through
 * the production [GrammarPackRoomSink], so these tests cover the manifest→pack,
 * lineKey→line and stable key→point relations as well as transactional
 * replacement. Pure key logic is unit-tested in [GrammarPackRoomSinkTest].
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackPersistenceTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private var trackId: Long = 0L

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_UUID,
                title = "Midnight Static",
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = TRACK_FINGERPRINT,
                createdAt = CREATED_AT,
            ),
        )
        trackDao.insertLyricLines(
            listOf(lyricLine(1, "Hello world"), lyricLine(2, "Sing it again")),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aConfirmedImportStoresPackLinePointRelationsAndProvenance() = runBlocking {
        val dao = database.grammarPackDao()
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines, promptVersion = "prompt-v7", model = "model-x")
        val sink = GrammarPackRoomSink(dao, pack, versionUuid = TRACK_UUID, importedAt = IMPORTED_AT)

        val result = confirm(pack, lines, sink)

        assertEquals(2, result.writtenLineCount)
        assertEquals(3, result.writtenPointCount)
        val storedPack = dao.observePack(TRACK_UUID).first()
        assertNotNull(storedPack)
        // AC2: provenance is stored as source metadata, not inferred at display time.
        assertEquals(GRAMMAR_PACK_SOURCE_EXTERNAL_LLM, storedPack!!.source)
        assertEquals("model-x", storedPack.model)
        assertEquals("prompt-v7", storedPack.promptVersion)
        assertEquals("zh", storedPack.explanationLanguage)
        assertEquals(IMPORTED_AT, storedPack.importedAt)
        assertEquals(NOW, storedPack.packGeneratedAt)
        assertEquals(lyricsFingerprintOf(lines), storedPack.lyricsFingerprint)
        assertEquals(TRACK_FINGERPRINT, storedPack.trackFingerprint)
        assertEquals(1, storedPack.batchIndex)
        assertEquals(1, storedPack.batchTotal)
        assertEquals(GRAMMAR_PACK_SCHEMA_VERSION, storedPack.schemaVersion)

        // AC1: pack → line → point relations are real rows, keyed by the stable
        // lyric line key rather than by a local lyric id.
        val storedLines = dao.observeLines(storedPack.id).first()
        assertEquals(listOf(lines[0].lineKey, lines[1].lineKey), storedLines.map { it.lineKey })
        assertEquals(listOf(1, 2), storedLines.map { it.lineOrder })
        assertEquals(listOf("Hello world", "Sing it again"), storedLines.map { it.text })
        assertTrue(storedLines.all { it.packId == storedPack.id })
        val storedPoints = storedLines.flatMap { dao.observePoints(it.id).first() }
        assertEquals(3, storedPoints.size)
        assertEquals(
            listOf("tense", "tense", "collocation"),
            storedLines.flatMap { line -> dao.observePoints(line.id).first().map { it.type } },
        )
        assertEquals(
            storedPoints.size,
            storedPoints.map { it.pointKey }.toSet().size,
        )
        assertTrue(storedPoints.all { point ->
            val line = storedLines.single { it.id == point.lineId }
            point.pointKey == grammarPointKey(
                line.lineKey,
                point.type,
                point.quote,
                point.order,
            )
        })
    }

    @Test
    fun aSecondImportUpdatesProvenanceAndKeepsLinesNotInTheNewPack() = runBlocking {
        val dao = database.grammarPackDao()
        val lines = trackDao.observeLyricLines(trackId).first()
        val firstPack = packFor(lines, promptVersion = "prompt-v7", model = "model-x")
        val firstSink = GrammarPackRoomSink(dao, firstPack, versionUuid = TRACK_UUID, importedAt = IMPORTED_AT)
        confirm(firstPack, lines, firstSink)
        val oldPack = dao.observePack(TRACK_UUID).first()!!
        val oldLines = dao.observeLines(oldPack.id).first().associateBy { it.lineKey }
        val oldSecondLinePoints = dao.observePoints(oldLines.getValue(lines[1].lineKey).id).first()
        assertTrue(oldSecondLinePoints.isNotEmpty())

        // The new pack only names line 1, with a different point. Line 2 is
        // skipped/unmentioned, so its old hints must survive the re-import.
        val secondPack = packFor(lines, promptVersion = "prompt-v8", model = "model-y").copy(
            lines = listOf(
                GrammarLine(
                    lineKey = lines[0].lineKey,
                    text = lines[0].normalizedText,
                    textHash = textHash(lines[0].normalizedText),
                    language = lines[0].language,
                    points = listOf(point("collocation", "Hello world", 1)),
                ),
            ),
        )
        val secondSink = GrammarPackRoomSink(dao, secondPack, versionUuid = TRACK_UUID, importedAt = IMPORTED_AT + 1_000L)
        val result = confirm(secondPack, lines, secondSink)
        assertEquals(1, result.writtenLineCount)
        assertEquals(1, result.writtenPointCount)

        val newPack = dao.observePack(TRACK_UUID).first()!!
        assertEquals(1, count("grammar_packs"))
        assertEquals(oldPack.id, newPack.id)
        assertEquals("prompt-v8", newPack.promptVersion)
        assertEquals("model-y", newPack.model)
        assertEquals(IMPORTED_AT + 1_000L, newPack.importedAt)
        assertEquals(GRAMMAR_PACK_SCHEMA_VERSION, newPack.schemaVersion)

        val newLines = dao.observeLines(newPack.id).first().associateBy { it.lineKey }
        assertEquals(setOf(lines[0].lineKey, lines[1].lineKey), newLines.keys)
        val rewritten = dao.observePoints(newLines.getValue(lines[0].lineKey).id).first()
        assertEquals(1, rewritten.size)
        assertEquals("collocation", rewritten.single().type)
        assertEquals("Hello world", rewritten.single().quote)
        assertEquals("A point about Hello world.", rewritten.single().explanation)
        val preserved = dao.observePoints(newLines.getValue(lines[1].lineKey).id).first()
        assertEquals(oldSecondLinePoints.map { it.pointKey }, preserved.map { it.pointKey })
        assertEquals(listOf("collocation"), preserved.map { it.type })
        assertEquals(listOf("Sing it"), preserved.map { it.quote })
        assertEquals(listOf("A point about Sing it."), preserved.map { it.explanation })
        // The new pack has one point on line 1; line 2's single point survives.
        assertEquals(2, count("grammar_pack_points"))
    }

    @Test
    fun deletingThePackCascadesItsLinesAndPoints() = runBlocking {
        val dao = database.grammarPackDao()
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines, promptVersion = "prompt-v7", model = "model-x")
        confirm(pack, lines, GrammarPackRoomSink(dao, pack, versionUuid = TRACK_UUID, importedAt = IMPORTED_AT))

        val storedPack = dao.observePack(TRACK_UUID).first()!!
        val storedLines = dao.observeLines(storedPack.id).first()
        assertTrue(storedLines.isNotEmpty())
        assertTrue(storedLines.all { dao.observePoints(it.id).first().isNotEmpty() })
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(3, count("grammar_pack_points"))

        dao.deletePackForVersion(TRACK_UUID, TRACK_UUID)

        assertNull(dao.observePack(TRACK_UUID).first())
        assertTrue(dao.observeLines(storedPack.id).first().isEmpty())
        assertEquals(0, count("grammar_packs"))
        assertEquals(0, count("grammar_pack_lines"))
        assertEquals(0, count("grammar_pack_points"))
    }

    @Test
    fun pointsForTrackGroupsStoredPointsByLineKeyAndRepeatedConfirmIsIdempotent() = runBlocking {
        val dao = database.grammarPackDao()
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines, promptVersion = "prompt-v7", model = "model-x")
        val sink = GrammarPackRoomSink(dao, pack, versionUuid = TRACK_UUID, importedAt = IMPORTED_AT)
        val session = GrammarPackImportSession(
            planGrammarPackImport(pack, expectation(lines), lines, false),
            buildGrammarPackPreview(
                planGrammarPackImport(pack, expectation(lines), lines, false),
                lines,
            ),
            trackId,
        )
        session.confirm(sink)

        val expected = mapOf(
            lines[0].lineKey to listOf(
                StoredGrammarPoint(lines[0].lineKey, "tense", "Hello", "A point about Hello.", 1),
                StoredGrammarPoint(lines[0].lineKey, "tense", "world", "A point about world.", 2),
            ),
            lines[1].lineKey to listOf(
                StoredGrammarPoint(lines[1].lineKey, "collocation", "Sing it", "A point about Sing it.", 1),
            ),
        )
        assertEquals(expected, sink.pointsFor(trackId))

        // The same session confirmed twice reuses its pack row and replaces each
        // accepted line wholesale: no duplicate pack, line or point is left.
        session.confirm(sink)
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(3, count("grammar_pack_points"))
        assertEquals(expected, sink.pointsFor(trackId))
    }

    private suspend fun confirm(
        pack: GrammarPack,
        lines: List<LyricLineEntity>,
        sink: GrammarPackSink,
    ): GrammarPackImportResult {
        val plan = planGrammarPackImport(pack, expectation(lines), lines, false)
        return GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), trackId)
            .confirm(sink)
    }

    private suspend fun expectation(lines: List<LyricLineEntity>) = GrammarPackExpectation(
        trackExternalUuid = trackDao.findByExternalUuid(TRACK_UUID)!!.externalUuid,
        versionUuid = TRACK_UUID,
        trackFingerprint = TRACK_FINGERPRINT,
        lyricsFingerprint = lyricsFingerprintOf(lines),
        primaryLanguage = "en",
        targetIsActive = true,
        matchingVersionUuids = setOf(TRACK_UUID),
    )

    private suspend fun packFor(
        lines: List<LyricLineEntity>,
        promptVersion: String,
        model: String,
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            trackFingerprint = TRACK_FINGERPRINT,
            lyricsFingerprint = lyricsFingerprintOf(lines),
            primaryLanguage = "en",
            promptVersion = promptVersion,
            model = model,
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = 1,
            batchTotal = 1,
        ),
        lines = listOf(
            GrammarLine(
                lineKey = lines[0].lineKey,
                text = lines[0].normalizedText,
                textHash = textHash(lines[0].normalizedText),
                language = lines[0].language,
                points = listOf(point("tense", "Hello", 1), point("tense", "world", 2)),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = lines[1].language,
                points = listOf(point("collocation", "Sing it", 1)),
            ),
        ),
    )

    private fun point(type: String, quote: String, order: Int) = GrammarPoint(
        type = type,
        quote = quote,
        explanation = "A point about $quote.",
        order = order,
    )

    private fun lyricLine(order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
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
        lineKey = LineKey.of("en", text, 1),
    )

    private fun count(table: String): Int = database.openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM `$table`", emptyArray())
        .use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val IMPORTED_AT = 1_700_000_100_000L
        const val CREATED_AT = 1_699_999_900_000L
        const val TRACK_UUID = "22222222-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-persistence-track"
    }
}
