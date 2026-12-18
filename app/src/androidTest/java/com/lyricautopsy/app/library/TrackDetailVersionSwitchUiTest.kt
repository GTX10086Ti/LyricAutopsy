package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * Ticket 11 / S3.01, S3.05–06, S4.09: while Song detail stays open, a guarded
 * fixture transaction switches the active version. New lines and the
 * highlighted line at the same playback time arrive together as one version
 * snapshot; stale deep links return to the current Song; repeated A -> B -> A
 * switches never duplicate Occurrences.
 */
@RunWith(AndroidJUnit4::class)
class TrackDetailVersionSwitchUiTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val databaseAfterComposeRule: TestRule = RuleChain
        .outerRule(DatabaseClosingRule())
        .around(composeRule)

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: com.lyricautopsy.app.data.LyricVersionDao
    private lateinit var service: LexemeExtractionService
    private lateinit var controller: VersionPlaybackController

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
        service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        )
        controller = VersionPlaybackController()
    }

    @Test
    fun switchingEqualKeyVersionsWhileOpenMovesLinesAndHighlightTogether() {
        exerciseVersionSwitch(sameLineKeys = true)
    }

    @Test
    fun switchingDifferentKeyVersionsWhileOpenMovesLinesAndHighlightTogether() {
        exerciseVersionSwitch(sameLineKeys = false)
    }

    private fun exerciseVersionSwitch(sameLineKeys: Boolean) {
        val fixture = runBlocking { seedTwoVersionSong(sameLineKeys = sameLineKeys) }
        controller.setTrackAndPosition(fixture.trackId, 6_000L)
        render(fixture, initialLineId = null)

        // Version A active: 6 s falls on its second line (starts at 5 s).
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { lexemeDao.occurrences().isNotEmpty() }
        }
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("A second", substring = true)
        composeRule.onNodeWithTag("lyric_line_text_1").assertTextContains("A first", substring = true)

        // Guarded fixture transaction switches the active version in place.
        switchActive(fixture.trackId, fixture.versionA, fixture.versionB)
        awaitVersionShown("B first", "lyric_line_1")

        // Version B: new lines arrive with the highlight repositioned by B's own
        // timing. At 6 s B's first line (starts at 2 s, next at 7 s) is active;
        // keeping the old index 1 would wrongly highlight B's 7 s second line.
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("B first", substring = true)
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        composeRule.onAllNodesWithText("A second", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("A first", substring = true).assertCountEquals(0)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { lexemeDao.occurrences().any { it.lyricLineId in fixture.linesBIds } }
        }

        val occurrencesAfterBoth = runBlocking { lexemeDao.occurrences().size }
        val occurrencesForA = runBlocking {
            lexemeDao.occurrences().count { it.lyricLineId in fixture.linesAIds }
        }
        val occurrencesForB = runBlocking {
            lexemeDao.occurrences().count { it.lyricLineId in fixture.linesBIds }
        }
        assertTrue(occurrencesForA > 0 && occurrencesForB > 0)

        // Repeated A -> B -> A -> B switches reuse the same versions idempotently.
        switchActive(fixture.trackId, fixture.versionB, fixture.versionA)
        awaitVersionShown("A second", "lyric_line_2")
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("A second", substring = true)
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        switchActive(fixture.trackId, fixture.versionA, fixture.versionB)
        awaitVersionShown("B first", "lyric_line_1")
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("B first", substring = true)
        switchActive(fixture.trackId, fixture.versionB, fixture.versionA)
        awaitVersionShown("A second", "lyric_line_2")
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("A second", substring = true)
        switchActive(fixture.trackId, fixture.versionA, fixture.versionB)
        awaitVersionShown("B first", "lyric_line_1")
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("B first", substring = true)

        // Re-running extraction for either version after repeated switches adds
        // nothing and never duplicates Occurrences.
        runBlocking {
            val againB = service.extractTrack(fixture.trackId, fixture.versionB, now = 99L)
            againB as LexemeExtractionResult.Extracted
            assertEquals(0, againB.occurrenceCount)
            val inactiveA = service.extractTrack(fixture.trackId, fixture.versionA, now = 100L)
            assertEquals(
                LexemeExtractionResult.VersionNotActive(fixture.trackId, fixture.versionA),
                inactiveA,
            )
            switchActiveDirect(fixture.trackId, fixture.versionB, fixture.versionA)
            val againA = service.extractTrack(fixture.trackId, fixture.versionA, now = 101L)
            againA as LexemeExtractionResult.Extracted
            assertEquals(0, againA.occurrenceCount)
            switchActiveDirect(fixture.trackId, fixture.versionA, fixture.versionB)
        }
        val rows = runBlocking { lexemeDao.occurrences() }
        assertEquals(occurrencesAfterBoth, rows.size)
        assertEquals(
            rows.size,
            rows.map { Triple(it.lexemeId, it.lyricLineId, it.utf16Start) }.distinct().size,
        )
    }

    private suspend fun switchActiveDirect(trackId: Long, expected: String, next: String) {
        assertEquals(1, stateDao.activate(trackId, expected, next))
    }

    @Test
    fun staleDeepLinkFromInactiveVersionReturnsToCurrentSongFirstLine() {
        val fixture = runBlocking { seedTwoVersionSong(sameLineKeys = true) }
        // Activate B through Ticket 19's guarded management source before
        // opening; the deep link points at A's second line id.
        runBlocking {
            assertEquals(
                LyricVersionSwitchOutcome.Switched(fixture.versionB, "Version B"),
                RoomLyricVersionManagementSource(versionDao, stateDao)
                    .switchVersion(fixture.trackId, fixture.versionA, fixture.versionB),
            )
        }
        // Keep playback Idle so the follow-playback loop never drives selection:
        // selection must come only from the deep-link resolution.
        controller.setIdle()
        render(fixture, initialLineId = fixture.linesAIds[1])

        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { lexemeDao.occurrences().any { it.lyricLineId in fixture.linesBIds } }
        }
        awaitVersionShown("B first", "lyric_line_1")
        // Active version is B; the stale A line id must not select B's second
        // line (same ordinal / same line key). It returns to B's first line.
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("B first", substring = true)
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        // The lazy list only composes the rows near the viewport, so bring B's
        // second row into view before checking that the stale A line-2 deep link
        // did not land on it (same ordinal / same line key).
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsNotSelected()
        composeRule.onAllNodesWithText("A second", substring = true).assertCountEquals(0)
    }

    /**
     * Waits for the Room Flow to emit the switched version: the target line
     * text must be on screen and the expected line row selected. Polling here
     * instead of relying on `waitForIdle()` absorbs background Flow emissions.
     */
    private fun awaitVersionShown(text: String, selectedLineTag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text, substring = true)
                .fetchSemanticsNodes().isNotEmpty() &&
                runCatching {
                    composeRule.onNodeWithTag(selectedLineTag).assertIsSelected()
                }.isSuccess
        }
    }

    private fun switchActive(trackId: Long, expected: String, next: String) {
        composeRule.runOnIdle {
            runBlocking {
                assertEquals(1, stateDao.activate(trackId, expected, next))
            }
        }
    }

    private fun render(
        fixture: SongFixture,
        initialLineId: Long?,
    ) {
        val initial = runBlocking { stateDao.stateFor(fixture.trackId) }
        composeRule.setContent {
            val state = rememberState(stateDao, fixture.trackId, initial)
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = fixture.trackId,
                        title = "Two Versions",
                        trackDurationMs = 20_000L,
                        initialLineId = initialLineId,
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    mediaSourceDataSource = EmptyMediaSourceDataSource,
                    playback = controller,
                    lexemeDataSource = lexemeDao,
                    lexemeExtraction = service,
                    showTranslationsFlow = remember(state?.showTranslations) {
                        flowOf(state?.showTranslations ?: true)
                    },
                    activeVersionUuid = state?.activeVersionUuid,
                )
            }
        }
    }

    @Composable
    private fun rememberState(
        dao: TrackLyricStateDao,
        trackId: Long,
        initial: com.lyricautopsy.app.data.TrackLyricStateEntity?,
    ): com.lyricautopsy.app.data.TrackLyricStateEntity? {
        val flow = remember(trackId) { dao.observeState(trackId) }
        return flow.collectAsState(initial = initial).value
    }

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
        val linesAIds: List<Long>,
        val linesBIds: List<Long>,
    )

    private suspend fun seedTwoVersionSong(sameLineKeys: Boolean): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-ui-$stamp",
                title = "Two Versions",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-ui-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid

        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(
                line(trackId, versionA, "key-1", 1, "A first", 1_000L),
                line(trackId, versionA, "key-2", 2, "A second", 5_000L),
                line(trackId, versionA, "key-3", 3, "A third", 9_000L),
            ),
        )
        val keysB = if (sameLineKeys) {
            listOf("key-1", "key-2", "key-3")
        } else {
            listOf("b-key-1", "b-key-2", "b-key-3")
        }
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(
                line(trackId, versionB, keysB[0], 1, "B first", 2_000L),
                line(trackId, versionB, keysB[1], 2, "B second", 7_000L),
                line(trackId, versionB, keysB[2], 3, "B third", 11_000L),
            ),
        )
        // Ticket 02: these fixtures represent newly created versions, so each
        // owns a pending first-recognition row for its original language.
        lexemeDao.insertPendingExtractions(
            listOf(
                PendingLexemeExtractionEntity(versionA, "en"),
                PendingLexemeExtractionEntity(versionB, "en"),
            ),
        )
        return SongFixture(
            trackId = trackId,
            versionA = versionA,
            versionB = versionB,
            linesAIds = lexemeDao.lyricLinesForVersion(trackId, versionA).map { it.lyricLineId },
            linesBIds = lexemeDao.lyricLinesForVersion(trackId, versionB).map { it.lyricLineId },
        )
    }

    private fun line(
        trackId: Long,
        versionUuid: String,
        key: String,
        order: Int,
        text: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineKey = key,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$start]$text",
        startTimeMs = start,
        endTimeMs = start + 2_500L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private object EmptyMediaSourceDataSource : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = flowOf(null)
    }

    /** Closes Room only after Compose has disposed the screen and its collectors. */
    private inner class DatabaseClosingRule : TestRule {
        override fun apply(base: Statement, description: Description): Statement =
            object : Statement() {
                override fun evaluate() {
                    try {
                        base.evaluate()
                    } finally {
                        if (::database.isInitialized) database.close()
                    }
                }
            }
    }

    private class VersionPlaybackController : PlaybackController {
        private var trackId: Long = 0L
        private var positionMs: Long = 0L
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)

        fun setTrackAndPosition(trackId: Long, positionMs: Long) {
            this.trackId = trackId
            this.positionMs = positionMs
            state.value = PlaybackState.PlayingMain(trackId, positionMs)
        }

        /** Returns to Idle so follow-playback never drives line selection. */
        fun setIdle() {
            state.value = PlaybackState.Idle
        }

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = positionMs
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
