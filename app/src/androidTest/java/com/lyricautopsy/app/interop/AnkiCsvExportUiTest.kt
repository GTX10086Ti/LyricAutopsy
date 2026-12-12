package com.lyricautopsy.app.interop

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.review.ReviewLexemeContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T18's UI contract: the non-backup warning and the field mapping are visible
 * on the screen, and the button writes the exact CSV the SAF picker would
 * hand over. The SAF picker itself cannot be driven from a Compose test, so the
 * same sink seam used by the export control captures the file text.
 */
@RunWith(AndroidJUnit4::class)
class AnkiCsvExportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bothStudyModesReachExportsFromTheFixedSongHeader() {
        setDetailContent(source = FakeExportSource())
        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.onNodeWithTag("lyric_study_body").assertIsDisplayed()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_grammar").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_export_anki_csv").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_export_anki_csv").performClick()
        composeRule.onNodeWithTag("anki_csv_export_close").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("lyric_study_body").assertIsDisplayed()

        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_grammar").performClick()
        composeRule.onNodeWithTag("grammar_export_close").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("lexeme_browser").assertIsDisplayed()
    }

    @Test
    fun exportNoticeMappingAndCsvAreVisibleThroughTheSongScreen() {
        var captured: String? = null
        setDetailContent(source = FakeExportSource(), sink = { captured = it })
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_anki_csv").performClick()

        composeRule.onNodeWithTag("anki_csv_toggle_info").performClick()
        composeRule.onNodeWithTag("anki_csv_not_backup_notice")
            .assertIsDisplayed()
            .assertTextContains("不是完整备份", substring = true)
            .assertTextContains("不含音频", substring = true)
            .assertTextContains("完整迁移包", substring = true)
        composeRule.onNodeWithText("T16", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("lyricautopsy-migration-package", substring = true)
            .assertDoesNotExist()
        composeRule.onNodeWithText("Grammar Pack", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("anki_csv_toggle_mapping").performClick()
        composeRule.onNodeWithTag("anki_csv_field_mapping")
            .assertIsDisplayed()
            .assertTextContains("stableId", substring = true)
            .assertTextContains("reviewEvents", substring = true)

        composeRule.onNodeWithTag("export_anki_csv").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("anki_csv_export_status").assertIsDisplayed()

        assertNotNull("导出未生成 CSV", captured)
        val csv = captured.orEmpty()
        assertEquals(CsvColumn.entries.map { it.header }, csv.lines().first().split(","))
        assertTrue(csv.contains(STABLE_UUID))
        assertTrue(csv.contains("Every memory seems to linger"))
        assertTrue(csv.contains("此处：久久不散"))
        assertTrue(csv.contains("KNOW"))
        assertTrue(csv.contains(INTEROP_EXPORT_KIND))
    }

    @Test
    fun noDataLayerDoesNotOfferAMisleadingExportButton() {
        setDetailContent(source = null)

        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_anki_csv").assertDoesNotExist()
        composeRule.onNodeWithTag("anki_csv_not_backup_notice").assertDoesNotExist()
    }

    private fun setDetailContent(
        source: AnkiCsvExportSource?,
        sink: ((String) -> Unit)? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, title = "Midnight Static"),
                    lyricLineDataSource = FakeLyricLineDataSource(),
                    onBack = {},
                    interopExportSource = source,
                    ankiCsvSink = sink,
                )
            }
        }
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("track_playback_bar"))
    }

    private class FakeLyricLineDataSource : LyricLineDataSource {
        private val lines = MutableStateFlow(
            listOf(
                LyricLineEntity(
                    lyricLineId = 1L,
                    trackId = 7L,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[raw]Every memory seems to linger",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "Every memory seems to linger",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "en|Every memory seems to linger|1",
                ),
            ),
        )

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = lines

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class FakeExportSource : AnkiCsvExportSource {
        override suspend fun snapshot(): InteropExportSnapshot {
            val lexeme = LexemeEntity(
                lexemeId = 99L,
                externalUuid = STABLE_UUID,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = null,
                reading = null,
                baseMeaning = "徘徊",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
            )
            return InteropExportSnapshot(
                lexemes = listOf(lexeme),
                contexts = listOf(
                    ReviewLexemeContext(
                        occurrenceId = 7L,
                        lexemeId = lexeme.lexemeId,
                        lyricLineId = 1L,
                        lineOrder = 1,
                        languageTag = "en",
                        surface = "linger",
                        utf16Start = 14,
                        utf16End = 20,
                        normalizedForm = "linger",
                        displayForm = "linger",
                        partOfSpeech = "verb",
                        ipa = null,
                        reading = null,
                        baseMeaning = "徘徊",
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        contextualMeaning = "此处：久久不散",
                        provenance = LexemeProvenance.GENERATED.storageKey,
                        lineText = "Every memory seems to linger",
                        trackId = 7L,
                        trackTitle = "Midnight Static",
                    ),
                ),
                states = listOf(
                    ReviewStateEntity(
                        lexemeId = lexeme.lexemeId,
                        lastRating = "KNOW",
                        lastReviewedAt = 2_000L,
                        dueAt = 9_000L,
                        reviewCount = 1,
                        updatedAt = 2_000L,
                    ),
                ),
                events = listOf(
                    ReviewEventEntity(
                        externalUuid = "event-uuid",
                        lexemeId = lexeme.lexemeId,
                        initialRating = "FUZZY",
                        finalRating = "KNOW",
                        wasRerated = true,
                        detailOpened = true,
                        occurredAt = 2_000L,
                        responseTimeMs = 320L,
                        schedulerVersion = "simple-v1",
                    ),
                ),
            )
        }
    }

    private companion object {
        const val STABLE_UUID = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
    }
}
