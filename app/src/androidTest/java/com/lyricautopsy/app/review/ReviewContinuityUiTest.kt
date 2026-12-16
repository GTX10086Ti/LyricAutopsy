package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 12 AC2/AC3 on the real review screen with Room.
 *
 * The shared Lexeme has one active example in Song A and an inactive-only
 * example in Song B. While the recall prompt is shown, Song A is switched to a
 * version without the word: the prompt stays clue-free, the reveal lands in the
 * existing empty-context state (keeping identity, meaning source and user
 * content), and switching back brings the original active example back. "下一词"
 * then records exactly one Review Event and one Review State.
 */
@RunWith(AndroidJUnit4::class)
class ReviewContinuityUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var writer: ReviewEventWriterImpl
    private var songA: Long = 0L
    private lateinit var activeVersionA: String
    private lateinit var alternateVersionA: String
    private var lingerId: Long = 0L
    private var activeOccurrenceId: Long = 0L
    private val written = AtomicInteger(0)

    @Before
    fun createDatabaseAndSeed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        writer = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = SimpleReviewSchedulePolicy(),
            now = { NOW },
        )
        val trackDao = database.trackDao()
        val lexemeDao = database.lexemeDao()
        val stateDao = database.trackLyricStateDao()
        val versionDao = database.lyricVersionDao()
        runBlocking {
            songA = seedTrack(trackDao, "song-a")
            activeVersionA = requireNotNull(stateDao.activeVersionUuid(songA))
            alternateVersionA = versionDao.createVersion(
                trackId = songA,
                displayName = "Version A2",
                fileName = "a2.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                createdAt = 2_000L,
            ).versionUuid
            trackDao.insertLyricLinesForVersion(
                songA,
                activeVersionA,
                listOf(
                    line(songA, "a-key-1", 1, "First line", 1_000L),
                    line(songA, "a-key-2", 2, "Every lingers here", 2_000L),
                    line(songA, "a-key-3", 3, "Third line", 3_000L),
                ),
            )
            trackDao.insertLyricLinesForVersion(
                songA,
                alternateVersionA,
                listOf(line(songA, "a2-key-1", 1, "No shared word", 1_500L)),
            )

            val songB = seedTrack(trackDao, "song-b")
            val activeVersionB = requireNotNull(stateDao.activeVersionUuid(songB))
            val inactiveVersionB = versionDao.createVersion(
                trackId = songB,
                displayName = "Old B",
                fileName = "b-old.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                createdAt = 2_000L,
            ).versionUuid
            trackDao.insertLyricLinesForVersion(
                songB,
                activeVersionB,
                listOf(line(songB, "b-key-1", 1, "Song B active line", 1_000L)),
            )
            trackDao.insertLyricLinesForVersion(
                songB,
                inactiveVersionB,
                listOf(line(songB, "b-old-key-1", 1, "Inactive example linger", 1_000L)),
            )

            val activeLine = lexemeDao.lyricLinesForVersion(songA, activeVersionA)[1]
            val inactiveLineB = lexemeDao.lyricLinesForVersion(songB, inactiveVersionB).single()
            lingerId = lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "ui-continuity-linger",
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "linger",
                    partOfSpeech = "verb",
                    ipa = "/ˈlɪŋɡə/",
                    reading = null,
                    baseMeaning = "逗留；萦绕",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = NOW,
                ),
            )
            val occurrenceIds = lexemeDao.insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = lingerId,
                        lyricLineId = activeLine.lyricLineId,
                        language = "en",
                        surface = "lingers",
                        utf16Start = "Every lingers here".indexOf("lingers"),
                        utf16End = "Every lingers here".indexOf("lingers") + "lingers".length,
                        contextualMeaning = "此处指久久不散",
                        provenance = LexemeProvenance.GENERATED.storageKey,
                        createdAt = NOW,
                    ),
                    OccurrenceEntity(
                        lexemeId = lingerId,
                        lyricLineId = inactiveLineB.lyricLineId,
                        language = "en",
                        surface = "linger",
                        utf16Start = "Inactive example linger".indexOf("linger"),
                        utf16End = "Inactive example linger".indexOf("linger") + "linger".length,
                        contextualMeaning = "旧歌里的语境",
                        provenance = LexemeProvenance.GENERATED.storageKey,
                        createdAt = NOW,
                    ),
                ),
            )
            activeOccurrenceId = occurrenceIds.first()

            val userRepository = UserContentRepositoryImpl(
                database.userContentDao(),
                database.lexemeDao(),
            )
            userRepository.setNote(lingerId, "副歌里出现")
            userRepository.addTag(lingerId, "Chorus")
            userRepository.setOverride(lingerId, UserOverrideField.MEANING, "我记住的释义")
        }
    }

    @After
    fun closeDatabase() {
        runBlocking {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
        database.close()
    }

    @Test
    fun clueFreeRecallEmptyRevealAndReturningExampleUseOnlyActiveContext() {
        val repository = ReviewRepositoryImpl(database.lexemeDao())
        val userRepository = UserContentRepositoryImpl(
            database.userContentDao(),
            database.lexemeDao(),
        )
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    userContentRepository = userRepository,
                    onFinalResult = { result ->
                        scope.launch {
                            writer.record(result, detailOpened = true, occurredAt = NOW)
                            written.incrementAndGet()
                        }
                    },
                    now = { NOW },
                )
            }
        }

        awaitEnabled("review_start_en")
        composeRule.onNodeWithTag("review_start_en").performClick()
        awaitTag("review_recall_lexeme")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("英语 EN")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 1 词条")
        composeRule.onNodeWithTag("review_detail_answer").assertDoesNotExist()
        assertRecallHasNoClues()

        // The last active example disappears while the recall prompt is up.
        runBlocking {
            assertEquals(1, database.trackLyricStateDao().activate(
                songA, activeVersionA, alternateVersionA,
            ))
            assertTrue(repository.observeLexemeContexts(lingerId, "en").first().isEmpty())
        }
        assertRecallHasNoClues()

        // Revealing now uses the existing empty-context answer: identity,
        // meaning source and user content remain, no Song/line is invented.
        composeRule.onNodeWithTag("review_rating_know").performClick()
        awaitTag("review_detail_contexts_empty")
        composeRule.onNodeWithTag("review_detail_contexts_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("linger")
        composeRule.onAllNodesWithTag("review_context_track").assertCountEquals(0)
        // Wait for the user-content Flows (they carry the meaning override and
        // note) instead of assuming they emitted together with the contexts.
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_note_field").fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.EditableText)?.text == "副歌里出现"
            }
        }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_tag_remove_chorus")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("review_detail_base_meaning").fetchSemanticsNodes()
                .any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)
                        ?.any { it.text == "释义：我记住的释义" } == true
                }
        }
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("释义：我记住的释义")
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextEquals("释义来源：用户纠正")
        composeRule.onNodeWithTag("lexeme_user_content").assertExists()
        // Song B's inactive-only example is never revealed.
        composeRule.onAllNodes(
            hasText("Inactive example linger", substring = true),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        // Returning to the version with the example restores the active context
        // (and its contextual sense) in the already-revealed answer.
        runBlocking {
            assertEquals(1, database.trackLyricStateDao().activate(
                songA, alternateVersionA, activeVersionA,
            ))
        }
        awaitTag("review_detail_context_$activeOccurrenceId")
        composeRule.onNodeWithTag("review_detail_contexts_empty").assertDoesNotExist()
        composeRule.onAllNodesWithTag("review_context_track").assertCountEquals(1)
        val lineText = composeRule.onAllNodesWithTag("review_context_line")[0]
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        assertEquals("Every lingers here", lineText)
        composeRule.onNodeWithTag("review_context_meaning")
            .assertTextEquals("此处（语境义）：此处指久久不散")
        composeRule.onAllNodes(
            hasText("Inactive example linger", substring = true),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        // Confirm once: exactly one event and one schedule row are written.
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }
        val events = runBlocking { database.reviewEventDao().events() }
        assertEquals(1, events.size)
        assertEquals("KNOW", events.single().finalRating)
        assertEquals(NOW, events.single().occurredAt)
        assertTrue(events.single().detailOpened)
        val states = runBlocking { database.reviewStateDao().states() }
        assertEquals(1, states.size)
        assertEquals(NOW + SEVEN_DAYS_MS, states.single().dueAt)
        assertEquals(1, states.single().reviewCount)
    }

    private fun assertRecallHasNoClues() {
        listOf(
            "释义", "读音", "发音", "语境", "语法", "歌词", "笔记", "标签",
            "副歌里出现", "我记住的释义", "chorus", "Every lingers here",
            "Inactive example linger", "此处指久久不散", "旧歌里的语境",
        ).forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitEnabled(tag: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            val nodes = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes()
            nodes.isNotEmpty() &&
                nodes.first().config.getOrNull(SemanticsProperties.Disabled) == null
        }
    }

    private suspend fun seedTrack(trackDao: TrackDao, prefix: String): Long =
        trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$prefix-${System.nanoTime()}",
                title = "Title $prefix",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "$prefix-fp-${System.nanoTime()}",
                createdAt = NOW,
            ),
        )

    private fun line(
        trackId: Long,
        key: String,
        order: Int,
        text: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val NOW = 1_700_000_000_000L
        const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1_000L
    }
}
