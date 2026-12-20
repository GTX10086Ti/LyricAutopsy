package com.lyricautopsy.app.library

import android.os.ParcelFileDescriptor
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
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
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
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
import java.io.File
import java.io.FileOutputStream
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

    /** The final line's lyric keeps the selection assertions readable. */
    private val finalLineText =
        "Silver lanterns gather while distant rivers remember the quiet moon"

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
                    val configuration = composeRule.activity.resources.configuration
                    kotlin.math.abs(
                        configuration.fontScale - scale.toFloat(),
                    ) < 0.01f &&
                        ((configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                            if (nightMode == "yes") {
                                android.content.res.Configuration.UI_MODE_NIGHT_YES
                            } else {
                                android.content.res.Configuration.UI_MODE_NIGHT_NO
                            })
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("destination_SongLearning").performClick()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("open_track_$testTrackId")
                        .fetchSemanticsNodes().isNotEmpty()
                }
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

                // P15: a row tap selects in place, so the last row stays where
                // the learner tapped it and 回到顶部 is offered instead.
                composeRule.onNodeWithTag("lyric_line_40").assertIsDisplayed().assertIsSelected()
                composeRule.onNodeWithTag("back_to_top").assertIsDisplayed()
                composeRule.onNodeWithTag("back_to_top").performClick()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("back_to_top")
                        .fetchSemanticsNodes().isEmpty()
                }
                composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
                composeRule.onNodeWithTag("main_play_pause").assertIsDisplayed()
                composeRule.onNodeWithTag("playback_seek").assertIsDisplayed()
                // Returning to the top neither seeks nor starts the song.
                composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:00")
                composeRule.onNodeWithTag("back_to_top").assertDoesNotExist()
                // The song controls sit above the card. At 1.3× the card itself
                // starts below the fold, so it is reached the same way a learner
                // would reach it: by scrolling one item further.
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("lyric_context_card"))
                composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextEquals(finalLineText)

                // The final row and its action row are still reachable after
                // that return, at every font scale this loop covers.
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("lyric_line_40"))
                composeRule.onNodeWithTag("lyric_line_40").assertIsDisplayed()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("original_line_40"))
                composeRule.onNodeWithTag("original_line_40").assertIsDisplayed()
                composeRule.onNodeWithTag("single_line_loop_40").assertIsDisplayed()
                // The floating 回到顶部 control owns the bottom-right corner. A
                // row's actions can sit behind it at some scroll offsets, so the
                // final row is scrolled up to the list end — where the reserved
                // bottom room keeps its actions clear — before they are tapped.
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("practice_expand_40"))
                composeRule.onNodeWithTag("lyric_study_body")
                    .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1_000f) }
                composeRule.onNodeWithTag("practice_expand_40").assertIsDisplayed()
                composeRule.onNodeWithTag("practice_expand_40").performClick()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("practice_editor_40"))
                composeRule.onNodeWithTag("practice_editor_40").assertIsDisplayed()
                composeRule.onNodeWithTag("practice_range_slider").assertIsDisplayed()
                composeRule.onNodeWithTag("practice_audition").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_loop").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_start_time")
                    .performScrollTo()
                    .assertTextEquals("A")
                    .assertContentDescriptionEquals("A  起点 00:39.000")
                composeRule.onNodeWithTag("practice_end_time")
                    .performScrollTo()
                    .assertTextEquals("B")
                composeRule.onNodeWithTag("practice_end_time").performClick()
                composeRule.onNodeWithTag("practice_end_time").assertTextEquals("B")
                composeRule.onNodeWithTag("practice_end_time_input")
                    .performScrollTo()
                    .performClick()
                    .assertIsDisplayed()
                composeRule.onNodeWithTag("practice_start_time_input")
                    .performScrollTo()
                    .assertIsDisplayed()
                composeRule.onNodeWithTag("practice_minus").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_plus").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("practice_audition").performScrollTo().assertIsDisplayed()
                shell("input keyevent 4")
                composeRule.onNodeWithTag("practice_expand_40").performClick()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("current_lyric_text"))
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
                // At 1.3× the card is taller than the viewport, so its arrows can
                // rest against the bottom edge, where the floating 回到顶部
                // control covers their right half. Tapping the arrow's free left
                // edge still proves the control itself is reachable.
                composeRule.onNodeWithTag("line_next").performTouchInput {
                    click(Offset(12f, center.y))
                }
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(finalLineText)
                // Returning to item index 0 can leave the oversized first
                // header item partially scrolled at 1.3×. The header item is
                // disposed while the last line is on screen, so scroll the
                // lazy list back to its header first, then bring the mode
                // control into the viewport as a learner can.
                composeRule.onNodeWithTag("lyric_study_body").performScrollToIndex(0)
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("mode_lexemes"))
                composeRule.onNodeWithTag("mode_lexemes")
                    .performScrollTo()
                    .assertIsDisplayed()
                captureReachabilityFrame("${scale}x-${nightMode}")
                composeRule.onNodeWithTag("mode_lexemes")
                    .performClick()
                composeRule.onNodeWithTag("mode_lexemes").assertIsSelected()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    runBlocking {
                        lexemeDao.observeTrackLexemes(testTrackId).first().isNotEmpty()
                    }
                }
                val trackLexemes = runBlocking {
                    lexemeDao.observeTrackLexemes(testTrackId).first()
                }
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("lexeme_browser")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                // A short song renders every card in one lazy slot at index 0.
                // A saved scroll offset can leave the fresh browser parked on
                // its footer slot, which composes no cards at all, so return to
                // the card slot before reading them.
                composeRule.onNodeWithTag("lexeme_browser").performScrollToIndex(0)
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    visibleLexemeCardTags().isNotEmpty()
                }
                // Short lists are rendered as one lazy slot holding every card,
                // so index-based scrolling is out of bounds here. Pick the
                // bottommost composed card directly instead.
                val lastCardTag = visibleLexemeCardTags().last()
                val lastCardId = lastCardTag.removePrefix("lexeme_card_").toLong()
                val contextLine = trackLexemes.first { it.lexemeId == lastCardId }.lineText
                composeRule.onNodeWithTag(lastCardTag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performClick()
                composeRule.onNodeWithTag("lexeme_browser")
                    .performScrollToNode(hasTestTag("lexeme_context_line"))
                composeRule.onNodeWithTag("lexeme_context_label")
                    .performScrollTo()
                    .assertIsDisplayed()
                composeRule.onNodeWithTag("lexeme_context_line")
                    .performScrollTo()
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
        ).also { trackId ->
            // Ticket 02: first recognition only processes scheduled work; a
            // freshly seeded Lyric version schedules its confirmed languages.
            val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
            lexemeDao.insertPendingExtractions(
                listOf(PendingLexemeExtractionEntity(versionUuid = versionUuid, language = "en")),
            )
        }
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

    /** Save labeled full-screen evidence on device for later pulling from the test app. */
    private fun captureReachabilityFrame(label: String) {
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext
                .getExternalFilesDir(null),
            "ticket25c",
        ).apply { mkdirs() }
        val file = File(directory, "lexeme-control-$label.png")
        composeRule.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
            FileOutputStream(file).use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
            bitmap.recycle()
        }
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }
}
