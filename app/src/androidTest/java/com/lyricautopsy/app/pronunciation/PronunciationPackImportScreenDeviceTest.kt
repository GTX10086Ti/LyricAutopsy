package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PronunciationPackImportScreenDeviceTest {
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
        var calls: Int = 0
        override fun pick(onResult: (PronunciationPackSelection?) -> Unit) {
            calls += 1
            val current = uri
            onResult(current?.let { PronunciationPackSelection(it, hasReadGrant = true) })
        }
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rootDir = File(context.filesDir, "pronunciation-ui-$token")
        workRoot = File(context.cacheDir, "pronunciation-ui-work-$token")
        sourceDir = File(context.cacheDir, "pronunciation-ui-src-$token")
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

    private fun waitForText(text: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun render(picker: TestPicker, onBack: () -> Unit = {}) {
        composeRule.setContent {
            LyricAutopsyTheme {
                PronunciationPackImportScreen(
                    repository = repository,
                    environment = environment,
                    onBack = onBack,
                    picker = picker,
                )
            }
        }
        waitForTag("pack_import_title")
    }

    private fun fileUri(file: File): String = Uri.fromFile(file).toString()

    private fun japaneseZip(name: String = "ja-pack.zip"): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, name),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.everyday",
                version = "1.0.0",
                name = "日语日常发音包",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                "ja-3,明日,あした,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.mp3" to mp3,
            ),
        )
    }

    private fun englishZip(name: String = "en-pack.zip"): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 260, frequency = 550.0)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, name),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.en.everyday",
                version = "2.0.0",
                name = "English Everyday Pronunciation",
                language = "en",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "en-1,Record,ˈrɛkɔːd,男声,audio/en_000001.mp3",
                "en-2,beautiful,ˈbjuːtɪfəl,女声,audio/en_000002.wav",
            ),
            audio = mapOf(
                "audio/en_000001.mp3" to mp3,
                "audio/en_000002.wav" to wav,
            ),
        )
    }

    private fun packCount(): Int = count("pronunciation_packs")

    private fun recordingCount(): Int = count("pronunciation_recordings")

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    @Test
    fun japanesePreviewShowsCountsSizesAndInstalls() {
        val zip = japaneseZip()
        val picker = TestPicker().apply { uri = fileUri(zip) }
        var backCalls = 0
        render(picker) { backCalls += 1 }

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_import_file_name")
            .assertTextContains("ja-pack.zip", substring = true)
        composeRule.onNodeWithTag("pack_preview_name")
            .assertTextContains("日语日常发音包", substring = true)
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("v1.0.0", substring = true)
            .assertTextContains("日语", substring = true)
            .assertTextContains("发音包", substring = true)
        composeRule.onNodeWithTag("pack_preview_package_id")
            .assertTextContains("lyricautopsy.ja.everyday", substring = true)
        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("新安装", substring = true)
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 3 条", substring = true)
            .assertTextContains("预计占用", substring = true)
        composeRule.onNodeWithTag("pack_preview_rejected_count")
            .assertTextContains("错误 0 项", substring = true)
        composeRule.onNodeWithTag("pack_preview_peak_space")
            .assertTextContains("峰值空间：", substring = true)
            .assertTextContains("含暂存与现有发音包", substring = true)
        composeRule.onNodeWithTag("pack_errors_section").assertDoesNotExist()
        composeRule.onNodeWithTag("pack_import_acknowledge").assertDoesNotExist()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .assertTextContains("确认导入", substring = true)
            .performClick()

        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_title")
            .assertTextContains("安装完成", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 3 条", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_note")
            .assertTextContains("未创建新的学习记录", substring = true)
        composeRule.onNodeWithTag("pack_import_done").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) { backCalls == 1 }

        runBlocking {
            val pack = database.pronunciationPackDao()
                .findStandardPack("ja", "lyricautopsy.ja.everyday")
            assertTrue(pack != null && pack.generation != null && pack.enabled)
            assertEquals(3, database.pronunciationPackDao().recordingsForPack(pack!!.packUuid).size)
        }
        assertEquals(1, packCount())
        assertEquals(3, recordingCount())
        assertEquals(1, picker.calls)
        assertFalse(File(rootDir, "staging").listFiles().orEmpty().isNotEmpty())
    }

    @Test
    fun englishInstallAndIdenticalReimportShowsNoChange() {
        val zip = englishZip()
        val picker = TestPicker().apply { uri = fileUri(zip) }
        render(picker)

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_name")
            .assertTextContains("English Everyday Pronunciation", substring = true)
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("v2.0.0", substring = true)
            .assertTextContains("英语", substring = true)
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 2 条", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 2 条", substring = true)
        val firstRows = runBlocking {
            val pack = database.pronunciationPackDao()
                .findStandardPack("en", "lyricautopsy.en.everyday")!!
            database.pronunciationPackDao().recordingsForPack(pack.packUuid)
                .map { it.recordingUuid to it.relativePath }
        }

        composeRule.onNodeWithTag("pack_import_reselect").performClick()
        waitForTag("pack_preview_summary")
        waitForText("内容一致，无需更改")
        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("内容一致，无需更改", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertTextContains("确认导入（无更改）", substring = true)
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_title")
            .assertTextContains("内容一致，无需更改", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 2 条", substring = true)

        assertEquals(1, packCount())
        assertEquals(2, recordingCount())
        val secondRows = runBlocking {
            val pack = database.pronunciationPackDao()
                .findStandardPack("en", "lyricautopsy.en.everyday")!!
            database.pronunciationPackDao().recordingsForPack(pack.packUuid)
                .map { it.recordingUuid to it.relativePath }
        }
        assertEquals(firstRows, secondRows)
    }

    @Test
    fun partialFailuresRequireAcknowledgementBeforeInstall() {
        val wav = PronunciationPackFixtures.wavBytes()
        val zip = PronunciationPackFixtures.zip(
            file = File(sourceDir, "partial.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.partial",
                name = "部分可用发音包",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "p-1,残る,のこる,女声,audio/good.wav",
                "p-2,明日,あした,女声,audio/missing.wav",
                "p-3,生,なま,女声,audio/bad.mp3",
            ),
            audio = mapOf(
                "audio/good.wav" to wav,
                "audio/bad.mp3" to "not audio".toByteArray(),
            ),
        )
        val picker = TestPicker().apply { uri = fileUri(zip) }
        render(picker)

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 1 条", substring = true)
        composeRule.onNodeWithTag("pack_preview_rejected_count")
            .assertTextContains("错误 2 项", substring = true)
        composeRule.onNodeWithTag("pack_errors_title")
            .performScrollTo()
            .assertTextContains("2 个文件无法导入", substring = true)
        composeRule.onNodeWithTag("pack_errors_summary")
            .assertTextContains("缺失 1 个", substring = true)
            .assertTextContains("无法解码 1 个", substring = true)
        composeRule.onNodeWithTag("pack_error_row_0").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_error_reason_0")
            .assertTextContains("音频文件不存在", substring = true)
        composeRule.onNodeWithTag("pack_error_reason_1")
            .assertTextContains("无法解码", substring = true)
        composeRule.onNodeWithTag("pack_import_ack_required")
            .performScrollTo()
            .assertTextContains("请先确认跳过错误文件", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule.onNodeWithTag("pack_import_acknowledge")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_skipped")
            .assertTextContains("已跳过错误文件 2 个", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 1 条", substring = true)

        assertEquals(1, packCount())
        assertEquals(1, recordingCount())
        runBlocking {
            val pack = database.pronunciationPackDao()
                .findStandardPack("ja", "lyricautopsy.ja.partial")!!
            assertEquals(
                listOf("p-1"),
                database.pronunciationPackDao().recordingsForPack(pack.packUuid)
                    .map { it.sourceId },
            )
        }
    }

    @Test
    fun rejectedArchiveShowsReasonAndWritesNothing() {
        val zip = PronunciationPackFixtures.zip(
            file = File(sourceDir, "unsupported.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.bad",
                name = "不支持格式",
                language = "ja",
                formatVersion = 2,
            ),
            table = PronunciationPackFixtures.tableCsv("r-1,残る,のこる,女声,audio/a.wav"),
            audio = mapOf("audio/a.wav" to PronunciationPackFixtures.wavBytes()),
        )
        val picker = TestPicker().apply { uri = fileUri(zip) }
        var backCalls = 0
        render(picker) { backCalls += 1 }

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_import_rejected")
        composeRule.onNodeWithTag("pack_import_rejected_reason")
            .assertTextContains("不支持的资源格式版本", substring = true)
        composeRule.onNodeWithTag("pack_import_rejected_note")
            .assertTextContains("未写入任何数据", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").assertDoesNotExist()
        assertEquals(0, packCount())
        assertEquals(0, recordingCount())
        assertTrue(File(rootDir, "packs").walkTopDown().none { it.isFile })
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())

        composeRule.onNodeWithTag("pack_import_back").performClick()
        composeRule.waitUntil(5_000L) { backCalls == 1 }
    }

    @Test
    fun cancelAfterPreviewLeavesNothingInstalled() {
        val zip = japaneseZip("cancel.zip")
        val picker = TestPicker().apply { uri = fileUri(zip) }
        var backCalls = 0
        render(picker) { backCalls += 1 }

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_import_cancel")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(5_000L) { backCalls == 1 }

        assertEquals(0, packCount())
        assertEquals(0, recordingCount())
        assertTrue(File(rootDir, "packs").walkTopDown().none { it.isFile })
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())
    }
}
