package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.lexicon.RecognitionDefaultOutcome
import com.lyricautopsy.app.lexicon.RoomOccurrenceReassignmentRepository
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 08 UI journey over real Room v16 and the real song reader: expand the
 * repeated 生 card, choose each occurrence target separately, preview and
 * confirm reassignment of just the second 生, cancel without writing, use the
 * separate future-default control, create a new peer from the flow, and see a
 * stale preview rejected without writing.
 */
@RunWith(AndroidJUnit4::class)
class OccurrenceReassignmentUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var library: RoomLexemeLibraryRepository
    private lateinit var reassignment: RoomOccurrenceReassignmentRepository
    private var uuidCounter = 0

    private var trackId = 0L
    private var versionUuid = ""
    private var lineId = 0L
    private var firstLexemeId = 0L
    private var peerLexemeId = 0L
    private var thirdPeerLexemeId = 0L
    private var englishLexemeId = 0L
    private var otherHeadLexemeId = 0L
    private var firstOccurrenceId = 0L
    private var secondOccurrenceId = 0L
    private var clipId = 0L

    @Before
    fun seed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        uuidCounter = 0
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter++
                "t08-ui-uuid-$uuidCounter"
            },
        )
        reassignment = RoomOccurrenceReassignmentRepository(database)

        val lineText = "生の音に、生を感じる"
        trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t08-ui-song",
                title = "夕暮れの駅",
                artist = "青葉 航",
                durationMs = 40_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "t08-ui-fp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        versionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]$lineText",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = lineText,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|$lineText|1",
                    translationText = "从真实的声音里，感受生命。",
                    translationRow = 1,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
        lineId = line.lyricLineId
        assertEquals(0, line.normalizedText.indexOf("生"))
        assertEquals(5, line.normalizedText.indexOf("生", 1))

        firstLexemeId = (
            library.create(
                NewLexemeDraft(
                    language = "ja",
                    headword = "生",
                    meaning = "生的；未经加工的",
                    writtenReading = "なま",
                ),
            ) as LexemeCreationOutcome.Created
            ).lexemeId
        peerLexemeId = (
            library.create(
                NewLexemeDraft(
                    language = "ja",
                    headword = "生",
                    meaning = "生命；人生",
                    writtenReading = "せい",
                ),
            ) as LexemeCreationOutcome.Created
            ).lexemeId
        thirdPeerLexemeId = (
            library.create(
                NewLexemeDraft(
                    language = "ja",
                    headword = "生",
                    meaning = "样子；派头",
                    writtenReading = "しょう",
                    includeInStudyScope = false,
                ),
            ) as LexemeCreationOutcome.Created
            ).lexemeId
        englishLexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t08-ui-en",
                language = "en",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = null,
                ipa = "/sei/",
                reading = null,
                baseMeaning = "English peer",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
                recognitionDefault = 1,
            ),
        )
        otherHeadLexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t08-ui-other",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "五段動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 11L,
                recognitionDefault = 1,
            ),
        )
        val ids = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = firstLexemeId,
                    lyricLineId = lineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                ),
                OccurrenceEntity(
                    lexemeId = firstLexemeId,
                    lyricLineId = lineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 5,
                    utf16End = 6,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                ),
            ),
        )
        firstOccurrenceId = ids[0]
        secondOccurrenceId = ids[1]
        clipId = database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t08-ui-clip",
                trackId = trackId,
                sourceVersionUuid = versionUuid,
                lyricLineId = lineId,
                lineKey = line.lineKey,
                lineOrder = 1,
                contextText = line.normalizedText,
                occurrenceId = secondOccurrenceId,
                utf16Start = 5,
                utf16End = 6,
                selectedText = "生",
                name = "第二处 生",
                startMs = 1200L,
                endMs = 2400L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        seedHistory(firstLexemeId, ReviewRating.KNOW, 100L)
        seedHistory(peerLexemeId, ReviewRating.FUZZY, 200L)
        database.studyScopeDao().upsertPreference(firstLexemeId, "FORCE")
        database.studyScopeDao().upsertPreference(peerLexemeId, "IGNORE")
        setContent()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private fun setContent() {
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = trackId, title = "夕暮れの駅"),
                    lyricLineDataSource = database.trackDao(),
                    onBack = {},
                    lexemeDataSource = database.lexemeDao(),
                    activeVersionUuid = versionUuid,
                    lexemeLibraryRepository = library,
                    occurrenceReassignmentRepository = reassignment,
                    practiceClipDao = database.practiceClipDao(),
                    userContentRepository = userContent,
                    studyEligibilityRepository = RoomStudyEligibilityRepository(database),
                )
            }
        }
        awaitTag("mode_lexemes")
        clickTag("mode_lexemes")
        awaitTag("lexeme_card_$firstLexemeId")
    }

    @Test
    fun secondOccurrenceReassignmentJourneyPreviewsConfirmsAndKeepsFirstAndClip() {
        val eventsBefore = runBlocking { database.reviewEventDao().events() }
        val statesBefore = runBlocking { database.reviewStateDao().states() }
        val preferencesBefore = runBlocking { preferences() }
        val clipBefore = runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() }

        // Expand the repeated 生 card: both occurrences are exposed separately.
        scrollBrowserTo("lexeme_card_$firstLexemeId")
        clickTag("lexeme_card_$firstLexemeId")
        awaitTag("lexeme_occurrences_header")
        scrollToTag("lexeme_occurrence_$secondOccurrenceId")
        composeRule.onNodeWithTag("lexeme_occurrence_context_$firstOccurrenceId")
            .assert(hasText("偏移 0–1", substring = true))
            .assert(hasText("「生」", substring = true))
        composeRule.onNodeWithTag("lexeme_occurrence_context_$secondOccurrenceId")
            .assert(hasText("偏移 5–6", substring = true))
            .assert(hasText("「生」", substring = true))

        // Open 更换关联词条 for the second occurrence only.
        scrollToTag("lexeme_occurrence_reassign_$secondOccurrenceId")
        clickTag("lexeme_occurrence_reassign_$secondOccurrenceId")
        awaitTag("reassignment_target_context")
        composeRule.onNodeWithTag("reassignment_title").assert(hasText("更换关联词条"))
        composeRule.onNodeWithTag("reassignment_language").assert(hasText("日语"))
        composeRule.onNodeWithTag("reassignment_line_text").assert(hasText("生の音に、生を感じる"))
        composeRule.onNodeWithTag("reassignment_line_translation")
            .assert(hasText("从真实的声音里，感受生命。"))
        composeRule.onNodeWithTag("reassignment_target_context")
            .assert(hasText("第 1 句", substring = true))
            .assert(hasText("偏移 5–6", substring = true))
            .assert(hasText("「生」", substring = true))
        composeRule.onNodeWithTag("reassignment_original_link").assert(hasText("原关联 · なま"))
        composeRule.onNodeWithTag("reassignment_target_$secondOccurrenceId").assertIsSelected()
        composeRule.onNodeWithTag("reassignment_target_$firstOccurrenceId").assert(hasText("第 1 处 · なま"))

        // Only same-language, same-headword peers are offered (excluding current).
        scrollToTag("reassignment_peer_$peerLexemeId")
        composeRule.onNodeWithTag("reassignment_peer_$peerLexemeId").assertExists()
        composeRule.onNodeWithTag("reassignment_peer_$thirdPeerLexemeId").assertExists()
        composeRule.onAllNodesWithTag("reassignment_peer_$firstLexemeId").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }
        composeRule.onAllNodesWithTag("reassignment_peer_$englishLexemeId").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }
        composeRule.onAllNodesWithTag("reassignment_peer_$otherHeadLexemeId").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }

        // No peer is preselected; confirm stays disabled until an explicit choice.
        composeRule.onNodeWithTag("reassignment_confirm").assertIsNotEnabled()
        scrollToTag("reassignment_peer_$peerLexemeId")
        clickTag("reassignment_peer_$peerLexemeId")
        composeRule.onNodeWithTag("reassignment_peer_$peerLexemeId").assertIsSelected()
        composeRule.onNodeWithTag("reassignment_confirm").assertIsEnabled()

        // Confirmation sheet explains scope; cancel writes nothing.
        clickTag("reassignment_confirm")
        awaitTag("reassignment_confirm_title")
        composeRule.onNodeWithTag("reassignment_confirm_summary")
            .assert(hasText("第 2 处", substring = true))
            .assert(hasText("生", substring = true))
            .assert(hasText("なま", substring = true))
            .assert(hasText("せい", substring = true))
        composeRule.onNodeWithTag("reassignment_confirm_note")
            .assert(hasText("仅更改这一处", substring = true))
            .assert(hasText("精听片段", substring = true))
        clickTag("reassignment_confirm_cancel")
        awaitTagGone("reassignment_confirm_title")
        assertOccurrence(secondOccurrenceId, firstLexemeId, manuallyAssigned = false)
        assertOccurrence(firstOccurrenceId, firstLexemeId, manuallyAssigned = false)

        // Confirm again and apply in place.
        clickTag("reassignment_confirm")
        awaitTag("reassignment_confirm_title")
        clickTag("reassignment_confirm_apply")
        awaitTagText("reassignment_status", "只更新了第 2 处")
        assertOccurrence(secondOccurrenceId, peerLexemeId, manuallyAssigned = true)
        assertOccurrence(firstOccurrenceId, firstLexemeId, manuallyAssigned = false)
        val second = runBlocking { database.lexemeDao().occurrences().single { it.occurrenceId == secondOccurrenceId } }
        assertNull(second.contextualMeaning)
        assertNull(second.provenance)
        assertEquals(5, second.utf16Start)
        assertEquals(6, second.utf16End)
        assertEquals("生", second.surface)
        assertEquals(lineId, second.lyricLineId)
        assertEquals(clipBefore, runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() })
        assertEquals(secondOccurrenceId, runBlocking { database.practiceClipDao().clipsForTrack(trackId).single().occurrenceId })
        assertEquals(eventsBefore, runBlocking { database.reviewEventDao().events() })
        assertEquals(statesBefore, runBlocking { database.reviewStateDao().states() })
        assertEquals(preferencesBefore, runBlocking { preferences() })
        assertTrue(runBlocking { database.lexemeDao().recognitionDefaultViolations().isEmpty() })

        // Refreshed preview now shows the chosen peer as current.
        awaitTagText("reassignment_original_link", "原关联 · せい")
        scrollToTag("reassignment_peer_$firstLexemeId")
        composeRule.onNodeWithTag("reassignment_peer_$firstLexemeId").assertExists()
        composeRule.onAllNodesWithTag("reassignment_peer_$peerLexemeId").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }

        // Back cancels the dialog; the reader shows both lexeme cards, each with its own occurrence.
        clickTag("reassignment_back")
        awaitTagGone("reassignment_screen")
        scrollBrowserTo("lexeme_card_$peerLexemeId")
        composeRule.onNodeWithTag("lexeme_card_$firstLexemeId").assertExists()
        composeRule.onNodeWithTag("lexeme_card_$peerLexemeId").assertExists()

        // Opening the first occurrence target from the original card previews its own range.
        scrollBrowserTo("lexeme_card_$firstLexemeId")
        if (composeRule.onAllNodesWithTag("lexeme_occurrences_header").fetchSemanticsNodes().isEmpty()) {
            clickTag("lexeme_card_$firstLexemeId")
        }
        awaitTag("lexeme_occurrences_header")
        scrollToTag("lexeme_occurrence_reassign_$firstOccurrenceId")
        clickTag("lexeme_occurrence_reassign_$firstOccurrenceId")
        awaitTag("reassignment_target_context")
        composeRule.onNodeWithTag("reassignment_target_context")
            .assert(hasText("偏移 0–1", substring = true))
            .assert(hasText("「生」", substring = true))
        composeRule.onNodeWithTag("reassignment_target_$firstOccurrenceId").assertIsSelected()
        composeRule.onNodeWithTag("reassignment_original_link").assert(hasText("原关联 · なま"))
        // Switch to the second target inside the dialog: it now belongs to せい.
        clickTag("reassignment_target_$secondOccurrenceId")
        awaitTagText("reassignment_original_link", "原关联 · せい")
        composeRule.onNodeWithTag("reassignment_target_context")
            .assert(hasText("偏移 5–6", substring = true))
        // Cancel: nothing changes.
        clickTag("reassignment_back")
        awaitTagGone("reassignment_screen")
        assertOccurrence(firstOccurrenceId, firstLexemeId, manuallyAssigned = false)
        assertOccurrence(secondOccurrenceId, peerLexemeId, manuallyAssigned = true)
    }

    @Test
    fun separateDefaultControlChangesFutureDefaultAndCancelWritesNothing() {
        val occurrencesBefore = runBlocking { database.lexemeDao().occurrences() }
        val clipBefore = runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() }
        val eventsBefore = runBlocking { database.reviewEventDao().events() }
        val statesBefore = runBlocking { database.reviewStateDao().states() }

        openSecondOccurrenceDialog()

        // Open the separate future-default sheet.
        scrollToTag("reassignment_default_match")
        composeRule.onNodeWithTag("reassignment_default_match")
            .assert(hasText("新歌词默认匹配 · なま", substring = true))
            .assert(hasText("不会改变已有的歌词位置", substring = true))
        clickTag("reassignment_default_match")
        awaitTag("default_match_title")
        composeRule.onNodeWithTag("default_match_title").assert(hasText("默认匹配词条"))
        composeRule.onNodeWithTag("default_match_hint").assert(hasText("只影响未来识别", substring = true))
        composeRule.onNodeWithTag("default_match_current").assert(hasText("当前默认：生 · なま"))
        composeRule.onNodeWithTag("default_match_$firstLexemeId").assertIsSelected()
        composeRule.onNodeWithTag("default_match_$peerLexemeId").assertExists()
        composeRule.onNodeWithTag("default_match_$thirdPeerLexemeId").assertExists()

        // Cancel leaves the old default.
        clickTag("default_match_cancel")
        awaitTagGone("default_match_title")
        assertDefault(firstLexemeId, 1)
        assertDefault(peerLexemeId, null)

        // Select せい: old marker NULL, new marker 1, invariant holds.
        scrollToTag("reassignment_default_match")
        clickTag("reassignment_default_match")
        awaitTag("default_match_title")
        clickTag("default_match_$peerLexemeId")
        awaitTagText("reassignment_status", "新歌词默认匹配已更新")
        awaitTagGone("default_match_title")
        assertDefault(firstLexemeId, null)
        assertDefault(peerLexemeId, 1)
        assertDefault(thirdPeerLexemeId, null)
        assertTrue(runBlocking { database.lexemeDao().recognitionDefaultViolations().isEmpty() })
        assertEquals(peerLexemeId, runBlocking { database.lexemeDao().findLexeme("ja", "生")?.lexemeId })
        // Existing occurrences, clip and histories stay unchanged.
        assertEquals(occurrencesBefore, runBlocking { database.lexemeDao().occurrences() })
        assertEquals(clipBefore, runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() })
        assertEquals(eventsBefore, runBlocking { database.reviewEventDao().events() })
        assertEquals(statesBefore, runBlocking { database.reviewStateDao().states() })

        // Reopen: current default is せい; picking it again writes nothing.
        scrollToTag("reassignment_default_match")
        composeRule.onNodeWithTag("reassignment_default_match")
            .assert(hasText("新歌词默认匹配 · せい", substring = true))
        clickTag("reassignment_default_match")
        awaitTag("default_match_title")
        composeRule.onNodeWithTag("default_match_current").assert(hasText("当前默认：生 · せい"))
        composeRule.onNodeWithTag("default_match_$peerLexemeId").assertIsSelected()
        clickTag("default_match_$peerLexemeId")
        awaitTagText("default_match_status", "已经是当前默认")
        assertDefault(firstLexemeId, null)
        assertDefault(peerLexemeId, 1)
        clickTag("default_match_cancel")
        awaitTagGone("default_match_title")
        clickTag("reassignment_back")
        awaitTagGone("reassignment_screen")
    }

    @Test
    fun newPeerFromReassignmentFlowIsSelectableAndCancelKeepsOccurrences() {
        val occurrencesBefore = runBlocking { database.lexemeDao().occurrences() }
        val clipBefore = runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() }
        val eventsBefore = runBlocking { database.reviewEventDao().events() }
        openSecondOccurrenceDialog()

        scrollToTag("reassignment_new_peer")
        clickTag("reassignment_new_peer")
        awaitTag("new_peer_title")
        composeRule.onNodeWithTag("new_peer_fixed").assert(hasText("日语 · 词头：生"))
        composeRule.onNodeWithTag("new_peer_reading").performScrollTo().performTextInput("せい")
        composeRule.onNodeWithTag("new_peer_meaning").performScrollTo().performTextInput("新同名词条")
        composeRule.onNodeWithTag("new_peer_cue").performScrollTo().performTextInput("新的区分提示")
        composeRule.onNodeWithTag("new_peer_save").performScrollTo().performClick()

        awaitTagText("reassignment_status", "已新建同名词条")
        awaitTagGone("new_peer_title")
        val created = runBlocking {
            database.lexemeDao().lexemesForHeadword("ja", "生").single { it.baseMeaning == "新同名词条" }
        }
        assertTrue(created.learnerCreated)
        assertNull(created.recognitionDefault)
        assertEquals("せい", created.reading)
        assertEquals("新的区分提示", created.recallCue)
        assertTrue(created.lexemeId !in listOf(firstLexemeId, peerLexemeId, thirdPeerLexemeId))
        assertTrue(runBlocking { database.lexemeDao().recognitionDefaultViolations().isEmpty() })
        assertEquals(1, runBlocking { database.lexemeDao().lexemeById(firstLexemeId)?.recognitionDefault })

        // The created peer appears immediately and is selected for the second 生.
        scrollToTag("reassignment_peer_${created.lexemeId}")
        composeRule.onNodeWithTag("reassignment_peer_${created.lexemeId}").assertIsSelected()
        composeRule.onNodeWithTag("reassignment_peer_${created.lexemeId}")
            .assert(hasText("新同名词条", substring = true))
        // Back cancels the reassignment: nothing was applied.
        clickTag("reassignment_back")
        awaitTagGone("reassignment_screen")
        assertEquals(occurrencesBefore, runBlocking { database.lexemeDao().occurrences() })
        assertEquals(clipBefore, runBlocking { database.practiceClipDao().clipsForTrack(trackId).single() })
        assertEquals(eventsBefore, runBlocking { database.reviewEventDao().events() })
    }

    @Test
    fun stalePreviewIsRejectedWithoutWriting() {
        openSecondOccurrenceDialog()
        scrollToTag("reassignment_peer_$peerLexemeId")
        clickTag("reassignment_peer_$peerLexemeId")
        // Change the occurrence after the preview was taken.
        runBlocking {
            database.openHelper.writableDatabase.execSQL(
                "UPDATE occurrences SET manuallyAssigned = 1 WHERE id = $secondOccurrenceId",
            )
        }
        clickTag("reassignment_confirm")
        awaitTag("reassignment_confirm_title")
        clickTag("reassignment_confirm_apply")
        awaitTagText("reassignment_status", "已失效")
        awaitTagGone("reassignment_confirm_title")
        // Nothing was reassigned; the externally changed row is untouched.
        assertOccurrence(secondOccurrenceId, firstLexemeId, manuallyAssigned = true)
        assertOccurrence(firstOccurrenceId, firstLexemeId, manuallyAssigned = false)
        clickTag("reassignment_back")
        awaitTagGone("reassignment_screen")
    }

    // --- helpers ------------------------------------------------------------

    private fun openSecondOccurrenceDialog() {
        scrollBrowserTo("lexeme_card_$firstLexemeId")
        clickTag("lexeme_card_$firstLexemeId")
        awaitTag("lexeme_occurrences_header")
        scrollToTag("lexeme_occurrence_reassign_$secondOccurrenceId")
        clickTag("lexeme_occurrence_reassign_$secondOccurrenceId")
        awaitTag("reassignment_target_context")
    }

    private fun assertOccurrence(occurrenceId: Long, lexemeId: Long, manuallyAssigned: Boolean) {
        val row = runBlocking {
            database.lexemeDao().occurrences().single { it.occurrenceId == occurrenceId }
        }
        assertEquals(lexemeId, row.lexemeId)
        assertEquals(manuallyAssigned, row.manuallyAssigned)
    }

    private fun assertDefault(lexemeId: Long, marker: Int?) {
        assertEquals(marker, runBlocking { database.lexemeDao().lexemeById(lexemeId)?.recognitionDefault })
    }

    private suspend fun seedHistory(lexemeId: Long, rating: ReviewRating, at: Long) {
        database.reviewRecordingDao().record(
            event = ReviewEventEntity(
                externalUuid = "t08-ui-event-$lexemeId-$at",
                lexemeId = lexemeId,
                initialRating = rating.storageKey,
                finalRating = rating.storageKey,
                wasRerated = false,
                detailOpened = true,
                occurredAt = at,
                responseTimeMs = null,
                schedulerVersion = "t08-ui-test",
            ),
            state = ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = rating.storageKey,
                lastReviewedAt = at,
                dueAt = at + 86_400_000L,
                reviewCount = 0,
                updatedAt = at,
            ),
        )
    }

    private suspend fun preferences(): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private fun scrollBrowserTo(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser").performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun scrollToTag(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tag).performScrollTo()
        composeRule.waitForIdle()
    }

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagGone(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitTagText(tag: String, token: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(token) } == true
            }
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
