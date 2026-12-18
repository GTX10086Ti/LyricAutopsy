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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.6 acceptance criteria against a real database.
 *
 * The unit tests prove the preview is a pure projection of the plan; this one
 * proves the last criterion the unit tests cannot: **the preview does not write
 * data** (AC4). The database is seeded through the real DAOs, a full snapshot of
 * both observable surfaces is taken, the preview is built from a real plan, and
 * both surfaces are read again and compared field by field — a preview that
 * inserted, updated or deleted anything would fail the equality, however small
 * the change.
 *
 * The pack and its expectation are built from the stored rows through the
 * export's own mapping (keys, text hashes, fingerprint), so the preview is
 * exercised on the identity an export actually produces.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackPreviewIsolationTest {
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
    fun thePreviewShowsCountsAndTheInvalidQuoteWithoutWriting() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val libraryBefore = trackDao.observeLibrary().first()
        val expectation = expectationFor(lines)
        // Line 1 gets one valid point, line 2 one bad-quote point: the preview
        // must show both a valid and an invalid verdict on real rows.
        val pack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point(quote = "Hello", order = 1)),
            second = listOf(point(quote = "Goodbye", order = 1)),
        )
        val plan = planGrammarPackImport(
            pack = pack,
            expectation = expectation,
            currentLines = lines,
            metadataWarningsConfirmed = false,
        )

        val preview = buildGrammarPackPreview(plan, lines)

        assertEquals(GrammarPackImportDecision.READY, preview.decision)
        assertNull(preview.rejectionMessage)
        assertTrue(preview.warningMessages.isEmpty())
        // AC1: the point counts are visible.
        assertEquals(1, preview.validPointCount)
        assertEquals(1, preview.invalidPointCount)
        assertEquals(0, preview.emptyPointLineCount)
        assertTrue(preview.lineErrors.isEmpty())
        // Only the line that kept a valid point is covered; the other one lost
        // its only point, so it is a skipped line rather than covered.
        assertEquals(1, preview.coveredLineCount)
        assertEquals(1, preview.skippedLineCount)
        assertEquals(0, preview.uncoveredLineCount)
        // AC2: the invalid quote and its reason are visible, on the stored order.
        val invalid = preview.invalidPoints.single()
        assertEquals(lines[1].lineKey, invalid.lineKey)
        assertEquals(lines[1].lineOrder, invalid.lineOrder)
        assertEquals("Goodbye", invalid.quote)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, invalid.issue)
        assertEquals("引用不是该行歌词的原文片段。", invalid.reason)
        // AC3: the total lyric line count is the stored row count.
        assertEquals(2, preview.totalLyricLineCount)
        // The same two lines are drawn, in stored order, one with each verdict.
        assertEquals(listOf(1, 2), preview.lines.map { it.lineOrder })
        assertEquals(listOf("Hello"), preview.lines[0].acceptedPoints.map { it.quote })
        assertEquals(emptyList<GrammarPoint>(), preview.lines[1].acceptedPoints)
        assertEquals(listOf("Goodbye"), preview.lines[1].invalidPoints.map { it.quote })

        // AC4: nothing was written. Both surfaces must be exactly as before.
        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(lines, trackDao.observeLyricLines(trackId).first())
    }

    @Test
    fun aSecondPreviewOfTheSamePlanIsIdenticalAndStillWritesNothing() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val libraryBefore = trackDao.observeLibrary().first()
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point(quote = "Hello", order = 1)),
            second = emptyList(),
        )
        val plan = planGrammarPackImport(
            pack = pack,
            expectation = expectation,
            currentLines = lines,
            metadataWarningsConfirmed = false,
        )

        val firstPreview = buildGrammarPackPreview(plan, lines)
        val secondPreview = buildGrammarPackPreview(plan, trackDao.observeLyricLines(trackId).first())

        // A preview is a pure function of the plan and the rows: showing it twice
        // (or re-opening the screen) must not accumulate anything.
        assertEquals(firstPreview, secondPreview)
        assertEquals(1, secondPreview.skippedLineCount)
        // The empty line has nothing to quote, so it is counted, not padded into
        // the invalid points.
        assertEquals(0, secondPreview.invalidPointCount)
        assertEquals(1, secondPreview.emptyPointLineCount)
        assertTrue(secondPreview.invalidPoints.isEmpty())
        assertTrue(secondPreview.lineErrors.isEmpty())
        assertEquals(
            GrammarPackLineErrorReason.POINT_INVALID.message(),
            plan.skippedLines.single().detail,
        )

        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(lines, trackDao.observeLyricLines(trackId).first())
    }

    @Test
    fun anUnknownPackLineIsReportedAsALineErrorWithoutWriting() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val libraryBefore = trackDao.observeLibrary().first()
        val expectation = expectationFor(lines)
        val knownPack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point(quote = "Hello", order = 1)),
            second = listOf(point(quote = "Sing it", order = 1)),
        )
        // A pack line whose key is in no stored row: the preview must name it as
        // a skipped line with a reason instead of dropping it or quoting a point.
        val pack = knownPack.copy(
            lines = knownPack.lines + GrammarLine(
                lineKey = "en|A line this song never had|1",
                text = null,
                textHash = null,
                language = null,
                points = listOf(point(quote = "Hello", order = 1)),
            ),
        )
        val plan = planGrammarPackImport(
            pack = pack,
            expectation = expectation,
            currentLines = lines,
            metadataWarningsConfirmed = false,
        )

        val preview = buildGrammarPackPreview(plan, lines)

        val error = preview.lineErrors.single()
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID, error.reason)
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID.message(), error.message)
        assertTrue(error.message.isNotBlank())
        assertNull(error.lineOrder)
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(0, preview.invalidPointCount)

        // AC4: a preview that reports a line error still writes nothing.
        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(lines, trackDao.observeLyricLines(trackId).first())
    }

    /**
     * Builds the manifest from the current rows through the export mapping, the
     * way a real export would, and attaches one point list per persisted line.
     */
    private suspend fun packFor(
        lines: List<LyricLineEntity>,
        expectation: GrammarPackExpectation,
        first: List<GrammarPoint>,
        second: List<GrammarPoint>,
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
                packLine(lines[1], second),
            ),
        )
    }

    /** The current lyrics side of the match, built by the export's own mapping. */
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

    private fun packLine(line: LyricLineEntity, points: List<GrammarPoint>) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = points,
    )

    private fun point(quote: String, order: Int) = GrammarPoint(
        type = "tense",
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

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
