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
 * T14.5 acceptance criteria against real persisted rows.
 *
 * The expectation and the pack's lyrics fingerprint both come from
 * [lyricsFingerprintOf] on the rows the database actually stored, and the pack's
 * line keys are the stored stable keys, so the plan is exercised on the identity
 * the export produces — not on hand-invented strings. What the pack adds is only
 * the points.
 *
 * The two verdicts that must not be confused are both covered: a valid point and
 * a bad-quote point in the same pack must import the former and skip the latter
 * ([aBadPointIsSkippedWhileTheValidOneIsAcceptedOnPersistedRows]), while a pack
 * whose lyrics fingerprint no longer matches must be refused as a whole even
 * with every point valid ([aStalePackIsRejectedAsAWhole]).
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackImportPlanIntegrationTest {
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
    fun aBadPointIsSkippedWhileTheValidOneIsAcceptedOnPersistedRows() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val expectation = expectationFor(lines)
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

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        assertNull(plan.rejection)
        // Only the line that kept a valid point survives, and only with that point.
        val accepted = plan.accepted.single()
        assertEquals(lines[0].lineKey, accepted.lineKey)
        assertEquals(listOf("Hello"), accepted.points.map { it.point.quote })
        assertEquals(1, plan.skippedPointCount)
        assertEquals(0, plan.uncoveredCurrentLineCount)

        // The error points at the persisted row the pack line resolved to, which
        // is the second stored line — proven by its stored order, not by a local id.
        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.POINT_INVALID, skipped.reason)
        assertEquals(lines[1].lineKey, skipped.lineKey)
        assertEquals(lines[1].lineOrder, skipped.lineOrder)
        assertEquals("跳过 1 个非法语法点（首个问题：QUOTE_NOT_IN_LINE）。", skipped.detail)
        // The skipped point travels with the entry, quoted from the same pack
        // line, so the preview can name it without parsing the sentence.
        val skippedPoint = skipped.invalidPoints.single()
        assertEquals("Goodbye", skippedPoint.point.quote)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, skippedPoint.issue)
        // A READY plan that dropped a point is the spec's "partial" state.
        assertTrue(plan.isPartial)
    }

    @Test
    fun aStalePackIsRejectedAsAWhole() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = lines,
            expectation = expectation,
            first = listOf(point(quote = "Hello", order = 1)),
            second = emptyList(),
        )
        // Same song, but the pack was produced for another lyrics revision.
        val staleExpectation = expectation.copy(lyricsFingerprint = OTHER_FINGERPRINT)

        val plan = planGrammarPackImport(
            pack = pack,
            expectation = staleExpectation,
            currentLines = lines,
            metadataWarningsConfirmed = true,
        )

        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        assertEquals(
            GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH,
            plan.rejection?.cause,
        )
        assertTrue(plan.accepted.isEmpty())
        assertTrue(plan.skippedLines.isEmpty())
        assertEquals(0, plan.skippedPointCount)
        assertEquals(0, plan.uncoveredCurrentLineCount)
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

        /** A well-formed fingerprint of another lyrics revision. */
        const val OTHER_FINGERPRINT =
            "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
