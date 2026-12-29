package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC5 on a real database: entering the lexeme mode, expanding cards, previewing
 * a line and returning to the lyrics must not write anything.
 *
 * This ticket has no Review State/Event table at all, so the strongest local
 * evidence is that the persisted learning units and occurrences are byte-for-byte
 * unchanged — the browse path has no write to reach a hypothetical global SRS.
 *
 * Note the isolation: the pure-browse case passes `lexemeExtraction = null`, so
 * the only code that *could* write (the extraction trigger) is absent by
 * construction. That is deliberate — it isolates "the browsing subtree does not
 * write" from "the extraction trigger writes". The production-path case then
 * covers the trigger separately with an idempotent extraction wired in.
 */
@RunWith(AndroidJUnit4::class)
class LexemeBrowsingReadOnlyTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private var trackId: Long = 0L
    private var lingerLexemeId: Long = 0L
    private var memoryLexemeId: Long = 0L

    private val controller = FakePlaybackController()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())

    @Before
    fun seed() {
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            trackDao = database.trackDao()
            lexemeDao = database.lexemeDao()

            trackId = trackDao.insertTrack(
                TrackEntity(
                    externalUuid = "uuid-t08-readonly",
                    title = "Midnight Static",
                    artist = "Paper Satellites",
                    durationMs = null,
                    primaryLanguage = "en",
                    sourceFingerprint = "fingerprint-t08-readonly",
                    createdAt = 1_700_000_000_000L,
                ),
            )
            trackDao.insertLyricLines(
                listOf(
                    line(order = 1, text = "Every memory seems to linger in the dark."),
                    line(order = 2, text = "Let the last note linger after you are gone."),
                ),
            )
            upsertSeedLexemes()
            lingerLexemeId = requireNotNull(lexemeDao.findLexeme("en", "linger")).lexemeId
            memoryLexemeId = requireNotNull(lexemeDao.findLexeme("en", "memory")).lexemeId
        }
    }

    @After
    fun close() {
        database.close()
    }

    /**
     * Expanding several cards, playing a line and returning to the lyrics keeps
     * every persisted row byte-for-byte identical. Playback is a fake controller,
     * not ExoPlayer: T08 changes no playback data path, so the fake is enough.
     */
    @Test
    fun browsingExpandingAndPlayingNeverWrites() = runBlocking {
        val lexemesBefore = lexemeDao.lexemes()
        val occurrencesBefore = lexemeDao.occurrences()
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    lexemeDataSource = lexemeDao,
                    // Browsing only: the extraction trigger is absent on purpose.
                )
            }
        }

        openLexemeMode()
        waitForCard(lingerLexemeId)
        expand(lingerLexemeId)
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(occurrencesBefore, lexemeDao.occurrences())

        // A second card: switching expansion must still not write.
        expand(memoryLexemeId)
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        // Play the representative line through the fake controller.
        composeRule.onNodeWithTag("lexeme_play_line").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.previewCalls >= 1)

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_back_to_lyrics"))
        composeRule.onNodeWithTag("lexeme_back_to_lyrics").performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        openLexemeMode()
        waitForCard(lingerLexemeId)

        // Whole tables, not just counts: content and order are untouched.
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(2, lexemeDao.lexemes().size)
        assertEquals(3, lexemeDao.occurrences().size)
    }

    /**
     * Production trigger path: with extraction wired in, opening the screen runs
     * one idempotent extraction (no new rows because the units already exist),
     * and subsequent browsing adds nothing. Counts before/after are equal and
     * the trigger really ran.
     */
    @Test
    fun productionExtractionIsIdempotentAndBrowsingAddsNothing() = runBlocking {
        val lexemesBefore = lexemeDao.lexemes()
        val occurrencesBefore = lexemeDao.occurrences()
        var extractions = 0
        val extraction = object : LexemeExtraction {
            override suspend fun extractTrack(
                trackId: Long,
                versionUuid: String,
            ): LexemeExtractionResult {
                extractions += 1
                // Re-run the same writes the seed made: identity keys make it a
                // no-op, exactly like LexemeExtractionService on a re-visit.
                upsertSeedLexemes()
                return LexemeExtractionResult.Extracted(
                    lineCount = 2,
                    lexemeCount = 2,
                    occurrenceCount = 0,
                )
            }

            override suspend fun finishInitialPass(
                trackId: Long,
                versionUuid: String,
            ): LexemeExtractionResult = extractTrack(trackId, versionUuid)
        }
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    lexemeDataSource = lexemeDao,
                    lexemeExtraction = extraction,
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { extractions >= 1 }
        // The trigger ran and wrote nothing new.
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(occurrencesBefore, lexemeDao.occurrences())

        openLexemeMode()
        waitForCard(lingerLexemeId)
        expand(lingerLexemeId)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_back_to_lyrics"))
        composeRule.onNodeWithTag("lexeme_back_to_lyrics").performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()

        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
    }

    private suspend fun upsertSeedLexemes() {
        val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        lexemeDao.upsertLexemesForVersion(
            trackId,
            versionUuid,
            listOf(
                write(
                    "linger",
                    lineOrders = listOf(1, 2),
                    offsets = listOf(22 to 28, 18 to 24),
                ),
                write("memory", lineOrders = listOf(1), offsets = listOf(6 to 12)),
            ),
        )
    }

    private fun expand(lexemeId: Long) {
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_$lexemeId"))
        composeRule.onNodeWithTag("lexeme_card_$lexemeId").performClick()
        composeRule.waitForIdle()
    }

    private fun openLexemeMode() {
        composeRule.onNodeWithTag("lyric_study_body")
            .assertIsDisplayed()
        // Ticket 17 · layout A: the transport is pinned above the list, so the
        // mode switch below it may need a scroll first.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("track_detail_mode_switch"))
        composeRule.onNodeWithTag("mode_lexemes").performClick()
    }

    private fun waitForCard(lexemeId: Long) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("lexeme_card_$lexemeId")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun line(order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 2_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 2_000L,
        endTimeMs = order * 2_000L + 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private suspend fun write(
        form: String,
        lineOrders: List<Int>,
        offsets: List<Pair<Int, Int>>,
    ): LexemeWrite {
        val lines = trackDao.observeLyricLines(trackId).first()
        return LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = "uuid-t08-$form",
                language = "en",
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                baseMeaning = "逗留；萦绕不去",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
            occurrences = lineOrders.mapIndexed { index, order ->
                val (start, end) = offsets[index]
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = lines.single { it.lineOrder == order }.lyricLineId,
                    language = "en",
                    surface = form,
                    utf16Start = start,
                    utf16End = end,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_000_000L,
                )
            },
        )
    }

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class FakePlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        var previewCalls = 0

        override fun playTrack(trackId: Long, uri: String) = Unit

        override fun pauseMain() = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewCalls += 1
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun retryMain(uri: String) = Unit

        override fun retryPreview() = Unit

        override fun stopPreview() {
            state.value = PlaybackState.Idle
        }

        override fun restoreMainIfAppropriate() = Unit

        override fun release() = Unit

        override fun mainPositionMs(): Long = 0L

        override fun previewPositionMs(): Long? = null

        override fun isMainPlaying(): Boolean = false

        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing

        override fun lastPreviewEndPositionMs(): Long? = null

        override fun setVolume(volume: Float) = Unit
    }

    private companion object {
        fun healthySource() = MediaSourceEntity(
            mediaSourceId = 1L,
            trackId = 7L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://media/t08-readonly-track",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
    }
}
