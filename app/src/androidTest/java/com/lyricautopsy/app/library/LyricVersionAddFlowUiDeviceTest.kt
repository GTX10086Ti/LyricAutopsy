package com.lyricautopsy.app.library

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.ControlledResultRegistry
import com.lyricautopsy.app.audioimport.FakeLrcEnvironment
import com.lyricautopsy.app.audioimport.FakePickerRouteResolver
import com.lyricautopsy.app.audioimport.READ_ONLY_GRANT
import com.lyricautopsy.app.audioimport.RegistryOwner
import com.lyricautopsy.app.audioimport.assertMinTouchTarget
import com.lyricautopsy.app.audioimport.lrcSelection
import com.lyricautopsy.app.audioimport.waitForTag
import com.lyricautopsy.app.audioimport.waitUntilGone
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SPACES
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.fileimport.ImportRoutePreferences
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.lyricimport.InMemoryLyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LyricImportPreferences
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import java.util.UUID
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 20 · S2.07, S2.12–13, S4.07, S4.09–10, S6.05–06 · Stories 31–32, 35,
 * 38, 52 · Database §§4–7, 8.
 *
 * 歌词管理 → 导入歌词 over a real Room v14 database: skips audio selection,
 * reuses the current file-wide rule, preview and language confirmation, ends
 * with 保存并启用, offers a verified exact match for reuse only after the
 * learner's choice, and demonstrates cancellation, repeated submission, stale
 * targets and rollback after an injected failure with no orphan rows,
 * preference change, or activation.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionAddFlowUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var registry: ControlledResultRegistry
    private lateinit var ruleStore: InMemoryLyricImportPreferencesStore
    private lateinit var routeStore: InMemoryImportRoutePreferencesStore
    private lateinit var activated: MutableList<Pair<Long, String>>
    private var trackId = 0L
    private val external = "ticket20-song-${UUID.randomUUID()}"
    private val addedSource = "[00:01.00]Hello there\t好\n[00:03.00]World\n"
    private val realSource: RoomLyricVersionManagementSource
        get() = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
            database,
        )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        registry = ControlledResultRegistry()
        ruleStore = InMemoryLyricImportPreferencesStore()
        routeStore = InMemoryImportRoutePreferencesStore()
        activated = mutableListOf()
        trackId = seedSong()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun legacyLine() = LyricLineEntity(
        trackId = 0L,
        versionUuid = "",
        lineOrder = 1,
        rawStartTimeMs = 500L,
        rawEndTimeMs = 1_500L,
        rawLineNumber = 1,
        rawText = "[00:00.50]Legacy original",
        startTimeMs = 500L,
        endTimeMs = 1_500L,
        timingSource = LyricTimingSource.RAW.storageKey,
        normalizedText = "Legacy original",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun seedSong(): Long = runBlocking {
        val id = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = external,
                title = "晚风",
                artist = "Lin Yue",
                durationMs = 40_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "ticket20-fp-$external",
                createdAt = 1_700_000_000_000L,
            ),
        )
        database.trackDao().insertLyricLinesForVersion(id, external, listOf(legacyLine()))
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = id,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://fixture/missing-audio.flac",
                healthState = MediaHealthState.ERROR.storageKey,
                permissionState = "ERROR",
                permissionDetail = "录音不可用",
                createdAt = 1_700_000_000_000L,
                recordingRevision = 4,
            ),
        )
        id
    }

    private fun lrcEnv(
        sourceBySuffix: Map<String, String>,
        nameBySuffix: Map<String, String>,
    ): LrcImportEnvironment = FakeLrcEnvironment(
        textByUri = { uri ->
            sourceBySuffix.entries.firstOrNull { uri.endsWith(it.key) }?.value ?: addedSource
        },
        nameByUri = { uri ->
            nameBySuffix.entries.firstOrNull { uri.endsWith(it.key) }?.value ?: "fixture.lrc"
        },
    )

    private fun defaultEnv(
        addedName: String = "新增歌词.lrc",
        added: String = addedSource,
    ): LrcImportEnvironment = lrcEnv(
        sourceBySuffix = mapOf("/added" to added),
        nameBySuffix = mapOf("/added" to addedName),
    )

    private fun reviewedFor(
        source: String = addedSource,
        fileName: String? = "已有版本.lrc",
        rule: String = LYRIC_SPLIT_RULE_TAB,
        language: String? = "en",
        mixed: Boolean = false,
    ): ReviewedLyrics = ReviewedLyricsBuilder.build(
        sourceText = source,
        audioFileName = "",
        lyricsFileName = fileName,
        primaryLanguage = language,
        isMixedLanguage = mixed,
        splitRule = rule,
    )

    private fun render(
        source: LyricVersionManagementSource = realSource,
        lrcEnvironment: LrcImportEnvironment = defaultEnv(),
        onBack: () -> Unit = {},
        pickerRouteResolver: FakePickerRouteResolver = FakePickerRouteResolver(lrcHandlerLabel = "MT 管理器"),
        lrcRegistryProvider: (() -> ActivityResultRegistry?)? = null,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides RegistryOwner(registry),
            ) {
                LyricAutopsyTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        LyricVersionManagementScreen(
                            source = source,
                            trackId = trackId,
                            trackTitle = "晚风",
                            onBack = onBack,
                            modifier = Modifier.fillMaxSize(),
                            lrcImportInteractor = LrcImportInteractor(lrcEnvironment),
                            importRoutePreferencesStore = routeStore,
                            lyricImportPreferencesStore = ruleStore,
                            pickerRouteResolver = pickerRouteResolver,
                            lrcRegistryProvider = lrcRegistryProvider,
                            onVersionActivated = { t, v -> activated += t to v },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun enterAddFlow() {
        composeRule.waitForTag("lyric_version_row_$external")
        composeRule.onNodeWithTag("add_lyrics_version").assertIsDisplayed().performClick()
        composeRule.waitForTag("add_lyrics_flow")
        composeRule.waitForTag("add_lyrics_heading")
    }

    private fun pickLrcAndWaitForReview(uri: String = "content://fixture/lrc/added") {
        registry.lrcResults.addLast(lrcSelection(uri, READ_ONLY_GRANT))
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("lrc_preview_summary").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun seedReviewedVersion(
        reviewed: ReviewedLyrics = reviewedFor(),
    ): String = runBlocking {
        val outcome = realSource.addVersion(trackId, external, reviewed)
        (outcome as LyricVersionAddOutcome.Added).versionUuid
    }

    private fun versionCount(): Int = runBlocking { database.lyricVersionDao().countForTrack(trackId) }

    private fun captureTicket21(label: String) {
        val directory = File(context.getExternalFilesDir(null), "ticket21").apply { mkdirs() }
        FileOutputStream(File(directory, "$label.png")).use { stream ->
            composeRule.onRoot().captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    private fun activeVersionUuid(): String? =
        runBlocking { database.trackLyricStateDao().activeVersionUuid(trackId) }

    @Test
    fun entryFromManagementSkipsAudioUsesCurrentRulePreviewAndLanguageAndSavesAndActivates() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_SPACES),
        )
        routeStore = InMemoryImportRoutePreferencesStore(
            ImportRoutePreferences(lyrics = PickerRoute.OTHER_APP),
        )
        val songBefore = runBlocking { database.trackDao().findByExternalUuid(external)!! }
        val mediaBefore = runBlocking { database.trackDao().mediaSourcesForTrack(trackId) }
        var backCalls = 0
        render(onBack = { backCalls += 1 })

        enterAddFlow()
        composeRule.onNodeWithTag("add_lyrics_toolbar_title").assertTextEquals("导入歌词")
        composeRule.onNodeWithTag("add_lyrics_heading").assertTextEquals("为 晚风 添加歌词")
        composeRule.onNodeWithTag("add_lyrics_hint").assertTextEquals("保留当前版本，保存后启用新版本。")
        composeRule.onNodeWithTag("picker_source_hint").assertTextEquals("通过其他应用打开")
        // No audio selection exists anywhere in the add-lyrics flow.
        composeRule.onAllNodesWithText("选择音频", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithTag("audio_selected_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("change_audio").assertCountEquals(0)
        composeRule.assertMinTouchTarget("add_lyrics_back")
        composeRule.assertMinTouchTarget("select_lrc_lyrics")
        composeRule.assertMinTouchTarget("select_lrc_route")

        // Route arrow opens the source sheet; Back closes only the sheet and
        // returns focus to the arrow.
        composeRule.onNodeWithTag("select_lrc_route").performClick()
        composeRule.waitForTag("route_sheet_title")
        composeRule.waitForTag("route_sheet_close")
        composeRule.onNodeWithTag("route_option_other_app").assertIsDisplayed()
        composeRule.onNodeWithTag("route_sheet_close").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("select_lrc_route")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true
                }
        }
        composeRule.onNodeWithTag("select_lrc_route").assertIsFocused()
        composeRule.onNodeWithTag("route_sheet_title").assertDoesNotExist()
        // Reopen and choose 系统选择器: the picker launches and the accepted
        // selection updates the remembered lyric route.
        composeRule.onNodeWithTag("select_lrc_route").performClick()
        composeRule.waitForTag("route_sheet_title")
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/added", READ_ONLY_GRANT))
        composeRule.onNodeWithTag("route_option_system").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("lrc_preview_summary").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            routeStore.preferences.value.lyrics == PickerRoute.SYSTEM
        }
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.lyrics)

        // Review reuses the same preview, counts and current file-wide rule.
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增歌词.lrc")
        composeRule.onNodeWithTag("add_lyrics_song_summary")
            .assertTextEquals("歌曲 · 晚风　保存后启用")
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("连续空格")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        composeRule.onNodeWithTag("change_lyrics").assertIsDisplayed()
        composeRule.onAllNodesWithText("选择音频", substring = true).assertCountEquals(0)
        assertFalse(ruleStore.preferences.value.splitRule == LYRIC_SPLIT_RULE_TAB)

        // Language was suggested from the original script and must be confirmed.
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("confirm_language").assertTextContains("确认语言 · 英语", substring = true)
        composeRule.onNodeWithTag("source_language_row").assertTextContains("英语", substring = true)
        // Dismissing the language sheet without changes keeps the suggestion
        // and returns focus to the row that opened it.
        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet")
        composeRule.waitForTag("language_sheet_close")
        composeRule.onNodeWithTag("language_sheet_close").performClick()
        composeRule.waitUntilGone("language_sheet")
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("source_language_row")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true
                }
        }
        composeRule.onNodeWithTag("source_language_row").assertIsFocused()
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("save_add_version").assertTextEquals("保存并启用")

        // Changing rule rebuilds preview and invalidates language confirmation.
        composeRule.onNodeWithTag("split_rule_TAB").performClick()
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("制表符")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 1 句有译文")
        composeRule.onNodeWithText("Hello there").assertIsDisplayed()
        composeRule.onNodeWithText("好").assertIsDisplayed()
        composeRule.onAllNodesWithTag("save_add_version").assertCountEquals(0)

        // Custom rule without a separator shows 填写分隔符 and blocks saving.
        composeRule.onNodeWithTag("split_rule_CUSTOM").performClick()
        composeRule.waitForTag("focus_separator")
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("自定义分隔符")
        composeRule.onNodeWithTag("fill_separator").assertIsDisplayed()
        composeRule.onNodeWithTag("custom_separator_input").performTextInput("|")
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")

        // Back to the tab rule, reconfirm language and save with 保存并启用.
        composeRule.onNodeWithTag("split_rule_TAB").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("confirm_language").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 1 句有译文")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("save_add_version").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("已启用「新增歌词.lrc」", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntilGone("add_lyrics_flow")
        composeRule.waitForTag("lyric_management_version_count")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("2 个版本")

        val newVersion = runBlocking {
            database.lyricVersionDao().versionsForTrack(trackId)
                .single { it.versionUuid != external }
        }
        composeRule.waitForTag("lyric_version_row_${newVersion.versionUuid}")
        composeRule.onNodeWithTag("lyric_version_row_${newVersion.versionUuid}")
            .assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_current_${newVersion.versionUuid}")
            .assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_version_row_$external").assertIsNotSelected()
        composeRule.onNodeWithTag("lyric_version_current_$external").assertDoesNotExist()

        // Committed once, with exact source, owned lines, guard activation and
        // remembered rule; Song identity, recording and preference untouched.
        runBlocking {
            assertEquals(2, database.lyricVersionDao().countForTrack(trackId))
            val stored = database.lyricVersionDao().versionFor(trackId, newVersion.versionUuid)!!
            assertEquals("新增歌词.lrc", stored.displayName)
            assertEquals(LYRIC_SPLIT_RULE_TAB, stored.splitRule)
            assertNull(stored.separator)
            assertEquals("en", stored.primaryLanguage)
            assertEquals(addedSource, database.lyricVersionSourceDao().sourceFor(newVersion.versionUuid))
            val lines = database.lexemeDao().lyricLinesForVersion(trackId, newVersion.versionUuid)
            assertEquals(2, lines.size)
            assertEquals("Hello there", lines.first().normalizedText)
            assertEquals("好", lines.first().translationText)
            assertEquals(1, lines.first().translationRow)
            assertEquals(newVersion.versionUuid, activeVersionUuid())
            assertTrue(database.trackLyricStateDao().stateFor(trackId)!!.showTranslations)
            val songAfter = database.trackDao().findByExternalUuid(external)!!
            assertEquals(songBefore, songAfter)
            assertEquals(mediaBefore, database.trackDao().mediaSourcesForTrack(trackId))
            assertEquals(
                1L,
                database.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM media_sources WHERE trackId = $trackId",
                ).use { it.moveToFirst(); it.getLong(0) },
            )
        }
        assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)
        assertNull(ruleStore.preferences.value.separator)
        assertEquals(listOf(trackId to newVersion.versionUuid), activated)
        assertEquals(0, backCalls)
    }

    @Test
    fun exactMatchOffersStoredVersionAndActivatesOnlyAfterChoice() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_TAB),
        )
        val existingUuid = seedReviewedVersion()
        runBlocking {
            assertEquals(
                LyricVersionSwitchOutcome.Switched(external, "原有歌词"),
                realSource.switchVersion(trackId, existingUuid, external),
            )
        }
        assertEquals(external, activeVersionUuid())
        render(lrcEnvironment = defaultEnv(addedName = "再次选择.lrc"))

        enterAddFlow()
        pickLrcAndWaitForReview()
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("save_add_version").performClick()

        composeRule.waitForTag("lyric_reuse_offer_dialog")
        composeRule.onNodeWithTag("lyric_reuse_offer_title").assertTextEquals("已有相同歌词")
        composeRule.onNodeWithTag("lyric_reuse_offer_message")
            .assertTextEquals("原文、译文和拆分结果与「已有版本.lrc」一致。")
        composeRule.onNodeWithTag("lyric_reuse_confirm").assertTextEquals("使用已有版本")
        composeRule.onNodeWithTag("lyric_reuse_cancel").assertTextEquals("取消")
        // Offered, not activated: no write and the predecessor stays active.
        assertEquals(external, activeVersionUuid())
        assertEquals(2, versionCount())
        assertTrue(activated.isEmpty())
        assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)

        // Declining the offer dismisses the dialog and keeps the review with no writes.
        composeRule.onNodeWithTag("lyric_reuse_cancel").performClick()
        composeRule.waitUntilGone("lyric_reuse_offer_dialog")
        composeRule.onNodeWithTag("save_add_version").assertIsDisplayed()
        assertEquals(external, activeVersionUuid())
        assertEquals(2, versionCount())
        assertTrue(activated.isEmpty())

        // Saving again offers again; system Back closes only the dialog.
        composeRule.onNodeWithTag("save_add_version").performClick()
        composeRule.waitForTag("lyric_reuse_offer_dialog")
        Espresso.pressBack()
        composeRule.waitUntilGone("lyric_reuse_offer_dialog")
        composeRule.onNodeWithTag("add_lyrics_flow").assertIsDisplayed()
        composeRule.onNodeWithTag("save_add_version").assertIsDisplayed()
        assertEquals(external, activeVersionUuid())
        assertEquals(2, versionCount())

        // Choosing 使用已有版本 activates the stored version through the guarded
        // switch, returns to management and never creates a duplicate version.
        composeRule.onNodeWithTag("save_add_version").performClick()
        composeRule.waitForTag("lyric_reuse_offer_dialog")
        composeRule.onNodeWithTag("lyric_reuse_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("已启用「已有版本.lrc」", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntilGone("add_lyrics_flow")
        composeRule.waitForTag("lyric_version_row_$existingUuid")
        composeRule.onNodeWithTag("lyric_version_current_$existingUuid").assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("2 个版本")
        assertEquals(existingUuid, activeVersionUuid())
        assertEquals(2, versionCount())
        assertEquals(listOf(trackId to existingUuid), activated)
        assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)
    }

    @Test
    fun reparseInactiveVersionPreviewsSavedSourceAndOffersReuseWithoutDuplicate() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_SPACES, separator = "  "),
        )
        val storedUuid = seedReviewedVersion()
        runBlocking {
            assertEquals(
                LyricVersionSwitchOutcome.Switched(external, "原有歌词"),
                realSource.switchVersion(trackId, storedUuid, external),
            )
        }
        render()
        // Management first loads the selected version asynchronously. Wait for
        // the user-visible selection marker before targeting its overflow menu.
        composeRule.waitForTag("lyric_version_current_$external")
        composeRule.onNodeWithTag("lyric_version_current_$external").assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_version_overflow_$storedUuid").performClick()
        composeRule.waitForTag("lyric_version_menu_reparse_$storedUuid")
        composeRule.onNodeWithTag("lyric_version_menu_reparse_$storedUuid").performClick()
        composeRule.waitForTag("add_lyrics_flow")
        composeRule.onNodeWithTag("add_lyrics_toolbar_title").assertTextEquals("重新解析")
        composeRule.waitForTag("check_lrc_name")
        captureTicket21("S4-05-reparse-preview")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("已有版本.lrc")
        composeRule.onNodeWithTag("save_add_version").performClick()
        composeRule.waitForTag("lyric_reuse_offer_dialog")
        assertEquals(2, versionCount())
        assertEquals(external, activeVersionUuid())
        composeRule.onNodeWithTag("lyric_reuse_confirm").performClick()
        composeRule.waitUntilGone("add_lyrics_flow")
        assertEquals(storedUuid, activeVersionUuid())
        assertEquals(2, versionCount())
    }

    @Test
    fun legacyVersionWithoutSourceRequiresSelectingLrcAgain() {
        render()
        // The legacy Song's version is active, but the Room-backed screen may
        // still be loading when render() returns. Synchronize on its selected
        // state before opening that version's menu.
        composeRule.waitForTag("lyric_version_current_$external")
        composeRule.onNodeWithTag("lyric_version_current_$external").assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_version_overflow_$external").performClick()
        composeRule.waitForTag("lyric_version_menu_reparse_$external")
        composeRule.onNodeWithTag("lyric_version_menu_reparse_$external").performClick()
        composeRule.waitForTag("add_lyrics_flow")
        composeRule.onNodeWithTag("add_lyrics_toolbar_title").assertTextEquals("重新解析")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsDisplayed()
        captureTicket21("S4-06-legacy-reselect-lrc")
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/legacy-reparse", READ_ONLY_GRANT))
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        assertEquals(1, versionCount())
        assertEquals(external, activeVersionUuid())
    }

    @Test
    fun staleTargetAndInjectedFailureWriteNothingKeepPreferencesAndRetryCommits() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_TAB),
        )
        var backCount = 0
        render(onBack = { backCount += 1 })
        val mediaBefore = runBlocking { database.trackDao().mediaSourcesForTrack(trackId) }

        // --- Stale expected selection -------------------------------------
        enterAddFlow()
        // Another writer changes the active version while the flow is open.
        val otherUuid = runBlocking {
            val outcome = realSource.addVersion(
                trackId,
                external,
                reviewedFor(
                    source = "[00:01.00]Other\t另一个\n[00:04.00]End\n",
                    fileName = "另一版.lrc",
                    rule = LYRIC_SPLIT_RULE_TAB,
                ),
            )
            (outcome as LyricVersionAddOutcome.Added).versionUuid
        }
        assertEquals(otherUuid, activeVersionUuid())
        val versionsBeforeStale = runBlocking { database.lyricVersionDao().versionsForTrack(trackId) }
        val linesBeforeStale = runBlocking {
            versionsBeforeStale.associate { it.versionUuid to database.lexemeDao().lyricLinesForVersion(trackId, it.versionUuid) }
        }

        pickLrcAndWaitForReview()
        // Change the rule so the remembered preference would change if saved.
        composeRule.onNodeWithTag("split_rule_SPACES").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("confirm_language").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("save_add_version").performClick()

        composeRule.waitForTag("retry_add_version")
        composeRule.onNodeWithTag("import_error_message")
            .assertTextEquals(LYRIC_VERSION_ADD_STALE_ERROR)
        composeRule.waitUntilGone("add_lyrics_busy_progress")
        // No orphan rows, no activation change, no rule preference change, no
        // extraction trigger and no playback-facing state change.
        val versionsAfterStale = runBlocking { database.lyricVersionDao().versionsForTrack(trackId) }
        assertEquals(versionsBeforeStale, versionsAfterStale)
        assertEquals(otherUuid, activeVersionUuid())
        assertEquals(
            linesBeforeStale,
            versionsAfterStale.associate { it.versionUuid to runBlocking { database.lexemeDao().lyricLinesForVersion(trackId, it.versionUuid) } },
        )
        assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)
        assertTrue(activated.isEmpty())
        assertEquals(mediaBefore, runBlocking { database.trackDao().mediaSourcesForTrack(trackId) })

        // Retrying the same stale request is rejected again with no write.
        composeRule.onNodeWithTag("retry_add_version").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(LYRIC_VERSION_ADD_STALE_ERROR).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(versionsBeforeStale, runBlocking { database.lyricVersionDao().versionsForTrack(trackId) })
        assertTrue(activated.isEmpty())

        // Back returns to management with the externally activated version current.
        composeRule.onNodeWithTag("add_lyrics_back").performClick()
        composeRule.waitUntilGone("add_lyrics_flow")
        composeRule.waitForTag("lyric_version_row_$otherUuid")
        composeRule.onNodeWithTag("lyric_version_current_$otherUuid").assertTextEquals("当前")

        // --- Injected failure after inserting lines, then retry ------------
        // Re-enter so the expected active selection is the current otherUuid.
        enterAddFlow()
        pickLrcAndWaitForReview(uri = "content://fixture/lrc/added")
        composeRule.onNodeWithTag("split_rule_TAB").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("confirm_language").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        val versionsBeforeFailure = runBlocking { database.lyricVersionDao().versionsForTrack(trackId) }
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER inject_ui_add_fail BEFORE UPDATE ON track_lyric_state " +
                "BEGIN SELECT RAISE(ABORT, 'injected ui activation failure'); END",
        )
        try {
            composeRule.onNodeWithTag("save_add_version").performClick()
            composeRule.waitForTag("retry_add_version")
            composeRule.onNodeWithTag("import_error_message")
                .assertTextContains("保存失败", substring = true)
            composeRule.onNodeWithTag("import_error_message")
                .assertTextContains("injected ui activation failure", substring = true)
            composeRule.waitUntilGone("add_lyrics_busy_progress")
            assertEquals(versionsBeforeFailure, runBlocking { database.lyricVersionDao().versionsForTrack(trackId) })
            assertEquals(otherUuid, activeVersionUuid())
            assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)
            assertTrue(activated.isEmpty())
            assertEquals(
                0L,
                runBlocking {
                    database.openHelper.readableDatabase.query(
                        "SELECT COUNT(*) FROM lyric_version_sources WHERE versionUuid NOT IN " +
                            "('$external', '$otherUuid')",
                    ).use { it.moveToFirst(); it.getLong(0) }
                },
            )
            assertEquals(mediaBefore, runBlocking { database.trackDao().mediaSourcesForTrack(trackId) })
        } finally {
            runCatching {
                database.openHelper.writableDatabase.execSQL("DROP TRIGGER inject_ui_add_fail")
            }
        }

        // Same request retried after the failure commits exactly one version
        // and only now remembers the saved rule and triggers extraction.
        composeRule.onNodeWithTag("retry_add_version").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("已启用「新增歌词.lrc」", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntilGone("add_lyrics_flow")
        composeRule.waitForTag("lyric_management_version_count")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("3 个版本")
        val afterRetry = runBlocking { database.lyricVersionDao().versionsForTrack(trackId) }
        assertEquals(3, afterRetry.size)
        val newVersion = afterRetry.single { it.displayName == "新增歌词.lrc" }
        assertNotEquals(otherUuid, newVersion.versionUuid)
        assertEquals(newVersion.versionUuid, activeVersionUuid())
        assertEquals(LYRIC_SPLIT_RULE_TAB, ruleStore.preferences.value.splitRule)
        assertEquals(listOf(trackId to newVersion.versionUuid), activated)
        runBlocking {
            assertEquals(addedSource, database.lyricVersionSourceDao().sourceFor(newVersion.versionUuid))
            assertEquals(2, database.lexemeDao().lyricLinesForVersion(trackId, newVersion.versionUuid).size)
            assertEquals(
                1L,
                database.openHelper.readableDatabase.query(
                    "SELECT COUNT(*) FROM media_sources WHERE trackId = $trackId",
                ).use { it.moveToFirst(); it.getLong(0) },
            )
        }
        assertEquals(0, backCount)
    }

    @Test
    fun repeatedSubmissionWhileSavingCallsRepositoryOnceAndCreatesOneVersion() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_TAB),
        )
        val gated = GatedAddSource(realSource)
        render(source = gated)
        enterAddFlow()
        pickLrcAndWaitForReview()
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")

        val gate = CompletableDeferred<Unit>()
        gated.gate = gate
        composeRule.onNodeWithTag("save_add_version").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { gated.addCalls == 1 }
        composeRule.waitForTag("add_lyrics_busy_progress")
        // A second tap while the write is in flight starts nothing.
        composeRule.onNodeWithTag("save_add_version").performTouchInput { click() }
        composeRule.waitForIdle()
        assertEquals(1, gated.addCalls)

        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("已启用「新增歌词.lrc」", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntilGone("add_lyrics_flow")
        assertEquals(1, gated.addCalls)
        assertEquals(2, versionCount())
        val newVersion = runBlocking {
            database.lyricVersionDao().versionsForTrack(trackId).single { it.versionUuid != external }
        }
        assertEquals(newVersion.versionUuid, activeVersionUuid())
        assertEquals(listOf(trackId to newVersion.versionUuid), activated)
    }

    @Test
    fun missingRegistryDuringLyricsReplacementPreservesPreviewAndRetries() {
        var registryAvailable = true
        render(lrcRegistryProvider = { if (registryAvailable) registry else null })
        enterAddFlow()
        pickLrcAndWaitForReview()
        val routeBefore = routeStore.preferences.value.lyrics
        registryAvailable = false
        composeRule.onNodeWithTag("change_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增歌词.lrc")
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)
        registryAvailable = true
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/added"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("confirm_language")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增歌词.lrc")
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)
    }

    @Test
    fun missingOtherAppFallsBackAndCancelledLateLyricsResultIsIgnored() {
        routeStore = InMemoryImportRoutePreferencesStore(
            ImportRoutePreferences(lyrics = PickerRoute.OTHER_APP),
        )
        render(pickerRouteResolver = FakePickerRouteResolver())
        enterAddFlow()
        val routeBefore = routeStore.preferences.value.lyrics
        registry.lrcResults.addLast(null)
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.onNodeWithTag("picker_route_notice").assertIsDisplayed()
        assertEquals(1, registry.lrcSystemLaunchCount)
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.audio)
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)
        registry.deliverLateLrc(lrcSelection("content://fixture/lrc/late"))
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("check_lrc_name").assertCountEquals(0)
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)
    }

    @Test
    fun lrcPickerLaunchExceptionClearsBusyAndRetryWorks() {
        registry.throwOnLrcLaunch = true
        render()
        enterAddFlow()
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsEnabled()
        registry.throwOnLrcLaunch = false
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/added"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("confirm_language")
    }

    @Test
    fun cancelledPickerReplacementAndBackExitWriteNothing() {
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_SPACES),
        )
        render()
        val versionsBefore = runBlocking { database.lyricVersionDao().versionsForTrack(trackId) }
        val songBefore = runBlocking { database.trackDao().findByExternalUuid(external)!! }
        val routeBefore = routeStore.preferences.value.lyrics

        enterAddFlow()
        // Cancel the picker: stays on the picker page with no error/draft.
        registry.lrcResults.addLast(null)
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("add_lyrics_heading").assertIsDisplayed()
        composeRule.onAllNodesWithTag("import_error_notice").assertCountEquals(0)
        composeRule.onAllNodesWithTag("check_lrc_name").assertCountEquals(0)
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)
        assertEquals(versionsBefore, runBlocking { database.lyricVersionDao().versionsForTrack(trackId) })

        // A failed LRC read shows a file-specific retry and keeps the route pref.
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/unreadable"))
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("import_error_message")
            .assertTextContains("无法读取该 LRC 文件", substring = true)
        composeRule.onNodeWithTag("add_lyrics_heading").assertIsDisplayed()
        assertEquals(routeBefore, routeStore.preferences.value.lyrics)

        // Pick a valid LRC, then cancel 换歌词: the accepted preview is kept.
        pickLrcAndWaitForReview()
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增歌词.lrc")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        composeRule.onNodeWithTag("change_lyrics").performClick()
        composeRule.waitForIdle()
        registry.deliverPendingLrc(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增歌词.lrc")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        assertEquals(versionsBefore, runBlocking { database.lyricVersionDao().versionsForTrack(trackId) })

        // Back exits the add flow without saving: no version, no preference
        // change, no Song/recording change, no extraction trigger.
        composeRule.onNodeWithTag("add_lyrics_back").performClick()
        composeRule.waitUntilGone("add_lyrics_flow")
        composeRule.waitForTag("lyric_version_row_$external")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("1 个版本")
        assertEquals(versionsBefore, runBlocking { database.lyricVersionDao().versionsForTrack(trackId) })
        assertEquals(external, activeVersionUuid())
        assertEquals(songBefore, runBlocking { database.trackDao().findByExternalUuid(external)!! })
        assertEquals(LYRIC_SPLIT_RULE_SPACES, ruleStore.preferences.value.splitRule)
        assertTrue(activated.isEmpty())
        composeRule.onNodeWithTag("lyric_version_row_$external").assertIsSelected()
    }

    /** Delegates every operation while allowing a deterministic in-flight save. */
    private class GatedAddSource(
        private val delegate: LyricVersionManagementSource,
    ) : LyricVersionManagementSource by delegate {
        var addCalls = 0
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun addVersion(
            trackId: Long,
            expectedActiveVersionUuid: String,
            reviewed: ReviewedLyrics,
        ): LyricVersionAddOutcome {
            addCalls += 1
            gate?.await()
            return delegate.addVersion(trackId, expectedActiveVersionUuid, reviewed)
        }
    }
}
