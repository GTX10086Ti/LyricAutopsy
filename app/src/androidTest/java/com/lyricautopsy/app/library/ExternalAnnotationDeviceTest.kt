package com.lyricautopsy.app.library

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.MainActivity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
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
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import javax.inject.Inject

/**
 * Ticket 14 / P13 through the real Hilt activity: both buttons put exactly the
 * promised text on the real ClipboardManager, the preview is read-only, targeted
 * selections require a chip, and leaving the song writes no library data.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class ExternalAnnotationDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var lexemeDao: LexemeDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    private val targetContext
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val clipboard
        get() = targetContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    @Test
    fun previewAndBothClipboardVariantsStayOfflineAndReadOnly() {
        hiltRule.inject()
        val requested = targetContext.packageManager
            .getPackageInfo(targetContext.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        assertFalse("INTERNET must not be requested", Manifest.permission.INTERNET in requested)

        val fixture = seedTrack()
        try {
            openSong(fixture.trackId)
            val countsBefore = libraryCounts()

            composeRule.onNodeWithTag("track_detail_overflow").performClick()
            composeRule.onNodeWithTag("menu_external_annotation").performClick()
            composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("external_scope_all").assertIsSelected()
            composeRule.onNodeWithTag("external_scope_targeted").assertIsEnabled()
            composeRule.onNodeWithTag("external_copy_scope_note").assertIsDisplayed()
            composeRule.onNodeWithTag("external_prompt_preview")
                .assertIsDisplayed()
                .assert(SemanticsMatcher("prompt preview is read-only") { node ->
                    node.config.getOrNull(SemanticsProperties.EditableText) == null
                })
            assertPreviewContains("external_prompt_preview", "1. [00:00.820 – 00:01.340] Train Window")
            assertPreviewContains("external_prompt_preview", "3. [00:04.000 – 00:05.000] GO again")

            clipboard.setPrimaryClip(ClipData.newPlainText("clear", ""))
            composeRule.onNodeWithTag("external_copy_prompt").assertIsEnabled().performClick()
            val basic = clipboardText()
            assertTrue(basic.contains("Using the English lyrics and the available recording"))
            assertTrue(basic.contains("\"version\":1"))
            assertTrue(basic.contains("\"startMs\":820"))
            assertTrue(basic.contains("set estimated to true"))
            assertTrue(basic.contains("exact excerpt"))
            assertFalse(basic.contains("External annotation fixture"))
            assertFalse(basic.contains("1. [00:00.820"))
            assertNoForbiddenData(basic)

            clipboard.setPrimaryClip(ClipData.newPlainText("clear", ""))
            composeRule.onNodeWithTag("external_copy_with_lyrics").performClick()
            val full = clipboardText()
            assertTrue(full.startsWith(basic))
            assertTrue(full.contains("External annotation fixture · Test Artist · 00:18"))
            assertTrue(full.contains("1. [00:00.820 – 00:01.340] Train Window"))
            assertTrue(full.contains("2. [00:02.000 – 00:03.000] go go home"))
            assertTrue(full.contains("3. [00:04.000 – 00:05.000] GO again"))
            assertTrue(full.contains("4. [00:07.200 – 00:10.800] Remember your name"))
            assertFalse(full.contains("[raw]"))
            assertFalse(full.contains("中文翻译"))
            assertNoForbiddenData(full)

            // The scope chips scroll horizontally; bring the manual chip into
            // view before tapping it on a narrow phone window.
            composeRule.onNodeWithTag("external_scope_targeted").performScrollTo().performClick()
            composeRule.onNodeWithTag("external_copy_prompt").assertIsNotEnabled()
            composeRule.onNodeWithTag("external_copy_with_lyrics").assertIsNotEnabled()
            composeRule.onNodeWithTag("external_target_2:0:2").performScrollTo()
                .assertIsDisplayed().assertTextEquals("第 2 句 · go (1/2)")
            composeRule.onNodeWithTag("external_target_2:3:5").performScrollTo()
                .assertIsDisplayed().assertTextEquals("第 2 句 · go (2/2)")
            composeRule.onNodeWithTag("external_target_2:0:2").performClick()
            composeRule.onNodeWithTag("external_target_2:3:5").performScrollTo().performClick()
            composeRule.onNodeWithTag("external_target_2:0:2").assertIsSelected()
            composeRule.onNodeWithTag("external_target_2:3:5").assertIsSelected()
            composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().assertIsEnabled()

            clipboard.setPrimaryClip(ClipData.newPlainText("clear", ""))
            composeRule.onNodeWithTag("external_copy_prompt").performScrollTo().performClick()
            composeRule.waitForIdle()
            val targetedBasic = clipboardText()
            assertTrue("targeted clipboard: $targetedBasic",
                targetedBasic.contains("line 2 (occurrence 1 of 2 in this line) \"go\""))
            assertTrue(targetedBasic.contains("line 2 (occurrence 2 of 2 in this line) \"go\""))
            assertFalse(targetedBasic.contains("External annotation fixture"))
            assertFalse(targetedBasic.contains("1. [00:00.820"))
            assertNoForbiddenData(targetedBasic)

            clipboard.setPrimaryClip(ClipData.newPlainText("clear", ""))
            composeRule.onNodeWithTag("external_copy_with_lyrics").performScrollTo().performClick()
            composeRule.waitForIdle()
            val targetedFull = clipboardText()
            assertTrue(targetedFull.startsWith(targetedBasic))
            assertTrue(targetedFull.contains("4. [00:07.200 – 00:10.800] Remember your name"))
            assertNoForbiddenData(targetedFull)

            composeRule.onNodeWithTag("external_annotation_close").performClick()
            composeRule.onNodeWithTag("track_detail_back").performClick()
            assertEquals(countsBefore, libraryCounts())
        } finally {
            cleanup(fixture)
            clipboard.setPrimaryClip(ClipData.newPlainText("clear", ""))
        }
    }

    @Test
    fun previewScreenOpenCancelAndReopenWritesNoRoomOrPreferences() {
        hiltRule.inject()
        val fixture = seedTrack()
        try {
            openSong(fixture.trackId)
            val countsBefore = protectedCounts()
            val prefsBefore = targetContext
                .getSharedPreferences("listening_practice_preferences", Context.MODE_PRIVATE)
                .all.toMap()

            repeat(2) {
                composeRule.onNodeWithTag("track_detail_overflow").performClick()
                composeRule.onNodeWithTag("menu_external_annotation").performClick()
                composeRule.onNodeWithTag("external_import_section").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("external_pick_file").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
                assertTrue(
                    composeRule.onAllNodesWithTag("external_annotation_dialog")
                        .fetchSemanticsNodes().isEmpty(),
                )
            }
            composeRule.onNodeWithTag("track_detail_back").performClick()

            assertEquals(countsBefore, protectedCounts())
            assertEquals(prefsBefore, targetContext
                .getSharedPreferences("listening_practice_preferences", Context.MODE_PRIVATE)
                .all.toMap())
        } finally {
            cleanup(fixture)
        }
    }

    private fun protectedCounts(): List<Long> = listOf(
        "tracks", "lyric_lines", "occurrences", "lexemes", "practice_clips",
        "review_states", "review_events", "user_lexeme_content", "tags",
    ).map { table ->
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table", emptyArray()).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else -1L
            }
    }

    private fun assertNoForbiddenData(text: String) {
        listOf("content://", "localPath", "录音路径", "private_note", "我的笔记", "rating", "熟悉度", "review")
            .forEach { assertFalse("$it leaked into clipboard", text.contains(it, ignoreCase = true)) }
    }

    private fun clipboardText(): String =
        clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    private fun assertPreviewContains(tag: String, substring: String) {
        val rendered = composeRule.onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString("\n") { it.text }
        assertTrue("preview missing $substring", rendered.contains(substring))
    }

    private fun openSong(trackId: Long) {
        composeRule.onNodeWithTag("destination_SongLearning").performClick()
        composeRule.onNodeWithTag("open_track_$trackId").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("track_detail_song_title")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
    }

    private fun libraryCounts(): List<Long> = listOf("tracks", "lyric_lines", "occurrences", "practice_clips")
        .map { table ->
            database.openHelper.readableDatabase
                .query("SELECT COUNT(*) FROM $table", emptyArray()).use { cursor ->
                    if (cursor.moveToFirst()) cursor.getLong(0) else -1L
                }
        }

    private fun seedTrack(): Fixture = runBlocking {
        val id = UUID.randomUUID().toString()
        val title = "External annotation fixture"
        val trackId = trackDao.insertTrackWithMediaSource(
            track = TrackEntity(
                externalUuid = id,
                title = title,
                artist = "Test Artist",
                durationMs = 18_000L,
                primaryLanguage = "en",
                sourceFingerprint = "external-prompt-$id",
                createdAt = System.currentTimeMillis(),
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://lyricautopsy.test/external-prompt",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = System.currentTimeMillis(),
            ),
            lyricLines = listOf(
                line(1, "Train Window", 820L, 1_340L),
                line(2, "go go home", 2_000L, 3_000L),
                line(3, "GO again", 4_000L, 5_000L),
                line(4, "Remember your name", 7_200L, 10_800L),
            ),
        )
        val lines = trackDao.observeLyricLines(trackId).first().sortedBy { it.lineOrder }
        val lexemeId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "ticket14-go-$id",
                language = "en",
                normalizedForm = "go",
                displayForm = "go",
                partOfSpeech = null,
                ipa = null,
                baseMeaning = null,
                meaningSource = null,
                createdAt = System.currentTimeMillis(),
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                occurrence(lexemeId, lines[1].lyricLineId, "go", 0, 2),
                occurrence(lexemeId, lines[1].lyricLineId, "go", 3, 5),
            ),
        )
        Fixture(trackId, lexemeId)
    }

    private fun line(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        trackId = 0L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = order + 40,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private fun occurrence(
        lexemeId: Long,
        lineId: Long,
        surface: String,
        start: Int,
        end: Int,
    ) = OccurrenceEntity(
        lexemeId = lexemeId,
        lyricLineId = lineId,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        contextualMeaning = null,
        provenance = null,
        createdAt = System.currentTimeMillis(),
    )

    private fun cleanup(fixture: Fixture) {
        val writable = database.openHelper.writableDatabase
        val relatedLexemeIds = runBlocking {
            lexemeDao.observeTrackLexemes(fixture.trackId).first().map { it.lexemeId }.distinct()
        }
        writable.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf(fixture.trackId))
        (relatedLexemeIds + fixture.lexemeId).distinct().forEach { lexemeId ->
            writable.execSQL(
                "DELETE FROM lexemes WHERE id = ? AND NOT EXISTS " +
                    "(SELECT 1 FROM occurrences WHERE lexemeId = ?)",
                arrayOf(lexemeId, lexemeId),
            )
        }
    }

    private data class Fixture(val trackId: Long, val lexemeId: Long)
}
