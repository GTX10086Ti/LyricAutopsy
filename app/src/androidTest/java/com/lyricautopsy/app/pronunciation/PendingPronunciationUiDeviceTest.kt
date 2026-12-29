package com.lyricautopsy.app.pronunciation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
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
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.library.SelectionClipboard
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 26 · Criteria 1–3 Compose UI journeys on real Room and real selection bar.
 */
@RunWith(AndroidJUnit4::class)
class PendingPronunciationUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private var trackId = 0L
    private var versionUuid = ""
    private var nokoruId = 0L

    @After
    fun closeDb() {
        if (::database.isInitialized) database.close()
    }

    private fun seedReader() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "song-ui-1", title = "夕暮れの駅", artist = "青葉 航",
                durationMs = 20_000L, primaryLanguage = "ja", isMixedLanguage = false,
                sourceFingerprint = "fp-ui-1", createdAt = 1_700_000_000_000L,
            ),
        )
        versionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId, versionUuid = versionUuid, lineOrder = 1,
                    rawStartTimeMs = 1_000L, rawEndTimeMs = null, rawLineNumber = 1,
                    rawText = "[00:01]残って 夜", startTimeMs = 1_000L, endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey, normalizedText = "残って 夜",
                    language = "ja", inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|残って 夜|1", translationText = "残留 夜晚", translationRow = 1,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
        nokoruId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-nokoru-ui", language = "ja", normalizedForm = "残る",
                displayForm = "残る", partOfSpeech = "五段動詞", ipa = null, reading = "のこる",
                baseMeaning = "留下；残留", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L, learnerCreated = false, recognitionDefault = 1,
            ),
        )
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = nokoruId, lyricLineId = line.lyricLineId, language = "ja",
                    surface = "残って", utf16Start = 0, utf16End = 3, contextualMeaning = null,
                    provenance = LexemeProvenance.GENERATED.storageKey, createdAt = 10L,
                ),
            ),
        )
    }

    @Test
    fun selectionBarSavesLiteralPendingWithoutLexemeAndOpensTasksTab() {
        seedReader()
        val repo = RoomPendingPronunciationRepository(database)
        val library = RoomLexemeLibraryRepository(database)
        val tasksOpen = mutableStateOf(false)
        composeRule.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Box {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "夕暮れの駅",
                        trackDurationMs = 20_000L,
                        externalUuid = "song-ui-1",
                    ),
                    lyricLineDataSource = database.trackDao(),
                    onBack = {},
                    lexemeDataSource = database.lexemeDao(),
                    lexemeLibraryRepository = library,
                    pendingPronunciationRepository = repo,
                    onOpenPronunciationTasks = { tasksOpen.value = true },
                    activeVersionUuid = versionUuid,
                )
                if (tasksOpen.value) {
                    PronunciationTasksScreen(
                        pendingRepository = repo,
                        selectionClipboard = SelectionClipboard {},
                        initialTab = PRONUNCIATION_TASKS_TAB_PENDING,
                        onBack = { tasksOpen.value = false },
                    )
                }
                }
            }
        }
        awaitTag("current_lyric_text")
        val lexemesBefore = runBlocking { database.lexemeDao().lexemes().size }

        repeat(3) { attempt ->
            longPressUntilBar("current_lyric_text", 0)
            composeRule.onNodeWithTag("selection_action_add_pending").assertExists()
            composeRule.onNodeWithTag("selection_action_copy").assertExists()
            composeRule.onNodeWithTag("selection_action_create").assertExists()
            composeRule.onNodeWithTag("selection_action_add_pending").performClick()
            awaitTag("pending_save_feedback")
            composeRule.onNodeWithTag("pending_save_feedback")
                .assert(hasText("已加入待补充发音"))
            val rows = runBlocking { repo.allPending() }
            assertEquals(attempt + 1, rows.size)
            if (attempt < 2) {
                composeRule.onNodeWithTag("pending_save_feedback_dismiss").performClick()
                awaitTagGone("pending_save_feedback")
            }
        }
        val firstThree = runBlocking { repo.allPending() }
        assertEquals(3, firstThree.map { it.requestUuid }.distinct().size)
        assertTrue(firstThree.all { it.selectedText == "残って" && it.language == "ja" })
        assertTrue(firstThree.all { it.trackExternalUuid == "song-ui-1" })
        assertTrue(firstThree.all { it.versionUuid == versionUuid })
        assertTrue(firstThree.all { it.lineKey == "ja|残って 夜|1" })
        assertTrue(firstThree.all { it.contextText == "残って 夜" })
        // Optional suggestion from the matched occurrence; never a new lexeme or flag target.
        assertTrue(firstThree.all { it.lexemeId == nokoruId })
        assertEquals(lexemesBefore, runBlocking { database.lexemeDao().lexemes().size })
        assertEquals(0, runBlocking { database.pronunciationPackDao().targetCount() })

        // Non-lyric translation selection saves with nullable source snapshot and valid language.
        composeRule.onNodeWithTag("pending_save_feedback_dismiss").performClick()
        awaitTagGone("pending_save_feedback")
        longPressUntilBar("current_lyric_translation", 0)
        composeRule.onNodeWithTag("selection_action_add_pending").assertExists()
        composeRule.onNodeWithTag("selection_action_add_pending").performClick()
        awaitTagGone("selection_action_bar")
        val allFour = runBlocking { repo.allPending() }
        assertEquals(4, allFour.size)
        val translationRow = allFour.first { it.selectedText != "残って" }
        assertEquals("残留", translationRow.selectedText)
        assertEquals("ja", translationRow.language)
        assertEquals(null, translationRow.trackExternalUuid)
        assertEquals(null, translationRow.lineKey)
        assertEquals(null, translationRow.contextText)
        assertEquals(lexemesBefore, runBlocking { database.lexemeDao().lexemes().size })

        // Open pending tab via feedback action without leaving the song; closing returns to lyric.
        composeRule.onNodeWithTag("pending_save_feedback_dismiss").performClick()
        awaitTagGone("pending_save_feedback")
        longPressUntilBar("current_lyric_text", 0)
        composeRule.onNodeWithTag("selection_action_add_pending").performClick()
        awaitTag("pending_save_view")
        composeRule.onNodeWithTag("pending_save_view").performClick()
        awaitTag("pronunciation_tasks_dialog")
        composeRule.onNodeWithTag("tasks_tab_pending").assertIsSelected()
        composeRule.onNodeWithTag("tasks_tab_pending").assert(hasText("待补充发音 5"))
        composeRule.onNodeWithTag("pending_card_${firstThree[0].requestUuid}").assertExists()
        assertEquals(5, runBlocking { repo.allPending().size })
        composeRule.onNodeWithTag("pronunciation_tasks_back").performClick()
        awaitTagGone("pronunciation_tasks_dialog")
        assertTrue(runBlocking { database.migrationImportDao().recognitionDefaultViolations().isEmpty() })
    }

    @Test
    fun pendingTabSubsetCopyExportFailureAndFlagIndependence() {
        seedReader()
        val repo = RoomPendingPronunciationRepository(database)
        val flagRepo = RoomPronunciationFlagRepository(database, database.pronunciationPackDao(), database.lexemeDao())
        runBlocking {
            flagRepo.saveFlagAndNote(
                LexemePronunciationOwner(nokoruId, "ja", "残る", "のこる"), "残る", true, "nokoru-check",
            )
        }
        val u1 = runBlocking {
            repo.save(PendingPronunciationDraft("ja", "残って", trackExternalUuid = "song-ui-1", contextText = "残って 夜", createdAt = 1_000L))
        }
        val u2 = runBlocking {
            repo.save(PendingPronunciationDraft("ja", "残って", trackExternalUuid = "ghost-deleted-song", contextText = "删除前原句 残って", createdAt = 2_000L))
        }
        val trickyText = "comma, \"quote\"\r\n次の行 🎤"
        val u3 = runBlocking {
            repo.save(PendingPronunciationDraft("en", trickyText, createdAt = 3_000L))
        }

        val copied = mutableListOf<String>()
        val clipboard = SelectionClipboard { copied += it }
        var capturedCsv: String? = null
        var failSink = false
        composeRule.setContent {
            MaterialTheme {
                PronunciationTasksScreen(
                    pendingRepository = repo,
                    flagRepository = flagRepo,
                    selectionClipboard = clipboard,
                    csvExportSink = { csv ->
                        if (failSink) throw IOException("simulated write failure")
                        capturedCsv = csv
                    },
                    initialTab = PRONUNCIATION_TASKS_TAB_PENDING,
                    onBack = {},
                )
            }
        }
        awaitTag("pending_item_checkbox_$u1")
        composeRule.onNodeWithTag("tasks_tab_pending").assertIsSelected()
        composeRule.onNodeWithTag("tasks_tab_pending").assert(hasText("待补充发音 3"))
        composeRule.onNodeWithTag("pending_item_source_$u1").assert(hasText("日语 · 夕暮れの駅"))
        composeRule.onNodeWithTag("pending_item_source_$u2").assert(hasText("日语 · 原歌曲已删除"))
        composeRule.onNodeWithTag("pending_item_checkbox_$u1").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").assertIsOn()

        // Issues tab shows flag-only entry; pending-only items never leak into it, and vice versa.
        composeRule.onNodeWithTag("tasks_tab_issues").performClick()
        composeRule.onNodeWithTag("tasks_tab_issues").assertIsSelected()
        composeRule.onNodeWithTag("tasks_tab_issues").assert(hasText("发音存疑 1"))
        composeRule.onNodeWithTag("pending_card_$u1").assertDoesNotExist()
        composeRule.onNodeWithTag("tasks_tab_pending").performClick()
        awaitTag("pending_item_checkbox_$u1")

        // Clear selection with 全选 toggle -> empty selection disables both actions.
        composeRule.onNodeWithTag("pending_select_all").performClick()
        composeRule.onNodeWithTag("pending_item_checkbox_$u1").assertIsOff()
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").assertIsOff()
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").assertIsOff()
        composeRule.onNodeWithTag("pending_copy_selected").assertIsNotEnabled()
        composeRule.onNodeWithTag("pending_export_csv").assertIsNotEnabled()

        // Select only u2 (one of two identical literal texts).
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").performClick()
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u1").assertIsOff()
        composeRule.onNodeWithTag("pending_selection_count").assert(hasText("已选 1 / 3"))
        composeRule.onNodeWithTag("pending_copy_selected").assert(hasText("复制所选")).performClick()
        assertEquals(listOf("残って"), copied)
        assertEquals(3, runBlocking { repo.allPending().size })

        // Add tricky u3 to the subset and export: exact RFC-4180 rows round-trip.
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").performClick()
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").assertIsOn()
        composeRule.onNodeWithTag("pending_export_csv").performClick()
        composeRule.waitUntil(5_000) { capturedCsv != null }
        val parsed = parseRfc4180(requireNotNull(capturedCsv))
        assertEquals(listOf("language", "headword"), parsed.first())
        assertEquals(
            listOf(listOf("ja", "残って"), listOf("en", trickyText)),
            parsed.drop(1),
        )
        assertEquals(3, runBlocking { repo.allPending().size })

        // Failing write: error reported, requests and subset selection unchanged.
        capturedCsv = null
        failSink = true
        composeRule.onNodeWithTag("pending_export_csv").performClick()
        composeRule.waitUntil(5_000) {
            runCatching {
                composeRule.onNodeWithTag("pending_export_status").assert(hasText("导出失败，请重试。请求已保留"))
                true
            }.getOrDefault(false)
        }
        assertEquals(3, runBlocking { repo.allPending().size })
        composeRule.onNodeWithTag("pending_item_checkbox_$u1").assertIsOff()
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").assertIsOn()

        // 全选 restores all three; export-all keeps DB intact.
        failSink = false
        capturedCsv = null
        composeRule.onNodeWithTag("pending_select_all").performClick()
        composeRule.onNodeWithTag("pending_item_checkbox_$u1").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u2").assertIsOn()
        composeRule.onNodeWithTag("pending_item_checkbox_$u3").assertIsOn()
        composeRule.onNodeWithTag("pending_export_csv").performClick()
        composeRule.waitUntil(5_000) { capturedCsv != null }
        assertEquals(3, parseRfc4180(requireNotNull(capturedCsv)).drop(1).size)
        assertEquals(3, runBlocking { repo.allPending().size })

        // Removing all requests shows empty state without touching the independent flag/note.
        runBlocking { repo.allPending().forEach { repo.delete(it.requestUuid) } }
        awaitTag("pending_empty_state")
        composeRule.onNodeWithTag("pending_empty_state").assert(hasText("待补充列表已清空"))
        composeRule.onNodeWithTag("pending_copy_selected").assertIsNotEnabled()
        composeRule.onNodeWithTag("pending_export_csv").assertIsNotEnabled()
        val flagState = runBlocking {
            flagRepo.observeFlag(LexemePronunciationOwner(nokoruId, "ja", "残る", "のこる")).first()
        }
        assertTrue(flagState.flagged)
        assertEquals("nokoru-check", flagState.readingNote)
    }

    /** Strict RFC-4180 parser preserving exact CRLF/LF inside quoted cells. */
    private fun parseRfc4180(csv: String): List<List<String>> {
        val text = csv.removePrefix("\uFEFF")
        val records = mutableListOf<List<String>>()
        var index = 0
        while (index < text.length) {
            val fields = mutableListOf<String>()
            while (true) {
                val field = StringBuilder()
                if (index < text.length && text[index] == '"') {
                    index++
                    var closed = false
                    while (index < text.length) {
                        val c = text[index]
                        if (c == '"') {
                            if (index + 1 < text.length && text[index + 1] == '"') {
                                field.append('"')
                                index += 2
                            } else {
                                index++
                                closed = true
                                break
                            }
                        } else {
                            field.append(c)
                            index++
                        }
                    }
                    check(closed)
                } else {
                    while (index < text.length && text[index] != ',' && text[index] != '\r' && text[index] != '\n') {
                        field.append(text[index])
                        index++
                    }
                }
                fields += field.toString()
                when {
                    index >= text.length -> break
                    text[index] == ',' -> { index++; continue }
                    text[index] == '\r' -> {
                        index += if (index + 1 < text.length && text[index + 1] == '\n') 2 else 1
                        break
                    }
                    text[index] == '\n' -> { index++; break }
                    else -> error("unexpected char")
                }
            }
            records += fields
        }
        return records
    }

    private fun textLayout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.first()
    }

    private fun longPressUntilBar(tag: String, index: Int) {
        repeat(4) {
            if (composeRule.onAllNodesWithTag("selection_action_bar").fetchSemanticsNodes().isNotEmpty()) return
            longPressAtChar(tag, index)
            runCatching {
                composeRule.waitUntil(3_000) {
                    composeRule.onAllNodesWithTag("selection_action_bar").fetchSemanticsNodes().isNotEmpty()
                }
            }
        }
        awaitTag("selection_action_bar")
    }

    private fun longPressAtChar(tag: String, index: Int) {
        if (tag == "current_lyric_text") {
            composeRule.waitForIdle()
            if (composeRule.onAllNodesWithTag("lyric_context_expand").fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithTag("lyric_context_expand").performClick()
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("lyric_context_expand").fetchSemanticsNodes().isEmpty()
                }
            }
        }
        val layout = textLayout(tag)
        val safe = index.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
        val box = layout.getBoundingBox(safe)
        composeRule.onNodeWithTag(tag).performTouchInput { longClick(Offset(box.left + 2f, (box.top + box.bottom) / 2f)) }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagGone(tag: String) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }
}
