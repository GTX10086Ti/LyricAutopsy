package com.lyricautopsy.app.library

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.MainActivity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import javax.inject.Inject

/**
 * Ticket 18 · S1.07, S4.01–04 · Stories 30, 33–34, 46 · Database §§2, 5–6.
 *
 * Real Hilt/Room shell: 歌曲详情 → ⋮ → 歌词管理 and the library row overflow
 * both reach management; the list matches A's check/outline/当前 framing;
 * the current version menu shows protection; renaming an inactive version
 * persists through re-query while the active version, other names, filenames,
 * timestamps and order stay unchanged; system Back returns to the caller.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class LyricVersionManagementShellDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var lyricVersionDao: LyricVersionDao

    @Inject
    lateinit var trackLyricStateDao: TrackLyricStateDao

    @Inject
    lateinit var lexemeDao: LexemeDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    private data class Seed(
        val trackId: Long,
        val legacyUuid: String,
        val midUuid: String,
        val newUuid: String,
    )

    private fun line(
        order: Int,
        text: String,
        translation: String? = null,
        inlineTimingMs: String? = null,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = "",
        lineOrder = order,
        rawStartTimeMs = (order - 1) * 1_000L,
        rawEndTimeMs = order * 1_000L,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = (order - 1) * 1_000L,
        endTimeMs = order * 1_000L,
        timingSource = LyricTimingSource.RAW.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = inlineTimingMs,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
        translationRow = if (translation != null) order else null,
        inlineRangesJson = if (inlineTimingMs != null) {
            """[{"utf16Start":0,"utf16End":3,"timeMs":1000}]"""
        } else {
            null
        },
    )

    private fun seedSong(): Seed = runBlocking {
        val stamp = UUID.randomUUID().toString()
        val externalUuid = "ticket18-legacy-$stamp"
        val midUuid = "ticket18-mid-$stamp"
        val newUuid = "ticket18-new-$stamp"
        val base = 1_700_000_000_000L
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = externalUuid,
                title = "Ticket18 Song",
                artist = "Fixture Artist",
                durationMs = 60_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "ticket18-fp-$stamp",
                createdAt = base,
            ),
        )
        trackDao.insertLyricVersion(
            LyricVersionEntity(
                versionUuid = midUuid,
                trackId = trackId,
                displayName = "中间版.lrc",
                fileName = "mid.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = null,
                createdAt = base + 1_000L,
            ),
        )
        trackDao.insertLyricVersion(
            LyricVersionEntity(
                versionUuid = newUuid,
                trackId = trackId,
                displayName = "新版.lrc",
                fileName = "new.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = null,
                createdAt = base + 2_000L,
            ),
        )
        trackDao.insertLyricLinesForVersion(
            trackId, externalUuid,
            listOf(line(1, "Legacy one"), line(2, "Legacy two")),
        )
        trackDao.insertLyricLinesForVersion(
            trackId, midUuid,
            listOf(
                line(1, "Mid one", translation = "中一", inlineTimingMs = "1000").copy(
                    rawText = "[00:00.00]Mid one<00:01.00>",
                ),
                line(2, "Mid two"),
            ),
        )
        trackDao.insertLyricLinesForVersion(
            trackId, newUuid,
            listOf(
                line(1, "New one"),
                line(
                    2, "Hi!", translation = "你好", inlineTimingMs = "1100,1500",
                ).copy(
                    rawText = "[00:01.00]<00:01.10>Hi<00:01.50>!\t你好",
                    inlineRangesJson = """[{"utf16Start":0,"utf16End":2,"timeMs":1100},{"utf16Start":2,"utf16End":3,"timeMs":1500}]""",
                ),
                line(3, "New three"),
            ),
        )
        Seed(trackId, externalUuid, midUuid, newUuid)
    }

    private fun waitForTag(tag: String, timeoutMs: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForNoTag(tag: String, timeoutMs: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun rowTagsInVisualOrder(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher("lyric version rows") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)
                    ?.startsWith("lyric_version_row_") == true
            },
        )
        .fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    @Test
    fun songDetailsAndLibraryOverflowOpenManagementRenameOwnedVersionAndBackReturns() {
        hiltRule.inject()
        val seed = seedSong()
        try {
            // S1.07 library entry: rows show no version labels or counts.
            waitForTag("open_track_${seed.trackId}")
            composeRule.onAllNodesWithText("个版本", substring = true).assertCountEquals(0)
            composeRule.onNodeWithTag("open_track_${seed.trackId}")
                .performScrollTo()
                .performClick()

            // S4.01 Song details overflow → 歌词管理.
            waitForTag("track_detail_overflow")
            composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Ticket18 Song")
            composeRule.onAllNodesWithText("个版本", substring = true).assertCountEquals(0)
            composeRule.onNodeWithTag("track_detail_overflow").performClick()
            waitForTag("menu_lyric_management")
            composeRule.onNodeWithTag("menu_lyric_management").performClick()

            // S4.02 version list: newest first (UUID tie-break), active legacy.
            waitForTag("lyric_version_row_${seed.newUuid}")
            composeRule.onNodeWithTag("lyric_management_title").assertTextEquals("歌词管理")
            composeRule.onNodeWithTag("lyric_management_song_title").assertTextEquals("Ticket18 Song")
            composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("3 个版本")
            assertEquals(
                listOf(
                    "lyric_version_row_${seed.newUuid}",
                    "lyric_version_row_${seed.midUuid}",
                    "lyric_version_row_${seed.legacyUuid}",
                ),
                rowTagsInVisualOrder(),
            )
            composeRule.onNodeWithTag("lyric_version_row_${seed.legacyUuid}").assertIsSelected()
            composeRule.onNodeWithTag("lyric_version_current_${seed.legacyUuid}")
                .assertTextEquals("当前")
            composeRule.onNodeWithTag("lyric_version_current_${seed.midUuid}").assertDoesNotExist()
            composeRule.onNodeWithTag("lyric_version_meta_${seed.legacyUuid}")
                .assertTextEquals("英语 · 2 句 · 0 句有译文")
            composeRule.onNodeWithTag("lyric_version_meta_${seed.midUuid}")
                .assertTextEquals("英语 · 2 句 · 1 句有译文")
            composeRule.onNodeWithTag("lyric_version_meta_${seed.newUuid}")
                .assertTextEquals("英语 · 3 句 · 1 句有译文 · 逐词时间")

            // S4.03 current version menu: 删除版本 disabled with protection reason.
            composeRule.onNodeWithTag("lyric_version_overflow_${seed.legacyUuid}").performClick()
            waitForTag("lyric_version_menu_delete_protected_${seed.legacyUuid}")
            composeRule.onNodeWithTag("lyric_version_menu_delete_protected_${seed.legacyUuid}")
                .assertIsNotEnabled()
            composeRule.onNodeWithText("当前版本受保护，请先切换").assertIsDisplayed()
            composeRule.onNodeWithTag("lyric_version_menu_rename_${seed.legacyUuid}")
                .assertIsDisplayed()
            Espresso.pressBack()
            composeRule.waitForIdle()
            waitForNoTag("lyric_version_menu_delete_protected_${seed.legacyUuid}")

            // S4.04 rename an inactive version: blank trimmed name is disabled.
            composeRule.onNodeWithTag("lyric_version_overflow_${seed.midUuid}").performClick()
            waitForTag("lyric_version_menu_rename_${seed.midUuid}")
            composeRule.onNodeWithTag("lyric_version_menu_rename_${seed.midUuid}").performClick()
            waitForTag("lyric_version_rename_dialog")
            composeRule.onNodeWithText("重命名歌词版本").assertIsDisplayed()
            composeRule.onNodeWithTag("lyric_version_rename_input")
                .assertTextContains("中间版.lrc", substring = true)
            composeRule.onNodeWithTag("lyric_version_rename_input").performTextClearance()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsNotEnabled()
            composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("  现场校订版  ")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyric_version_rename_confirm").performClick()
            waitForNoTag("lyric_version_rename_dialog")
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                runCatching {
                    composeRule.onNodeWithTag("lyric_version_name_${seed.midUuid}")
                        .assertTextEquals("现场校订版")
                }.isSuccess
            }

            // Exactly the owned UUID changed; filename, timestamps, order and
            // active version stayed untouched.
            runBlocking {
                val renamed = lyricVersionDao.versionFor(seed.trackId, seed.midUuid)!!
                assertEquals("现场校订版", renamed.displayName)
                assertEquals("mid.lrc", renamed.fileName)
                assertEquals(1_700_000_001_000L, renamed.createdAt)
                val newVersion = lyricVersionDao.versionFor(seed.trackId, seed.newUuid)!!
                assertEquals("新版.lrc", newVersion.displayName)
                assertEquals("new.lrc", newVersion.fileName)
                assertEquals(1_700_000_002_000L, newVersion.createdAt)
                val legacy = lyricVersionDao.versionFor(seed.trackId, seed.legacyUuid)!!
                assertEquals("原有歌词", legacy.displayName)
                assertEquals(
                    seed.legacyUuid,
                    trackLyricStateDao.stateFor(seed.trackId)?.activeVersionUuid,
                )
                assertEquals(
                    listOf(seed.newUuid, seed.midUuid, seed.legacyUuid),
                    lyricVersionDao.versionsForTrack(seed.trackId).map { it.versionUuid },
                )
            }
            composeRule.onNodeWithTag("lyric_version_row_${seed.legacyUuid}").assertIsSelected()
            assertEquals(
                listOf(
                    "lyric_version_row_${seed.newUuid}",
                    "lyric_version_row_${seed.midUuid}",
                    "lyric_version_row_${seed.legacyUuid}",
                ),
                rowTagsInVisualOrder(),
            )

            // System Back returns to Song details, then to the library.
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
            composeRule.waitForIdle()
            waitForNoTag("lyric_management_screen")
            waitForTag("track_detail_song_title")
            composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Ticket18 Song")
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
            composeRule.waitForIdle()
            waitForNoTag("track_detail_song_title")
            waitForTag("open_track_${seed.trackId}")

            // Library overflow links to the same management destination.
            composeRule.onNodeWithTag("library_overflow_${seed.trackId}")
                .performScrollTo()
                .performClick()
            waitForTag("library_menu_lyric_management_${seed.trackId}")
            composeRule.onNodeWithTag("library_menu_lyric_management_${seed.trackId}")
                .assertTextEquals("歌词管理")
                .performClick()
            waitForTag("lyric_management_screen")
            waitForTag("lyric_version_row_${seed.midUuid}")
            composeRule.onNodeWithTag("lyric_version_name_${seed.midUuid}")
                .assertTextEquals("现场校订版")
            composeRule.onNodeWithTag("lyric_version_overflow_${seed.midUuid}").assertIsDisplayed()
            composeRule.onNodeWithTag("lyric_version_row_${seed.legacyUuid}").assertIsSelected()

            composeRule.onNodeWithTag("lyric_management_back").performClick()
            composeRule.waitForIdle()
            waitForNoTag("lyric_management_screen")
            waitForTag("open_track_${seed.trackId}")
        } finally {
            runCatching {
                runBlocking {
                    val createdLexemeIds = lexemeDao.observeTrackLexemes(seed.trackId)
                        .first()
                        .map { it.lexemeId }
                        .distinct()
                    database.openHelper.writableDatabase.execSQL(
                        "DELETE FROM tracks WHERE id = ?",
                        arrayOf(seed.trackId),
                    )
                    createdLexemeIds.forEach { lexemeId ->
                        database.openHelper.writableDatabase.execSQL(
                            "DELETE FROM lexemes WHERE id = ? AND NOT EXISTS " +
                                "(SELECT 1 FROM occurrences WHERE lexemeId = ?)",
                            arrayOf(lexemeId, lexemeId),
                        )
                    }
                }
            }
            composeRule.waitForIdle()
        }
    }
}
