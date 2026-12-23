package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.study.AfterTheRainIds
import com.lyricautopsy.app.study.LearningScopeRepository
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.study.ScopeApplyOutcome
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyEligibilityRepository
import com.lyricautopsy.app.study.seedAfterTheRainFixture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Ticket 17 · Storyboard 09 / 01 · Stories 22, 24, 34, 46, 47 · T02, T11.
 *
 * Drives the real shared study projection and the annotation prompt on the
 * Storyboard's six-line English fixture: counts stay per sung position, manual
 * selection keeps the second dream and unrecognized text, copy excludes private
 * data, and neither preview nor copy alters saved clips or Lexemes.
 */
@RunWith(AndroidJUnit4::class)
class ExternalAnnotationStudyTargetsDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var scopeRepository: LearningScopeRepository
    private lateinit var eligibilityRepository: StudyEligibilityRepository
    private lateinit var markerStore: StudyMarkerPreferenceStore
    private var copied = ""

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        scopeRepository = RoomLearningScopeRepository(database)
        eligibilityRepository = RoomStudyEligibilityRepository(database)
        val prefs = context.getSharedPreferences(
            "ticket17_markers_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        markerStore = SharedPreferencesStudyMarkerPreferenceStore(prefs).also {
            // Markers are switched off: target counts must not depend on them.
            it.setMarkersEnabled(false)
        }
        copied = ""
    }

    @After
    fun tearDown() {
        database.close()
        Unit
    }

    @Test
    fun fourModesCountPositionsManualDreamAndCopyStayReadOnly() {
        val ids = runBlocking { database.seedAfterTheRainFixture() }
        val song = runBlocking { seedStoryboardSong(ids) }
        val clipsBefore = runBlocking {
            database.practiceClipDao().observeTrackClips(song.trackId).first()
        }
        assertEquals(1, clipsBefore.size)
        val lexemeCountBefore = tableCount("lexemes")
        renderSong(song)

        openAnnotation()
        composeRule.onNodeWithTag("external_scope_all").assertIsSelected()
        composeRule.onNodeWithText("全部原文").assertIsDisplayed()
        composeRule.onNodeWithText("当前学习范围").assertIsDisplayed()
        composeRule.onNodeWithText("尚未掌握").assertIsDisplayed()
        // The four scope chips scroll horizontally; on a 450dp-wide phone the
        // manual option sits past the fold and is reached by scrolling.
        composeRule.onNodeWithText("手动选择").performScrollTo().assertIsDisplayed()
        awaitTextInTag("external_match_count", "全部原文 · 6 句")

        // IELTS only: 8 scoped positions and 6 unmastered positions.
        composeRule.onNodeWithTag("external_scope_in_scope").performScrollTo().performClick()
        awaitTextInTag("external_match_count", "匹配位置 · 8 处")
        composeRule.onNodeWithTag("external_scope_unmastered").performScrollTo().performClick()
        awaitTextInTag("external_match_count", "匹配位置 · 6 处")

        // Adding CET-4: 14 scoped positions and 12 unmastered positions.
        applyEnglishScope(ScopeMode.SELECTED, setOf("ielts", "cet-4"))
        composeRule.onNodeWithTag("external_scope_in_scope").performScrollTo().performClick()
        awaitTextInTag("external_match_count", "匹配位置 · 14 处")
        composeRule.onNodeWithTag("external_scope_unmastered").performScrollTo().performClick()
        awaitTextInTag("external_match_count", "匹配位置 · 12 处")

        // Empty scope: explain zero matches and disable both copy actions.
        applyEnglishScope(ScopeMode.SELECTED, emptySet())
        composeRule.onNodeWithTag("external_scope_in_scope").performScrollTo().performClick()
        awaitTextInTag("external_match_count", "匹配位置 · 0 处")
        composeRule.onNodeWithTag("external_zero_matches").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("external_copy_with_lyrics").performScrollTo().assertIsNotEnabled()
        applyEnglishScope(ScopeMode.SELECTED, setOf("ielts", "cet-4"))

        // Manual selection keeps unrecognized text and the second dream.
        composeRule.onNodeWithTag("external_scope_targeted").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_target_1:6:8").performScrollTo()
            .assertTextEquals("第 1 句 · in")
            .performClick()
        composeRule.onNodeWithTag("external_target_1:6:8").assertIsSelected()
        composeRule.onNodeWithTag("external_target_1:6:8").performClick()
        composeRule.onNodeWithTag("external_target_4:20:25").performScrollTo()
            .assertTextEquals("第 4 句 · dream (2/2)")
            .performClick()
        composeRule.onNodeWithTag("external_target_4:20:25").assertIsSelected()
        awaitTextInTag("external_match_count", "匹配位置 · 1 处")

        // Basic copy: targeted excerpt only, no numbered originals.
        composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().performClick()
        composeRule.waitForIdle()
        val basic = copied
        assertTrue(basic.contains("Using the English lyrics and the available recording"))
        assertTrue(basic.contains("line 4 (occurrence 2 of 2 in this line) \"dream\""))
        assertTrue(basic.contains("\"version\":1"))
        assertFalse(basic.contains("After the Rain · Fixture"))
        assertFalse(basic.contains("1. [00:00.000 – 00:02.500]"))
        assertNoPrivateData(basic)

        // Full copy: explicit action appends every numbered original.
        composeRule.onNodeWithTag("external_copy_with_lyrics").performScrollTo().performClick()
        composeRule.waitForIdle()
        val full = copied
        assertTrue(full.startsWith(basic))
        assertTrue(full.contains("After the Rain · Fixture · 00:30"))
        assertTrue(full.contains("1. [00:00.000 – 00:02.500] Happy in the quiet rain"))
        assertTrue(full.contains("2. [00:03.000 – 00:05.500] The harbor light is fading"))
        assertTrue(full.contains("4. [00:09.000 – 00:11.500] Your dream is in my dream"))
        assertTrue(full.contains("6. [00:15.000 – 00:17.500] The quiet hours fade away"))
        assertFalse(full.contains("译文1"))
        assertNoPrivateData(full)

        // Preview and copy changed neither clips nor Lexemes.
        assertEquals(
            clipsBefore,
            runBlocking { database.practiceClipDao().observeTrackClips(song.trackId).first() },
        )
        assertEquals(lexemeCountBefore, tableCount("lexemes"))
    }

    @Test
    fun mountedDialogInvalidatesManualTargetsOnVersionChange() {
        val line = lyricLine(1, "Your dream is in my dream", 0L, 2_000L, "v1")
        val lexemes = listOf(
            lineLexeme(1L, 7L, line, "dream", 5, 10),
            lineLexeme(2L, 7L, line, "dream", 20, 25),
        )
        val versionState = mutableStateOf("v1")
        composeRule.setContent {
            MaterialTheme {
                ExternalAnnotationDialog(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Ticket 17 mounted dialog",
                        trackDurationMs = 20_000L,
                        primaryLanguage = "en",
                    ),
                    lines = listOf(line),
                    lexemes = lexemes,
                    clipboard = ExternalPromptClipboard { copied = it },
                    targetVersionUuid = versionState.value,
                    recordingRevision = 1,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_scope_targeted").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_target_1:20:25").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_target_1:20:25").assertIsSelected()
        composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().assertIsDisplayed()

        composeRule.runOnUiThread { versionState.value = "v2" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_status")
            .assertTextContains("歌词版本或录音已变更", substring = true)
        composeRule.onNodeWithTag("external_target_1:20:25").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("external_copy_with_lyrics").performScrollTo().assertIsNotEnabled()
    }

    private fun renderSong(song: StoryboardSong) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = song.trackId,
                        title = "After the Rain",
                        artist = "Fixture",
                        trackDurationMs = 30_000L,
                        primaryLanguage = "en",
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    playback = RecordingPlayback(),
                    lexemeDataSource = lexemeDao,
                    practiceClipDao = database.practiceClipDao(),
                    scopeRepository = scopeRepository,
                    studyEligibilityRepository = eligibilityRepository,
                    studyMarkerPreferencesStore = markerStore,
                    activeVersionUuid = song.versionA,
                    now = { SCOPE_FIXED_NOW },
                    externalPromptClipboard = ExternalPromptClipboard { copied = it },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun openAnnotation() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
    }

    private fun applyEnglishScope(mode: ScopeMode, keys: Set<String>) {
        runBlocking {
            val proposal = scopeRepository.preview("en", mode, keys)
            assertTrue(scopeRepository.apply(proposal) is ScopeApplyOutcome.Applied)
        }
        composeRule.waitForIdle()
    }

    private fun awaitTextInTag(tag: String, text: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(text) } == true
            }
        }
    }

    private fun assertNoPrivateData(text: String) {
        listOf(
            "译文1", "content://", "IELTS", "CET-4", "已掌握", "范围内",
            "private_note", "我的笔记", "rating", "熟悉度",
        ).forEach { assertFalse("$it leaked into clipboard", text.contains(it, ignoreCase = true)) }
    }

    private fun tableCount(table: String): Long =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table", emptyArray()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else -1L
            }

    private data class StoryboardSong(val trackId: Long, val versionA: String)

    private suspend fun seedStoryboardSong(ids: AfterTheRainIds): StoryboardSong {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "ticket17-song-$stamp",
                title = "After the Rain",
                artist = "Fixture",
                durationMs = 30_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "ticket17-song-fp-$stamp",
                createdAt = SCOPE_FIXED_NOW,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val texts = listOf(
            "Happy in the quiet rain",
            "The harbor light is fading",
            "A silver rain is falling",
            "Your dream is in my dream",
            "Happy by the harbor light",
            "The quiet hours fade away",
        )
        val lines = texts.mapIndexed { index, text ->
            val order = index + 1
            val start = (order - 1) * 3_000L
            lyricLine(order, text, start, start + 2_500L, versionA, translation = "译文$order")
        }
        trackDao.insertLyricLinesForVersion(trackId, versionA, lines)
        val stored = lexemeDao.lyricLinesForVersion(trackId, versionA).associateBy { it.lineOrder }
        val specs = listOf(
            Triple(1, ids.happy, "Happy"),
            Triple(1, ids.quiet, "quiet"),
            Triple(1, ids.rain, "rain"),
            Triple(2, ids.harbor, "harbor"),
            Triple(2, ids.light, "light"),
            Triple(2, ids.fade, "fading"),
            Triple(3, ids.silver, "silver"),
            Triple(3, ids.rain, "rain"),
            Triple(4, ids.dream, "dream"),
            Triple(4, ids.dream, "dream"),
            Triple(5, ids.happy, "Happy"),
            Triple(5, ids.harbor, "harbor"),
            Triple(5, ids.light, "light"),
            Triple(6, ids.quiet, "quiet"),
            Triple(6, ids.fade, "fade"),
        )
        val cursors = mutableMapOf<Int, Int>()
        val occurrences = specs.map { (lineNumber, lexemeId, surface) ->
            val line = requireNotNull(stored[lineNumber])
            val from = cursors[lineNumber] ?: 0
            val start = line.normalizedText.indexOf(surface, from)
            require(start >= 0) { "Missing $surface on line $lineNumber from $from" }
            cursors[lineNumber] = start + surface.length
            OccurrenceEntity(
                lexemeId = lexemeId,
                lyricLineId = line.lyricLineId,
                language = "en",
                surface = surface,
                utf16Start = start,
                utf16End = start + surface.length,
                contextualMeaning = null,
                provenance = null,
                createdAt = SCOPE_FIXED_NOW,
            )
        }
        lexemeDao.insertOccurrences(occurrences)
        val firstLine = requireNotNull(stored[1])
        database.practiceClipDao().insertAll(
            listOf(
                PracticeClipEntity(
                    externalUuid = UUID.randomUUID().toString(),
                    trackId = trackId,
                    sourceVersionUuid = versionA,
                    lyricLineId = firstLine.lyricLineId,
                    lineKey = firstLine.lineKey,
                    lineOrder = firstLine.lineOrder,
                    contextText = firstLine.normalizedText,
                    occurrenceId = null,
                    utf16Start = 0,
                    utf16End = 5,
                    selectedText = "Happy",
                    name = "Happy",
                    startMs = 0L,
                    endMs = 1_000L,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = SCOPE_FIXED_NOW,
                ),
            ),
        )
        return StoryboardSong(trackId, versionA)
    }

    private fun lyricLine(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        versionUuid: String,
        translation: String? = null,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = order,
        rawText = "[00:${"%02d".format((order - 1) * 3)}.00]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
    )

    private fun lineLexeme(
        occurrenceId: Long,
        lexemeId: Long,
        line: LyricLineEntity,
        surface: String,
        start: Int,
        end: Int,
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        lyricLineId = line.lyricLineId,
        lineOrder = line.lineOrder,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = surface.lowercase(),
        displayForm = surface,
        partOfSpeech = null,
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = null,
        contextualMeaning = null,
        provenance = null,
        lineText = line.normalizedText,
        lineStartMs = line.startTimeMs,
        lineEndMs = line.endTimeMs,
    )

    private class RecordingPlayback : PlaybackController {
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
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
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
