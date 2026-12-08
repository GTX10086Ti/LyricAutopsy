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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.3 acceptance criteria against real persisted rows.
 *
 * The pack lines are built from the rows the database actually stored — the
 * keys come from [com.lyricautopsy.app.library.LineKey] through the write seam,
 * and the hashes from [textHash] of the stored normalized text — so this proves
 * imported data can be matched, not that a hand-built fixture can. The two
 * identical chorus lines are the interesting case: they differ only in the
 * duplicate ordinal of the key, so a matcher keyed on text (or on row id) would
 * either merge them or hit the wrong one.
 */
@RunWith(AndroidJUnit4::class)
class GrammarLineMatcherIntegrationTest {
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
        // Blank keys on purpose: the DAO's single write seam derives them, so
        // the ordinals come from the real import path.
        trackDao.insertLyricLines(
            listOf(
                lyricLine(1, "Hello world"),
                lyricLine(2, "Hello world"),
                lyricLine(3, "One more time"),
            ),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun theTwoPersistedChorusLinesMatchSeparatelyAndTheThirdStaysUncovered() = runBlocking {
        val lines = persistedLines()
        // The duplicate ordinal is what makes the twins addressable.
        assertEquals(
            listOf("en|Hello world|1", "en|Hello world|2", "en|One more time|1"),
            lines.map { it.lineKey },
        )

        val result = matchGrammarLines(
            packLines = listOf(packLineFor(lines[0]), packLineFor(lines[1])),
            current = lines,
        )

        assertEquals(
            listOf(GrammarLineMatchStatus.MATCHED, GrammarLineMatchStatus.MATCHED),
            result.matches.map { it.status },
        )
        // Each pack line landed on its own row: the join handles are the two
        // distinct auto-increment ids, because the two keys are distinct.
        assertSame(lines[0], result.matches[0].matchedLine)
        assertSame(lines[1], result.matches[1].matchedLine)
        assertNotEquals(lines[0].lyricLineId, lines[1].lyricLineId)
        // The line no pack line spoke about is reported, not silently dropped.
        assertEquals(listOf(lines[2]), result.uncovered)
    }

    @Test
    fun aCorruptedTextHashOnAStoredLineIsATextMismatch() = runBlocking {
        val lines = persistedLines()
        val corrupted = packLineFor(lines[1]).copy(textHash = textHash("Hello world, edited"))

        val result = matchGrammarLines(
            packLines = listOf(packLineFor(lines[0]), corrupted),
            current = lines,
        )

        assertEquals(GrammarLineMatchStatus.MATCHED, result.matches[0].status)
        assertEquals(GrammarLineMatchStatus.TEXT_MISMATCH, result.matches[1].status)
        assertNull(result.matches[1].matchedLine)
        // The edited line joins the uncovered ones; the matched one does not.
        assertEquals(listOf(lines[1], lines[2]), result.uncovered)
    }

    @Test
    fun aKeyThatNoStoredLineHasIsInvalid() = runBlocking {
        val lines = persistedLines()
        val stale = packLineFor(lines[0]).copy(lineKey = "en|A line that was removed|1")

        val result = matchGrammarLines(packLines = listOf(stale), current = lines)

        assertEquals(GrammarLineMatchStatus.INVALID_LINE_KEY, result.matches.single().status)
        assertNull(result.matches.single().matchedLine)
        assertEquals(lines, result.uncovered)
    }

    @Test
    fun retaggingALineChangesItsKeySoTheOldPackLineIsInvalid() = runBlocking {
        val lines = persistedLines()
        // The learner retagged the line; a re-derivation moves the language into
        // the key, so the pack line that still names the old key has no target.
        val retagged = lines.map { line ->
            if (line.lineOrder == 3) {
                line.copy(language = "ja", lineKey = LineKey.of("ja", line.normalizedText, 1))
            } else {
                line
            }
        }

        val byKey = matchGrammarLines(listOf(packLineFor(lines[2])), retagged)
        assertEquals(GrammarLineMatchStatus.INVALID_LINE_KEY, byKey.matches.single().status)

        // A pack that keeps the key but rewrites the language echo is caught by
        // the language check instead.
        val rewrittenEcho = matchGrammarLines(
            packLines = listOf(packLineFor(lines[2], language = "ja")),
            current = lines,
        )
        assertEquals(
            GrammarLineMatchStatus.LANGUAGE_MISMATCH,
            rewrittenEcho.matches.single().status,
        )
    }

    /** The stored lines, in `lineOrder`, exactly as the import wrote them. */
    private suspend fun persistedLines(): List<LyricLineEntity> =
        trackDao.observeLyricLines(trackId).first()

    /** A pack line echoing [line] verbatim, with the language overridable. */
    private fun packLineFor(line: LyricLineEntity, language: String? = line.language) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = language,
        points = emptyList(),
    )

    /** Row as the import builds it: no derived key, so the write seam adds one. */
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
        lineKey = "",
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
