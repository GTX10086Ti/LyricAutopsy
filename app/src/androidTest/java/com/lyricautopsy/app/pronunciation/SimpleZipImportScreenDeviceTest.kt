package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 14 · 导入预览 (Storyboard A 9) for a simple ZIP: the language is asked
 * before parsing, each named voice is listed, rejected names appear one by one
 * and confirmation waits for the acknowledgement. A repeat of the same inventory
 * reports no change.
 */
@RunWith(AndroidJUnit4::class)
class SimpleZipImportScreenDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PronunciationPackRepository

    private class TestPicker : PronunciationPackPicker {
        var uri: String? = null
        override fun pick(onResult: (PronunciationPackSelection?) -> Unit) {
            onResult(uri?.let { PronunciationPackSelection(it, hasReadGrant = true) })
        }
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rootDir = File(context.filesDir, "simple-ui14-$token")
        workRoot = File(context.cacheDir, "simple-ui14-work-$token")
        sourceDir = File(context.cacheDir, "simple-ui14-src-$token")
        rootDir.mkdirs()
        workRoot.mkdirs()
        sourceDir.mkdirs()
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        repository = PronunciationPackRepository(database, environment)
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
        sourceDir.deleteRecursively()
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun render(picker: TestPicker) {
        composeRule.setContent {
            LyricAutopsyTheme {
                PronunciationPackImportScreen(
                    repository = repository,
                    environment = environment,
                    onBack = {},
                    picker = picker,
                )
            }
        }
        waitForTag("pack_import_title")
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun simpleZip(name: String, entries: List<Pair<String, ByteArray>>): File =
        PronunciationPackFixtures.rawZip(File(sourceDir, name), entries)

    private fun voiceEntries(): List<Pair<String, ByteArray>> = listOf(
        "残る【のこる】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
        "残る【のこる】@男声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
        "beautiful.mp3" to PronunciationPackFixtures.wavBytes(durationMs = 300, frequency = 660.0),
    )

    private fun pick(picker: TestPicker, file: File) {
        picker.uri = Uri.fromFile(file).toString()
        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
    }

    @Test
    fun asksForLanguageThenListsEachParsedVoice() {
        val zip = simpleZip("个人收藏.zip", voiceEntries())
        val picker = TestPicker()
        render(picker)
        pick(picker, zip)

        waitForTag("pack_simple_language_prompt")
        composeRule.onNodeWithTag("pack_simple_language_subtitle")
            .assertTextContains("3 个文件", substring = true)
        composeRule.onNodeWithTag("pack_simple_language_note")
            .performScrollTo()
            .assertTextContains("没有权威的包 ID", substring = true)
        assertEquals(0, count("pronunciation_packs"))

        composeRule.onNodeWithTag("pack_simple_language_ja").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("简单 ZIP", substring = true)
        composeRule.onNodeWithTag("pack_preview_simple_note")
            .assertTextContains("无权威包 ID", substring = true)
        composeRule.onNodeWithTag("pack_simple_voices_title")
            .performScrollTo()
            .assertTextContains("2 组语音", substring = true)
            .assertTextContains("3 条录音", substring = true)
        composeRule.onNodeWithTag("pack_simple_missing_readings")
            .assertTextContains("未标注读音 1 条", substring = true)
        composeRule.onNodeWithTag("pack_simple_voice_0").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_simple_voice_2").assertIsDisplayed()
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 3 条", substring = true)

        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_pack")
            .assertTextContains("简单 ZIP", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 3 条", substring = true)
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(3, count("pronunciation_recordings"))
        assertEquals(0, count("pronunciation_links"))
    }

    @Test
    fun rejectedNamesAreListedIndividuallyAndConfirmationWaitsForAcknowledgement() {
        val zip = simpleZip(
            "混合.zip",
            listOf(
                "残る【のこる】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
                "残る【のこる.mp3" to PronunciationPackFixtures.wavBytes(),
                "明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
                "明日【あした】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 400),
                "生【なま】@男声.mp3" to "this is not audio".toByteArray(),
            ),
        )
        val picker = TestPicker()
        render(picker)
        pick(picker, zip)

        waitForTag("pack_simple_language_prompt")
        composeRule.onNodeWithTag("pack_simple_language_ja").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 1 条", substring = true)
        composeRule.onNodeWithTag("pack_preview_rejected_count")
            .assertTextContains("错误 4 项", substring = true)
        composeRule.onNodeWithTag("pack_errors_title")
            .performScrollTo()
            .assertTextContains("4 个文件无法导入", substring = true)
        composeRule.onNodeWithTag("pack_errors_summary")
            .assertTextContains("名称歧义 2 个", substring = true)
            .assertTextContains("命名错误 1 个", substring = true)
            .assertTextContains("无法解码 1 个", substring = true)
        composeRule.onNodeWithTag("pack_error_reason_0").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_import_ack_required")
            .performScrollTo()
            .assertTextContains("请先确认跳过错误文件", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsNotEnabled()

        composeRule.onNodeWithTag("pack_import_acknowledge")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_skipped")
            .assertTextContains("已跳过错误文件 4 个", substring = true)
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(1, count("pronunciation_recordings"))
    }

    @Test
    fun repeatImportOfTheSameInventoryReportsNoChange() {
        val first = simpleZip("第一份.zip", voiceEntries())
        val firstPreview = runBlocking {
            (repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE)
                as PronunciationPackInspectionOutcome.Preview).preview
        }
        runBlocking { repository.install(firstPreview, acknowledged = false) }
        val packsBefore = count("pronunciation_packs")
        val recordingsBefore = count("pronunciation_recordings")

        val rebuilt = simpleZip("第二份.zip", voiceEntries().reversed())
        val picker = TestPicker()
        render(picker)
        pick(picker, rebuilt)

        waitForTag("pack_simple_language_prompt")
        composeRule.onNodeWithTag("pack_simple_language_ja").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("内容一致，无需更改", substring = true)
        composeRule.onNodeWithTag("pack_preview_changes")
            .performScrollTo()
            .assertTextContains("保留 3 条", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertTextContains("确认导入（无更改）", substring = true)
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_title")
            .assertTextContains("内容一致，无需更改", substring = true)
        assertEquals(packsBefore, count("pronunciation_packs"))
        assertEquals(recordingsBefore, count("pronunciation_recordings"))
    }
}
