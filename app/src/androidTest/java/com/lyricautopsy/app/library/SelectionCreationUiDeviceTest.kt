package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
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
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateEntity
import com.lyricautopsy.app.review.ReviewDetailScreen
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.ReviewRecallScreen
import kotlinx.coroutines.flow.Flow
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
 * Ticket 05 device journey over real Room v16 and the real Compose surfaces:
 * long-press selection on the pinned line, original lyrics, translation,
 * definition, example and revealed review answer; exact copy of selection,
 * recognized headword and reading; prefilled 新建词条 from 残って and a phrase;
 * cancel leaves no state across version switch and restoration; unrevealed
 * review answer exposes no selection; existing lookup, line selection,
 * translation toggle and practice draft stay intact.
 */
@RunWith(AndroidJUnit4::class)
class SelectionCreationUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var library: RoomLexemeLibraryRepository
    private var uuidCounter = 0
    private val copies = mutableListOf<String>()
    private val clipboard = SelectionClipboard { copies += it }

    private var trackId = 0L
    private var versionA = ""
    private var versionB = ""
    private var line1Id = 0L
    private var line2Id = 0L
    private var nokoruId = 0L
    private var occurrenceId = 0L

    private val line1Text = "残って 夜"
    private val line2Text = "残っている"

    @Before
    fun seed() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        uuidCounter = 0
        copies.clear()
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter++
                "t05-uuid-$uuidCounter"
            },
        )
        trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t05-song",
                title = "夕暮れの駅",
                artist = "青葉 航",
                durationMs = 20_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "t05-fp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        versionA = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        versionB = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(
                line(versionA, 1, line1Text, 1_000L, 3_000L, "残留 夜晚"),
                line(versionA, 2, line2Text, 3_000L, 5_000L, "正在留下"),
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(
                line(versionB, 1, "夜に残る", 2_000L, 4_000L, "留在夜里"),
            ),
        )
        val linesA = database.lexemeDao().lyricLinesForVersion(trackId, versionA)
        line1Id = linesA.first { it.lineOrder == 1 }.lyricLineId
        line2Id = linesA.first { it.lineOrder == 2 }.lyricLineId

        nokoruId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t05-original-nokoru",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "五段動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
                learnerCreated = false,
                recognitionDefault = 1,
            ),
        )
        occurrenceId = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = nokoruId,
                    lyricLineId = line1Id,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 0,
                    utf16End = 3,
                    contextualMeaning = "语境：留下",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                    createdAt = 10L,
                ),
            ),
        ).single()
        database.studyScopeDao().upsertPreference(nokoruId, "FORCE")
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun readerSurfacesSelectCopyCreatePhraseAndKeepOriginalLexemeAndGestures() {
        var opened: LexemeLookupTarget? = null
        renderReader(onLookup = { opened = it })
        awaitTag("current_lyric_text")
        assertTrue(copies.isEmpty())

        // Pinned line: 残って maps to recognized 残る / のこる.
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        assertTrue(copies.isEmpty())
        for (tag in listOf(
            "selection_action_copy",
            "selection_action_copy_headword",
            "selection_action_copy_reading",
            "selection_action_create",
            "selection_action_cancel",
        )) {
            composeRule.onNodeWithTag(tag).assertExists()
        }
        clickTag("selection_action_copy")
        clickTag("selection_action_copy_headword")
        clickTag("selection_action_copy_reading")
        assertEquals(listOf("残って", "残る", "のこる"), copies)

        // 新建词条 is prefilled with the literal selection and editable; cancel
        // writes no row, no preference and consumes no UUID.
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って"))
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, lexemeCount())
        assertEquals(listOf(nokoruId to "FORCE"), preferences())
        assertEquals(0, uuidCounter)
        assertEquals(listOf("残って", "残る", "のこる"), copies)
        // Long press selects text and must not also open word lookup.
        assertNull(opened)

        // Dragging the end handle extends the literal selection; actions follow
        // the new range, so headword/reading disappear once it spans the line.
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        val pinnedLayout = textLayout("current_lyric_text")
        val lastSelectedChar = pinnedLayout.getBoundingBox(2)
        val handleRadiusPx = with(composeRule.density) { 9.dp.toPx() }
        val endKnob = androidx.compose.ui.geometry.Offset(
            lastSelectedChar.right - handleRadiusPx,
            lastSelectedChar.bottom - handleRadiusPx,
        )
        composeRule.onNodeWithTag("current_lyric_text").performTouchInput {
            down(endKnob)
            moveTo(
                androidx.compose.ui.geometry.Offset(
                    pinnedLayout.size.width + 40f,
                    lastSelectedChar.center.y,
                ),
            )
            up()
        }
        composeRule.waitForIdle()
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_copy_headword").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy_reading").assertDoesNotExist()
        clickTag("selection_action_copy")
        assertEquals("残って 夜", copies.last())
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")

        // Original lyric row (plain selection without recognized match) offers
        // only exact copy and 新建词条; saving a phrase with unchecked scope
        // writes IGNORE and a fresh UUID while 残る and its occurrence stay intact.
        scrollBodyTo("lyric_line_text_2")
        longPressAtChar("lyric_line_text_2", 1)
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_copy").assertExists()
        composeRule.onNodeWithTag("selection_action_create").assertExists()
        composeRule.onNodeWithTag("selection_action_copy_headword").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy_reading").assertDoesNotExist()
        clickTag("selection_action_copy")
        assertEquals("残っている", copies.last())
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残っている"))
        composeRule.onNodeWithTag("new_lexeme_join_scope").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOff()
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTagGone("new_lexeme_headword")
        awaitTagGone("selection_action_bar")
        val created = runBlocking {
            database.lexemeDao().lexemes().single { it.lexemeId != nokoruId }
        }
        assertTrue(created.learnerCreated)
        assertEquals("残っている", created.normalizedForm)
        assertEquals("残っている", created.displayForm)
        assertEquals("t05-uuid-1", created.externalUuid)
        assertEquals(1, created.recognitionDefault)
        assertNull(created.baseMeaning)
        assertNull(created.reading)
        assertEquals(
            listOf(nokoruId to "FORCE", created.lexemeId to "IGNORE"),
            preferences(),
        )
        assertOriginalNokoruUnchanged()
        assertEquals(1, uuidCounter)
        assertEquals(
            listOf("残って", "残る", "のこる", "残って 夜", "残っている"),
            copies,
        )

        // Word lookup still opens the recognized learning record after selection flows.
        clickChar("current_lyric_text", 0)
        composeRule.waitForIdle()
        assertEquals(LexemeLookupTarget(nokoruId, occurrenceId), opened)

        // Original lyric row with a recognized occurrence also offers headword/reading.
        scrollBodyTo("lyric_line_text_1")
        longPressAtChar("lyric_line_text_1", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_copy_headword")
        clickTag("selection_action_copy_reading")
        assertEquals("残る", copies[copies.size - 2])
        assertEquals("のこる", copies.last())
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")

        // Translation is selectable (plain copy + create) and still tappable to hide/reveal.
        longPressAtChar("current_lyric_translation", 0)
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_copy_headword").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy_reading").assertDoesNotExist()
        clickTag("selection_action_copy")
        assertEquals("残留", copies.last())
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残留"))
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(2, lexemeCount())
        assertEquals(1, uuidCounter)
        composeRule.onNodeWithTag("translation_tap_current_1")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("current_lyric_translation").assertDoesNotExist()
        composeRule.onNodeWithTag("translation_view_current_1")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("current_lyric_translation").assertExists()

        // Line selection still works through the row semantics/touch path.
        clickTag("lyric_line_2")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text").assert(hasText("残っている"))
        clickTag("lyric_line_1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text").assert(hasText(line1Text))

        // Expanded lexeme card: the example line is selectable with headword/reading.
        scrollBodyTo("mode_lexemes")
        clickTag("mode_lexemes")
        awaitTag("lexeme_browser")
        awaitTag("lexeme_card_$nokoruId")
        clickTag("lexeme_card_$nokoruId")
        awaitTag("lexeme_context_line")
        scrollBrowserTo("lexeme_context_line")
        longPressAtChar("lexeme_context_line", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_copy")
        clickTag("selection_action_copy_headword")
        clickTag("selection_action_copy_reading")
        assertEquals(listOf("残って", "残る", "のこる"), copies.takeLast(3))
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")
    }

    @Test
    fun detailDefinitionAndExampleSupportSelectionAndKeepCardTap() {
        renderDetail()
        awaitTag("lexeme_detail_meaning")

        // Definition: plain selection -> exact copy + 新建词条, language ja.
        longPressAtChar("lexeme_detail_meaning", 0)
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_copy_headword").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy_reading").assertDoesNotExist()
        clickTag("selection_action_copy")
        assertEquals("留下", copies.last())
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("留下"))
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, lexemeCount())

        // Example line: recognized 残って offers selection, headword and reading.
        val exampleTag = "lexeme_context_line_$occurrenceId"
        scrollDetailTo("lexeme_context_$occurrenceId")
        longPressAtChar(exampleTag, 0, useUnmergedTree = true)
        awaitTag("selection_action_bar")
        clickTag("selection_action_copy")
        clickTag("selection_action_copy_headword")
        clickTag("selection_action_copy_reading")
        assertEquals(listOf("留下", "残って", "残る", "のこる"), copies)
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")

        // The example card still opens its lyric context on a normal click.
        clickTag("lexeme_context_$occurrenceId")
        awaitTag("current_lyric_text")
        composeRule.onNodeWithTag("current_lyric_text").assert(hasText(line1Text))
    }

    @Test
    fun revealedReviewAnswerSupportsSelectionWhileUnrevealedAnswerStaysInaccessible() {
        var revealed by mutableStateOf(false)
        val queue = ReviewQueueState("ja", ReviewQueueMode.SINGLE, listOf(nokoruId))
        val entries = listOf(ReviewLexemeEntry(nokoruId, "ja", "残る"))
        composeRule.setContent {
            MaterialTheme {
                if (!revealed) {
                    ReviewRecallScreen(
                        queue = queue,
                        entries = entries,
                        onExit = {},
                        onSelectRating = { _, _ -> },
                    )
                } else {
                    ReviewDetailScreen(
                        queue = queue,
                        entries = entries,
                        rating = ReviewRating.KNOW,
                        lexemeId = nokoruId,
                        onExit = {},
                        onRerate = {},
                        onNext = {},
                        contextsFlow = database.lexemeDao().observeLexemeContexts(nokoruId, "ja"),
                        lexemeRecordFlow = database.lexemeDao().observeHeadword(nokoruId),
                        lexemeLibraryRepository = library,
                        selectionClipboard = clipboard,
                    )
                }
            }
        }
        awaitTag("review_recall_lexeme")
        composeRule.onNodeWithTag("review_detail_answer").assertDoesNotExist()
        // Before reveal: no selection actions or copy/selection semantics on the prompt.
        longPressAtChar("review_recall_lexeme", 0)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("selection_action_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_create").assertDoesNotExist()
        assertTrue(copies.isEmpty())
        val recallConfig = composeRule.onNodeWithTag("review_recall_lexeme")
            .fetchSemanticsNode().config
        assertNull(recallConfig.getOrNull(SemanticsActions.CopyText))
        assertNull(recallConfig.getOrNull(SemanticsActions.SetSelection))
        assertNull(recallConfig.getOrNull(SemanticsActions.OnLongClick))

        revealed = true
        awaitTag("review_detail_answer")
        awaitTag("review_context_line")
        longPressAtChar("review_context_line", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_copy")
        clickTag("selection_action_copy_headword")
        clickTag("selection_action_copy_reading")
        assertEquals(listOf("残って", "残る", "のこる"), copies)
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")

        // Revealed definition is selectable and can start an editable draft.
        longPressAtChar("review_detail_base_meaning", 3)
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_copy_headword").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_action_copy_reading").assertDoesNotExist()
        clickTag("selection_action_copy")
        assertEquals("留下", copies.last())
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("留下"))
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, lexemeCount())
        assertEquals(0, uuidCounter)

        // Contextual sense line is selectable too.
        longPressAtChar("review_context_meaning", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_copy")
        assertEquals("此处", copies.last())
        clickTag("selection_action_cancel")
        awaitTagGone("selection_action_bar")
    }

    @Test
    fun cancelAndDraftStateDoNotLeakAcrossVersionSwitchRestoreOrPracticeDraft() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent { ReaderWithObservedVersion() }
        awaitTag("current_lyric_text")
        composeRule.onNodeWithTag("current_lyric_text").assert(hasText(line1Text))

        // Open the practice editor: selection flows and cancels must leave it intact.
        scrollBodyTo("practice_expand_1")
        clickTag("practice_expand_1")
        awaitTag("practice_editor_1")

        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って"))
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        awaitTagGone("selection_action_bar")
        assertEquals(1, lexemeCount())
        assertEquals(0, uuidCounter)
        composeRule.onNodeWithTag("practice_editor_1").assertExists()

        // A draft left open does not survive a process/activity restoration.
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").performTextReplacement("改")
        restorationTester.emulateSavedInstanceStateRestore()
        awaitTag("current_lyric_text")
        awaitTagGone("new_lexeme_headword")
        awaitTagGone("selection_action_bar")
        assertEquals(1, lexemeCount())
        assertEquals(0, uuidCounter)
        composeRule.onNodeWithTag("current_lyric_text").assert(hasText(line1Text))

        // A draft left open does not leak into another lyric version either.
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").performTextReplacement("改")
        composeRule.runOnIdle {
            runBlocking {
                assertEquals(1, database.trackLyricStateDao().activate(trackId, versionA, versionB))
            }
        }
        awaitTextShown("夜に残る")
        awaitTagGone("new_lexeme_headword")
        awaitTagGone("selection_action_bar")
        assertEquals(1, lexemeCount())
        assertEquals(0, uuidCounter)

        // Selection and creation still work on the switched version.
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("夜に残る"))
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, lexemeCount())

        // Switch back: cancelled draft still leaves no prefill or lexeme behind.
        composeRule.runOnIdle {
            runBlocking {
                assertEquals(1, database.trackLyricStateDao().activate(trackId, versionB, versionA))
            }
        }
        awaitTextShown(line1Text)
        awaitTagGone("new_lexeme_headword")
        longPressAtChar("current_lyric_text", 0)
        awaitTag("selection_action_bar")
        clickTag("selection_action_create")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って"))
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, lexemeCount())
        assertEquals(0, uuidCounter)
        assertOriginalNokoruUnchanged()
    }

    // --- fixture helpers ----------------------------------------------------

    private fun line(
        version: String,
        order: Int,
        text: String,
        startMs: Long,
        endMs: Long,
        translation: String,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = version,
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:${startMs / 1000}]$text",
        startTimeMs = startMs,
        endTimeMs = endMs,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "ja|$text|$order",
        translationText = translation,
        translationRow = 1,
    )

    private fun renderReader(onLookup: (LexemeLookupTarget) -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "夕暮れの駅",
                        trackDurationMs = 20_000L,
                    ),
                    lyricLineDataSource = database.trackDao(),
                    onBack = {},
                    lexemeDataSource = database.lexemeDao(),
                    lexemeLibraryRepository = library,
                    selectionClipboard = clipboard,
                    onLookup = onLookup,
                    activeVersionUuid = versionA,
                )
            }
        }
    }

    @Composable
    private fun ReaderWithObservedVersion() {
        val initial = remember(trackId) {
            runBlocking { database.trackLyricStateDao().stateFor(trackId) }
        }
        val state = remember(trackId) {
            database.trackLyricStateDao().observeState(trackId)
        }.collectAsState(initial = initial).value
        TrackDetailScreen(
            track = TrackDetailIdentity(
                trackId = trackId,
                title = "夕暮れの駅",
                trackDurationMs = 20_000L,
            ),
            lyricLineDataSource = database.trackDao(),
            onBack = {},
            lexemeDataSource = database.lexemeDao(),
            lexemeLibraryRepository = library,
            selectionClipboard = clipboard,
            activeVersionUuid = state?.activeVersionUuid,
        )
    }

    private fun renderDetail() {
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = nokoruId,
                    dao = database.lexemeDao(),
                    lyrics = database.trackDao(),
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    lexemeLibraryRepository = library,
                    selectionClipboard = clipboard,
                    close = {},
                )
            }
        }
    }

    private fun lexemeCount(): Int = runBlocking { database.lexemeDao().lexemes().size }

    private fun preferences(): List<Pair<Long, String>> = runBlocking {
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }
    }

    private fun assertOriginalNokoruUnchanged() {
        runBlocking {
            val original = requireNotNull(database.lexemeDao().lexemeById(nokoruId))
            assertEquals("t05-original-nokoru", original.externalUuid)
            assertEquals("残る", original.normalizedForm)
            assertEquals("のこる", original.reading)
            assertEquals("留下；残留", original.baseMeaning)
            assertEquals(1, original.recognitionDefault)
            assertFalse(original.learnerCreated)
            val occurrence = database.lexemeDao().occurrences()
                .single { it.occurrenceId == occurrenceId }
            assertEquals(nokoruId, occurrence.lexemeId)
            assertEquals(line1Id, occurrence.lyricLineId)
            assertEquals("残って", occurrence.surface)
            assertEquals(0, occurrence.utf16Start)
            assertEquals(3, occurrence.utf16End)
        }
    }

    private fun textLayout(tag: String, useUnmergedTree: Boolean = false): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(tag, useUnmergedTree = useUnmergedTree).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(results) }
        return results.first()
    }

    private fun longPressAtChar(tag: String, index: Int, useUnmergedTree: Boolean = false) {
        if (tag == "current_lyric_text") {
            // Compact reader (browser maxHeight < 640.dp or fontScale >= 1.3) renders a
            // non-selectable one-line current_lyric_text until 展开 expands the card.
            composeRule.waitForIdle()
            if (composeRule.onAllNodesWithTag("lyric_context_expand").fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithTag("lyric_context_expand").performClick()
                composeRule.waitUntil(TIMEOUT) {
                    composeRule.onAllNodesWithTag("lyric_context_expand")
                        .fetchSemanticsNodes().isEmpty()
                }
            }
        }
        val layout = textLayout(tag, useUnmergedTree)
        val safe = index.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
        val box = layout.getBoundingBox(safe)
        composeRule.onNodeWithTag(tag, useUnmergedTree = useUnmergedTree)
            .performTouchInput { longClick(box.center) }
    }

    private fun clickChar(tag: String, index: Int) {
        val layout = textLayout(tag)
        val safe = index.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
        val box = layout.getBoundingBox(safe)
        composeRule.onNodeWithTag(tag).performTouchInput { click(box.center) }
    }

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun scrollDetailTo(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun scrollBodyTo(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun scrollBrowserTo(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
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

    private fun awaitTextShown(text: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag("current_lyric_text").fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(text) } == true
            }
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
