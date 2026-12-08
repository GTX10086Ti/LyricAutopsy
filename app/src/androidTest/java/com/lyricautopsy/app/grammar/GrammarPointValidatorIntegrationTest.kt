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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.4 acceptance against the text the database actually stores.
 *
 * The line is written through the same DAO seam the import uses, so its
 * `normalizedText` and `lineKey` are the real persisted values rather than a
 * hand-built fixture; the pack line echoes them back the way an export would.
 * The point here is that a quote is located *in the stored line*, and that a
 * quote which no longer appears there — the shape of a stale or hallucinated
 * hint — is flagged, without ever asking the model for character offsets.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPointValidatorIntegrationTest {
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
                title = "Lingering",
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = TRACK_FINGERPRINT,
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]Every memory seems to linger",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "Every memory seems to linger",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "",
                ),
            ),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun theStoredLineLocatesAnExactQuoteAndFlagsOneThatDoesNotAppear() = runBlocking {
        val line = persistedLine()
        // The key is derived by the write seam, not copied into the fixture.
        assertEquals("en|Every memory seems to linger|1", line.lineKey)

        val packLine = GrammarLine(
            lineKey = line.lineKey,
            text = line.normalizedText,
            textHash = textHash(line.normalizedText),
            language = line.language,
            points = listOf(
                GrammarPoint("article", "memory", "The noun this line is built around.", 1),
                GrammarPoint("collocation", "memories", "A plural the stored line never had.", 2),
            ),
        )

        val matching = matchGrammarLines(packLines = listOf(packLine), current = listOf(line))
        assertEquals(GrammarLineMatchStatus.MATCHED, matching.matches.single().status)

        val verdict = validateGrammarPoints(matching).single()
        assertEquals(line.lineKey, verdict.lineKey)
        assertNull(verdict.points[0].issue)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, verdict.points[1].issue)
    }

    private suspend fun persistedLine(): LyricLineEntity =
        trackDao.observeLyricLines(trackId).first().single()

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val TRACK_UUID = "22222222-2222-2222-2222-222222222222"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
