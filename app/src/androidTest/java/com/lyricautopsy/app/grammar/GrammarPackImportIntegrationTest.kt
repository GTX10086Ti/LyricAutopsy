package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.7 acceptance criteria with real persisted lyrics.
 *
 * T14.8 owns the grammar-hint table, so this ticket cannot add one: the sink
 * here is the same in-memory seam the unit tests use. What the **device** adds
 * is that `trackId`, `lineKey`, text, hash, order and the preview's expectation
 * come from a real [LyricAutopsyDatabase] through the real DAOs. A snapshot of
 * `observeLibrary()` and `observeLyricLines()` before and after `confirm`
 * proves this import touches no lyric data; the sink's write log proves which
 * real line keys were (or were not) replaced.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackImportIntegrationTest {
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
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                lyricLine(1, "Hello world"),
                lyricLine(2, "Sing it again"),
            ),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aReadyImportWritesThePreviewedPointsWithRealLineKeysAndLeavesLyricsAlone() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val libraryBefore = trackDao.observeLibrary().first()
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point("Hello", 1), point("world", 2)),
            second = listOf(point("Sing it", 1)),
        )
        val plan = planGrammarPackImport(pack, expectation, lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val sink = InMemoryGrammarPackSink()

        val result = GrammarPackImportSession(plan, preview, trackId).confirm(sink)

        // AC2: the real stored keys were imported, and only those.
        assertTrue(GrammarPackImportSession(plan, preview, trackId).canImport)
        assertEquals(
            listOf(lines[0].lineKey, lines[1].lineKey),
            result.writtenLineKeys,
        )
        // AC3: the persisted points are exactly the preview's accepted points,
        // field by field, on the real rows the preview named.
        for (previewLine in preview.lines) {
            val stored = sink.pointsFor(trackId)[previewLine.lineKey].orEmpty()
            assertEquals(
                previewLine.acceptedPoints.map { listOf(it.type, it.quote, it.explanation, it.order) },
                stored.map { listOf(it.type, it.quote, it.explanation, it.order) },
            )
            assertTrue(stored.all { it.lineKey == previewLine.lineKey })
        }
        assertEquals(preview.validPointCount, result.writtenPointCount)
        assertEquals(preview.lines.count { it.acceptedPoints.isNotEmpty() }, result.writtenLineCount)
        assertEquals(listOf(lines[0].lineKey, lines[1].lineKey), sink.replacements.map { it.lineKey })
        // This ticket never touches lyric data or the library projection.
        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(lines, trackDao.observeLyricLines(trackId).first())
    }

    @Test
    fun anInvalidLineKeepsItsExistingHintsAndLyricsStayUnchanged() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val libraryBefore = trackDao.observeLibrary().first()
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point("Hello", 1)),
            // Stale text hash: the whole second line is skipped even though
            // its quote happens to be valid against the stored row.
            second = listOf(point("Sing it", 1)),
            secondHash = textHash("Sing it again, edited"),
        )
        val plan = planGrammarPackImport(pack, expectation, lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val oldHints = listOf(
            StoredGrammarPoint(
                lineKey = lines[1].lineKey,
                type = "modal",
                quote = "Sing",
                explanation = "A pre-existing hint.",
                order = 1,
            ),
        )
        val sink = InMemoryGrammarPackSink(mapOf(lines[1].lineKey to oldHints))

        val result = GrammarPackImportSession(plan, preview, trackId).confirm(sink)

        // AC1: the skipped real line has neither a write nor a changed hint.
        assertEquals(GrammarPackLineErrorReason.TEXT_MISMATCH, plan.skippedLines.single().reason)
        assertFalse(sink.replacements.any { it.lineKey == lines[1].lineKey })
        assertEquals(oldHints, sink.pointsFor(trackId)[lines[1].lineKey])
        assertEquals(listOf(lines[0].lineKey), result.writtenLineKeys)
        // AC4: cancel/confirm of a partially invalid pack still leaves the
        // database's lyric rows and library projection byte-for-byte equal.
        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(lines, trackDao.observeLyricLines(trackId).first())
    }

    /** Reads the song identity from the real track row, as an export would. */
    private suspend fun expectationFor(lines: List<LyricLineEntity>): GrammarPackExpectation {
        val track = requireNotNull(trackDao.findByExternalUuid(TRACK_UUID))
        return GrammarPackExpectation(
            trackExternalUuid = track.externalUuid,
            versionUuid = TRACK_UUID,
            trackFingerprint = track.sourceFingerprint,
            lyricsFingerprint = lyricsFingerprintOf(lines),
            primaryLanguage = track.primaryLanguage,
            targetIsActive = true,
            matchingVersionUuids = setOf(TRACK_UUID),
        )
    }

    private suspend fun packFor(
        lines: List<LyricLineEntity>,
        expectation: GrammarPackExpectation,
        first: List<GrammarPoint>,
        second: List<GrammarPoint>,
        secondHash: String = textHash(lines[1].normalizedText),
    ): GrammarPack {
        val track = requireNotNull(trackDao.findByExternalUuid(TRACK_UUID))
        return GrammarPack(
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            manifest = GrammarPackManifest(
                trackExternalUuid = track.externalUuid,
                versionUuid = TRACK_UUID,
                trackFingerprint = track.sourceFingerprint,
                lyricsFingerprint = expectation.lyricsFingerprint,
                primaryLanguage = track.primaryLanguage,
                promptVersion = GRAMMAR_PACK_PROMPT_VERSION,
                model = "model-x",
                explanationLanguage = GRAMMAR_PACK_EXPLANATION_LANGUAGE,
                generatedAt = NOW,
                batchIndex = 1,
                batchTotal = 1,
            ),
            lines = listOf(
                packLine(lines[0], first),
                packLine(lines[1], second, hash = secondHash),
            ),
        )
    }

    private fun packLine(
        line: LyricLineEntity,
        points: List<GrammarPoint>,
        hash: String = textHash(line.normalizedText),
    ) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = hash,
        language = line.language,
        points = points,
    )

    private fun point(quote: String, order: Int) = GrammarPoint(
        type = "tense",
        quote = quote,
        explanation = "A point about $quote.",
        order = order,
    )

    /** Storage seam stand-in; the Room implementation arrives with T14.8. */
    private class InMemoryGrammarPackSink(
        seed: Map<String, List<StoredGrammarPoint>> = emptyMap(),
    ) : GrammarPackSink {
        private val data = LinkedHashMap<String, List<StoredGrammarPoint>>()
        val replacements = ArrayList<Replacement>()

        init {
            data.putAll(seed)
        }

        override suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>> = data.toMap()

        override suspend fun replaceLinePoints(
            trackId: Long,
            lineKey: String,
            points: List<StoredGrammarPoint>,
        ) {
            data[lineKey] = points.toList()
            replacements += Replacement(trackId, lineKey, points.toList())
        }
    }

    private data class Replacement(
        val trackId: Long,
        val lineKey: String,
        val points: List<StoredGrammarPoint>,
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

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
