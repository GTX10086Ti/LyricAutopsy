package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** T12 acceptance: answer mapping, language partition, actions and user content. */
@RunWith(AndroidJUnit4::class)
class ReviewDetailContextsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repository = FakeReviewRepository()
    private val userContent = FakeReviewUserContentRepository()
    private val playback = FakeReviewPlayback()
    private var backToLyricsCalls = 0
    private var grammarCalls = 0

    @Before
    fun seedContexts() {
        repository.contexts.value = listOf(
            context(
                occurrenceId = 101L,
                trackId = 1L,
                lineOrder = 2,
                lexemeId = 3L,
                surface = "lingers",
                title = "Song A",
                lineText = "Every lingers in the dark.",
            ),
            context(
                occurrenceId = 102L,
                trackId = 2L,
                lineOrder = 1,
                lexemeId = 3L,
                surface = "linger",
                title = "Song B",
                lineText = "Linger here.",
            ),
            context(
                occurrenceId = 103L,
                trackId = 1L,
                lineOrder = 3,
                lexemeId = 4L,
                languageTag = "ja",
                surface = "残って",
                normalizedForm = "残る",
                title = "Song A",
                lineText = "胸に残って",
                reading = "のこる",
                ipa = null,
            ),
        )
    }

    @Test
    fun surfaceMappingAndEveryContextActionAreVisible() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
        composeRule.onNodeWithTag("review_surface_lexeme").assertDoesNotExist()
        composeRule.onNodeWithTag("review_detail_part_of_speech")
            .assertTextEquals("词性：verb")
        composeRule.onNodeWithTag("review_detail_pronunciation")
            .assertTextEquals("IPA：/ˈlɪŋɡəz/")
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("释义：徘徊")
        composeRule.onAllNodesWithTag("review_detail_meaning_source").assertCountEquals(1)
        composeRule.onAllNodesWithTag("review_context_meaning_source").assertCountEquals(0)

        // AC2: two English contexts from two songs, no Japanese line.
        composeRule.onAllNodes(hasTestTag("review_detail_context_101")).assertCountEquals(1)
        composeRule.onAllNodes(hasTestTag("review_detail_context_102")).assertCountEquals(1)
        composeRule.onAllNodes(hasTestTag("review_detail_context_103")).assertCountEquals(0)
        composeRule.onAllNodesWithTag("review_context_track").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_line").assertCountEquals(2)
        val originalLyric = composeRule.onAllNodesWithTag("review_context_line")[0]
            .fetchSemanticsNode().config[SemanticsProperties.Text].single()
        assertEquals("Every lingers in the dark.", originalLyric.text)
        assertTrue(originalLyric.spanStyles.any { it.start == 6 && it.end == 13 })
        composeRule.onAllNodes(hasText("Song A", substring = true)).assertCountEquals(1)
        composeRule.onAllNodes(hasText("Song B", substring = true)).assertCountEquals(1)

        // AC3: every context offers all three actions; playback without a
        // usable media source states why it is disabled.
        composeRule.onAllNodesWithTag("review_context_play").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_back_to_lyrics").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_grammar").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_grammar_state").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_play")[0].assertIsEnabled()
        composeRule.onAllNodesWithTag("review_context_play")[1].assertIsNotEnabled()
        composeRule.onAllNodesWithTag("review_context_play_unavailable").assertCountEquals(1)

        composeRule.onAllNodesWithTag("review_context_play")[0].performClick()
        assertEquals(1, playback.requests.size)
        assertEquals(1L, playback.requests.first().trackId)
        composeRule.onAllNodesWithTag("review_context_back_to_lyrics")[0].performClick()
        assertEquals(1, backToLyricsCalls)
        composeRule.onAllNodesWithTag("review_context_grammar")[0].performClick()
        assertEquals(1, grammarCalls)
    }

    @Test
    fun missingMeaningIsShownOnceAlongsideTheOriginalLyricLine() {
        repository.contexts.value = listOf(
            context(
                occurrenceId = 201L,
                trackId = 1L,
                lineOrder = 1,
                lexemeId = 3L,
                surface = "apple",
                normalizedForm = "apple",
                title = "Song A",
                lineText = "An apple falls from the tree.",
                baseMeaning = null,
                meaningSource = null,
                provenance = null,
            ),
        )
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()

        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("暂无释义")
        composeRule.onNodeWithTag("review_detail_meaning_source").assertDoesNotExist()
        composeRule.onNodeWithTag("review_context_line")
            .assertTextEquals("An apple falls from the tree.")
    }

    @Test
    fun contextualMeaningIsUsedWhenTheDictionaryGlossIsMissing() {
        repository.contexts.value = listOf(
            context(
                occurrenceId = 202L,
                trackId = 1L,
                lineOrder = 1,
                lexemeId = 3L,
                surface = "apple",
                normalizedForm = "apple",
                title = "Song A",
                lineText = "An apple falls from the tree.",
                baseMeaning = null,
                meaningSource = "GENERATED",
                contextualMeaning = "树上落下的果实",
                provenance = "GENERATED",
            ),
        )
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()

        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("释义：树上落下的果实")
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextEquals("释义来源：语境义")
        composeRule.onAllNodesWithTag("review_detail_meaning_source").assertCountEquals(1)
        composeRule.onAllNodesWithTag("review_context_meaning_source").assertCountEquals(0)
        composeRule.onAllNodes(hasText("暂无释义", substring = true)).assertCountEquals(0)
    }

    @Test
    fun storedMeaningCorrectionStillAppearsWhenTheLexemeHasNoLyricContext() {
        repository.contexts.value = emptyList()
        userContent.content.value = LexemeUserContent(
            lexemeId = 3L,
            meaningOverride = "我保存的释义",
        )
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()

        composeRule.onNodeWithTag("review_detail_contexts_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("释义：我保存的释义")
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextEquals("释义来源：我的纠正")
        composeRule.onAllNodesWithTag("review_detail_meaning_source").assertCountEquals(1)
        composeRule.onNodeWithTag("lexeme_meaning_override_field")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.EditableText,
                    AnnotatedString("我保存的释义"),
                ),
            )
        composeRule.onAllNodesWithTag("lexeme_meaning_override_field").assertCountEquals(1)
        composeRule.onAllNodesWithTag("review_detail_base_meaning").assertCountEquals(1)
    }

    @Test
    fun mixedReviewShowsOnlyTheSelectedLanguageAndSaysSo() {
        setHome()
        composeRule.onNodeWithTag("review_start_mixed").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()

        composeRule.onNodeWithTag("review_detail_mixed_notice").assertIsDisplayed()
        composeRule.onAllNodesWithTag("review_context_track").assertCountEquals(2)
        composeRule.onAllNodes(hasText("のこる", substring = true)).assertCountEquals(0)
    }

    @Test
    fun japaneseDetailKeepsItsOwnReadingAndContexts() {
        val seeded = repository.contexts.value
        composeRule.setContent {
            MaterialTheme {
                ReviewDetailScreen(
                    queue = ReviewQueueState(
                        languageTag = null,
                        mode = ReviewQueueMode.MIXED,
                        orderedLexemeIds = listOf(4L, 3L),
                    ),
                    entries = ENTRIES,
                    rating = ReviewRating.FUZZY,
                    lexemeId = 4L,
                    onExit = {},
                    onRerate = {},
                    onNext = {},
                    contextsFlow = flowOf(seeded),
                    mixedReview = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_detail_mixed_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_pronunciation")
            .assertTextEquals("读音（假名）：のこる")
        composeRule.onAllNodesWithTag("review_context_track").assertCountEquals(1)
        // The occurrence remains in its original lyric line without a jargon mapping row.
        composeRule.onAllNodes(hasText("残って", substring = true)).assertCountEquals(1)
        composeRule.onAllNodes(hasText("lingers", substring = true)).assertCountEquals(0)
    }

    @Test
    fun notesAndTagsAreReachableFromTheDetail() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        composeRule.onNodeWithTag("lexeme_note_field").performTextInput("注意搭配")
        // The editor sits below the fold; invoke the click semantics action so
        // the assertion is about wiring, not touch coordinates.
        composeRule.onNodeWithTag("lexeme_note_save")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("lexeme_tag_input").performTextInput("focus")
        composeRule.onNodeWithTag("lexeme_tag_add")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            userContent.content.value?.note == "注意搭配" && userContent.tags.value == listOf("focus")
        }

        assertEquals("注意搭配", userContent.content.value?.note)
        assertEquals(listOf("focus"), userContent.tags.value)
    }

    @Test
    fun notesAndTagsRemainEditableWhenRecordingIsUnavailable() {
        setHome(mapOf(1L to null, 2L to null))
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        // Lyrics and review stay readable; only playback is disabled with a reason.
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
        composeRule.onAllNodesWithTag("review_context_play").assertCountEquals(2)
        composeRule.onAllNodesWithTag("review_context_play")[0].assertIsNotEnabled()
        composeRule.onAllNodesWithTag("review_context_play_unavailable").assertCountEquals(2)

        composeRule.onNodeWithTag("lexeme_note_field").performTextInput("离线也能记")
        composeRule.onNodeWithTag("lexeme_note_save")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            userContent.content.value?.note == "离线也能记"
        }
        assertEquals("离线也能记", userContent.content.value?.note)
    }

    @Test
    fun recallNeverShowsAnswerContentEvenWhenContextsAreLoaded() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()

        composeRule.onNodeWithTag("review_detail_answer").assertDoesNotExist()
        listOf("基础释义", "读音", "发音", "词性", "语境", "语法", "标签", "笔记", "试听")
            .forEach { token ->
                composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                    .assertCountEquals(0)
            }
        assertTrue(playback.requests.isEmpty())
    }

    @Test
    fun aPreviewFailureInTheAnswerShowsARetryAction() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        playback.state.value = PlaybackState.Error(PlaybackStage.PREVIEW, "音频解码失败")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_playback_error", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasText("音频解码失败", substring = true))
        composeRule.onNodeWithTag("review_playback_retry").performClick()
        composeRule.waitForIdle()

        assertEquals(1, playback.retryPreviewCalls)
    }

    private fun setHome(sourcesOverride: Map<Long, MediaSourceEntity?>? = null) {
        val sources = sourcesOverride ?: mapOf(
            1L to MediaSourceEntity(
                trackId = 1L,
                sourceKind = "LOCAL_FILE",
                locator = "content://audio/1",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
            ),
            // Track 2 has no media source: explicit disabled state.
            2L to null,
        )
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    userContentRepository = userContent,
                    mediaSourceDataSource = FakeMediaSourceDataSource(sources),
                    playback = playback,
                    onOpenReviewLyricLine = { backToLyricsCalls++ },
                    onOpenReviewGrammarPack = { grammarCalls++ },
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun temporaryAudioKeepsReviewPlaybackAvailableWithTheSharedWarning() {
        setHome(
            mapOf(
                1L to MediaSourceEntity(
                    trackId = 1L,
                    sourceKind = "LOCAL_FILE",
                    locator = "content://audio/1",
                    healthState = MediaHealthState.NOT_PERSISTABLE.storageKey,
                    permissionState = "NOT_PERSISTABLE",
                    permissionDetail = null,
                    createdAt = 0L,
                ),
                2L to null,
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        composeRule.onAllNodesWithTag("review_context_audio_warning").assertCountEquals(1)
        composeRule.onNodeWithTag("review_context_audio_warning")
            .assertTextEquals("仅临时可读，失效后可重新关联")
        composeRule.onAllNodesWithTag("review_context_play")[0].assertIsEnabled()
        composeRule.onAllNodesWithTag("review_context_play")[1].assertIsNotEnabled()
    }
}

private fun context(
    occurrenceId: Long,
    trackId: Long,
    lineOrder: Int,
    lexemeId: Long,
    surface: String,
    title: String,
    lineText: String,
    languageTag: String = "en",
    normalizedForm: String = "linger",
    reading: String? = null,
    ipa: String? = "/ˈlɪŋɡəz/",
    baseMeaning: String? = "徘徊",
    meaningSource: String? = "DICTIONARY",
    contextualMeaning: String? = null,
    provenance: String? = "DICTIONARY",
): ReviewLexemeContext = ReviewLexemeContext(
    occurrenceId = occurrenceId,
    lexemeId = lexemeId,
    lyricLineId = occurrenceId,
    lineOrder = lineOrder,
    languageTag = languageTag,
    surface = surface,
    utf16Start = lineText.indexOf(surface).coerceAtLeast(0),
    utf16End = lineText.indexOf(surface).coerceAtLeast(0) + surface.length,
    normalizedForm = normalizedForm,
    displayForm = normalizedForm,
    partOfSpeech = "verb",
    ipa = ipa,
    reading = reading,
    baseMeaning = baseMeaning,
    meaningSource = meaningSource,
    contextualMeaning = contextualMeaning,
    provenance = provenance,
    lineText = lineText,
    lineStartMs = 1_000L,
    lineEndMs = 2_000L,
    trackId = trackId,
    trackTitle = title,
)

/** In-memory user layer: writes are visible through the same Flows the UI uses. */
private class FakeReviewUserContentRepository : UserContentRepository {
    val content = MutableStateFlow<LexemeUserContent?>(null)
    val tags = MutableStateFlow<List<String>>(emptyList())

    override fun observeContent(lexemeId: Long): Flow<LexemeUserContent?> = content
    override fun observeTags(lexemeId: Long): Flow<List<String>> = tags
    override fun observeOverride(lexemeId: Long, field: UserOverrideField) = content.map {
        when (field) {
            UserOverrideField.MEANING -> it?.meaningOverride
            UserOverrideField.IPA -> it?.ipaOverride
            UserOverrideField.READING -> it?.readingOverride
        }
    }
    override fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>> = flowOf(emptySet())
    override fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>> =
        flowOf(emptyMap())
    override suspend fun setNote(lexemeId: Long, note: String?) {
        content.value = (content.value ?: LexemeUserContent(lexemeId)).copy(note = note)
    }
    override suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity) = Unit
    override suspend fun setHidden(lexemeId: Long, hidden: Boolean) = Unit
    override suspend fun addTag(lexemeId: Long, name: String) {
        tags.value = (tags.value + name.trim().lowercase()).distinct().sorted()
    }
    override suspend fun removeTag(lexemeId: Long, name: String) {
        tags.value = tags.value - name
    }
    override suspend fun setOverride(lexemeId: Long, field: UserOverrideField, value: String?) = Unit
    override suspend fun clearOverride(lexemeId: Long, field: UserOverrideField) = Unit
    override suspend fun setGrammarPointHidden(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) = Unit
    override suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String) = Unit
    override suspend fun hiddenGrammarPoints() = emptyList<com.lyricautopsy.app.usercontent.ExportedHiddenGrammarPoint>()
    override suspend fun exportJson(exportedAt: Long): String = ""
    override suspend fun restoreJson(text: String): UserContentRestoreResult =
        UserContentRestoreResult.Rejected("unused")
}

private class FakeMediaSourceDataSource(
    private val sources: Map<Long, MediaSourceEntity?>,
) : TrackMediaSourceDataSource {
    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
        flowOf(sources[trackId])
}

private class FakeReviewPlayback : PlaybackController {
    override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val requests = mutableListOf<PreviewRequest>()
    var retryPreviewCalls = 0
        private set

    override fun previewLine(
        trackId: Long,
        uri: String,
        lineId: Long,
        startMs: Long,
        endMs: Long,
        loop: Boolean,
    ) {
        requests += PreviewRequest(trackId, lineId, uri, startMs, endMs, loop)
        state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
    }
    override fun playTrack(trackId: Long, uri: String) = Unit
    override fun pauseMain() = Unit
    override fun retryMain(uri: String) = Unit
    override fun retryPreview() {
        retryPreviewCalls += 1
    }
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
