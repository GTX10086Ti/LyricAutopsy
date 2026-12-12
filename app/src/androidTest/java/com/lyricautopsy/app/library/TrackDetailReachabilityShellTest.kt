package com.lyricautopsy.app.library

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.MainActivity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import javax.inject.Inject

/** Reachability through the real Hilt activity shell at a compact device size. */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class TrackDetailReachabilityShellTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    @Inject
    lateinit var lexemeDao: LexemeDao

    @Test
    fun lastLineAndNavigationControlsAreReachableAtOneAndOnePointThreeScale() {
        hiltRule.inject()
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousNightMode = Regex("Night mode:\\s*(yes|no|auto)")
            .find(shell("cmd uimode night"))
            ?.groupValues
            ?.get(1)
            ?: "auto"
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)
            ?.groupValues
            ?.get(1)
        val lexemeIdsBefore = runBlocking { lexemeDao.lexemes().map { it.lexemeId }.toSet() }
        val testTrackId = seedTrack()

        try {
            // The MuMu device is density 320 dpi; 720x1280 px gives a fixed
            // 360x640 dp app window for this real Activity/Hilt flow.
            shell("wm size 720x1280")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                val configuration = composeRule.activity.resources.configuration
                configuration.screenWidthDp in 340..380 &&
                    configuration.screenHeightDp in 580..680
            }

            listOf("1.0" to "no", "1.0" to "yes", "1.3" to "no", "1.3" to "yes")
                .forEach { (scale, nightMode) ->
                shell("settings put system font_scale $scale")
                shell("cmd uimode night $nightMode")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("destination_SongLearning").performClick()
                composeRule.onNodeWithTag("open_track_$testTrackId").performScrollTo()
                composeRule.onNodeWithTag("open_track_$testTrackId").performClick()

                // The whole-song transport remains reachable in the real shell
                // at both supported font scales, even when it pushes lyric rows
                // below the fold.
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("playback_seek"))
                composeRule.onNodeWithTag("main_play_pause").assertIsDisplayed()
                composeRule.onNodeWithTag("playback_seek").assertIsDisplayed()
                composeRule.onNodeWithTag("playback_elapsed").assertIsDisplayed()
                composeRule.onNodeWithTag("playback_duration").assertIsDisplayed()
                composeRule.onNodeWithTag("follow_playback").assertIsDisplayed()

                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("lyric_line_40"))
                composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
                composeRule.onNodeWithTag("lyric_line_40").assertIsDisplayed().performClick()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("play_line_40"))
                composeRule.onNodeWithTag("play_line_40").assertIsDisplayed()
                composeRule.onNodeWithTag("loop_line_40").assertIsDisplayed()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("practice_expand_40"))
                composeRule.onNodeWithTag("practice_expand_40").performClick()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("practice_editor_40"))
                composeRule.onNodeWithTag("practice_editor_40").assertIsDisplayed()
                // P14: focus the start input to simulate the soft keyboard being
                // open. Both endpoints and the active input must stay reachable
                // by scrolling alone, without clicking any other control.
                composeRule.onNodeWithTag("practice_start_input")
                    .performScrollTo()
                    .performClick()
                listOf(
                    "practice_start_handle",
                    "practice_end_handle",
                    "practice_start_apply",
                    "practice_end_input",
                    "practice_nudge_minus",
                    "practice_nudge_plus",
                    "practice_reset",
                    // Ticket 03: A/B marking and the timeline toggle stay
                    // reachable at both text scales with the keyboard open.
                    "practice_mark_a",
                    "practice_mark_b",
                    "practice_full_range",
                ).forEach { tag ->
                    composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
                }
                val markStartLabel = composeRule.onNodeWithTag("practice_mark_a")
                    .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
                val markEndLabel = composeRule.onNodeWithTag("practice_mark_b")
                    .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
                val rangeLabel = composeRule.onNodeWithTag("practice_full_range")
                    .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
                assert(markStartLabel.any { it.contains("标记起点 A") })
                assert(markEndLabel.any { it.contains("标记终点 B") })
                assert(rangeLabel.any { it.contains("全曲") })
                // P14: the editor is taller than the viewport at 1.3x text, so
                // every horizontal-editor control must be reachable by vertical
                // scrolling, never hidden behind the keyboard or navigation.
                composeRule.onNodeWithTag("practice_start_handle")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_end_handle")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_range_slider")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_nudge_minus")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_nudge_plus")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_reset")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_start_input")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_end_input")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_audition").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_loop").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_start_time")
                    .performScrollTo()
                    .assertTextEquals("● 起点 0:39.000")
                composeRule.onNodeWithTag("practice_end_time")
                    .performScrollTo()
                    .assertTextEquals("终点 0:40.000")
                composeRule.onNodeWithTag("practice_end_time").performClick()
                composeRule.onNodeWithTag("practice_end_time").assertTextEquals("● 终点 0:40.000")
                composeRule.onNodeWithTag("practice_expand_40").performClick()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("current_lyric_text"))
                val finalLineText =
                    "Silver lanterns gather while distant rivers remember the quiet moon"
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(finalLineText)
                composeRule.onNodeWithTag("line_previous")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertIsEnabled()
                composeRule.onNodeWithTag("line_next").assertIsDisplayed().assertIsNotEnabled()

                composeRule.onNodeWithTag("line_previous").performClick()
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextEquals("A memory remembers the quiet ocean")
                composeRule.onNodeWithTag("line_previous")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertIsEnabled()
                composeRule.onNodeWithTag("line_next")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertIsEnabled()
                composeRule.onNodeWithTag("line_next").performClick()
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(finalLineText)
                composeRule.onNodeWithTag("lyric_study_body").performScrollToIndex(0)
                composeRule.onNodeWithTag("mode_lexemes").assertIsDisplayed().performClick()
                composeRule.onNodeWithTag("mode_lexemes").assertIsSelected()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    runBlocking {
                        lexemeDao.observeTrackLexemes(testTrackId).first().isNotEmpty()
                    }
                }
                val trackLexemes = runBlocking {
                    lexemeDao.observeTrackLexemes(testTrackId).first()
                }
                val lexemeCount = trackLexemes.map { it.lexemeId }.distinct().size
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("lexeme_browser")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("lexeme_browser")
                    .performScrollToIndex(lexemeCount - 1)
                val lastCardTag = visibleLexemeCardTags().first()
                val lastCardId = lastCardTag.removePrefix("lexeme_card_").toLong()
                val contextLine = trackLexemes.first { it.lexemeId == lastCardId }.lineText
                composeRule.onNodeWithTag(lastCardTag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performClick()
                composeRule.onNodeWithTag("lexeme_browser")
                    .performScrollToNode(hasTestTag("lexeme_context_line"))
                composeRule.onNodeWithTag("lexeme_context_label").assertIsDisplayed()
                composeRule.onNodeWithTag("lexeme_context_line")
                    .assertIsDisplayed()
                    .assertTextEquals(contextLine)
                composeRule.onNodeWithTag("mode_lyrics").performClick()
                composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
                composeRule.onNodeWithTag("track_detail_back").performClick()
            }
        } finally {
            // Restore global device settings even when an assertion fails.
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            shell("cmd uimode night $previousNightMode")
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            composeRule.waitForIdle()
            val testSongLexemeIds = runBlocking {
                lexemeDao.observeTrackLexemes(testTrackId)
                    .first()
                    .map { it.lexemeId }
                    .distinct()
                    .filter { it !in lexemeIdsBefore }
            }
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM tracks WHERE id = ?",
                arrayOf(testTrackId),
            )
            testSongLexemeIds.forEach { lexemeId ->
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM lexemes WHERE id = ? AND NOT EXISTS " +
                        "(SELECT 1 FROM occurrences WHERE lexemeId = ?)",
                    arrayOf(lexemeId, lexemeId),
                )
            }
            composeRule.waitForIdle()
        }
    }

    private fun seedTrack(): Long = runBlocking {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        trackDao.insertTrackWithMediaSource(
            track = TrackEntity(
                externalUuid = id,
                title = "Reachability shell fixture",
                artist = "Test fixture",
                durationMs = 40_000L,
                primaryLanguage = "en",
                sourceFingerprint = "shell-$id",
                createdAt = now,
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://lyricautopsy.test/reachability",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = now,
            ),
            lyricLines = (1..40).map { order ->
                val start = (order - 1) * 1_000L
                LyricLineEntity(
                    trackId = 0L,
                    lineOrder = order,
                    rawStartTimeMs = start,
                    rawEndTimeMs = start + 1_000L,
                    rawLineNumber = order,
                    rawText = "[raw]Shell line $order",
                    startTimeMs = start,
                    endTimeMs = start + 1_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = if (order == 40) {
                        "Silver lanterns gather while distant rivers remember the quiet moon"
                    } else {
                        "A memory remembers the quiet ocean"
                    },
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
    }

    private fun visibleLexemeCardTags(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher("visible lexeme cards") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)
                    ?.startsWith("lexeme_card_") == true
            },
        )
        .fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }
}
