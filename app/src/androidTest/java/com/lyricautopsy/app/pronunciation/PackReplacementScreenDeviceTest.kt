package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 15 · 导入预览 (Storyboard A 9) for a whole-pack replacement: the lost
 * count, both confirmation gates, the explicit simple-ZIP target and the result.
 */
@RunWith(AndroidJUnit4::class)
class PackReplacementScreenDeviceTest {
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
        rootDir = File(context.filesDir, "ticket15-ui-$token")
        workRoot = File(context.cacheDir, "ticket15-ui-work-$token")
        sourceDir = File(context.cacheDir, "ticket15-ui-src-$token")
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

    private fun pick(picker: TestPicker, file: File) {
        picker.uri = Uri.fromFile(file).toString()
        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun standardZip(
        name: String,
        version: String,
        rows: List<String>,
        audio: Map<String, ByteArray>,
    ): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, name),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = "lyricautopsy.ja.everyday",
            version = version,
            name = "日语日常发音包",
            language = "ja",
        ),
        table = PronunciationPackFixtures.tableCsv(*rows.toTypedArray()),
        audio = audio,
    )

    private fun simpleZip(name: String, entries: List<Pair<String, ByteArray>>): File =
        PronunciationPackFixtures.rawZip(File(sourceDir, name), entries)

    @Test
    fun damagedReplacementShowsTheLossCountAndWaitsForBothConfirmations() {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val first = standardZip(
            name = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
                "ja-3,生,なま,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.mp3" to mp3,
            ),
        )
        runBlocking {
            val baseline = (repository.inspect(first, "ja-v1.zip", 0L)
                as PronunciationPackInspectionOutcome.Preview).preview
            repository.install(baseline, acknowledged = false)
        }
        val installed = runBlocking {
            database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        }
        val oldGenerationDir = File(rootDir, "packs/ja/${installed.generation}")
        assertEquals(3, count("pronunciation_recordings"))

        val damaged = standardZip(
            name = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
                "ja-4,声,こえ,女声,audio/ja_000004.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to "not audio".toByteArray(),
                "audio/ja_000004.mp3" to wav,
            ),
        )
        val picker = TestPicker()
        render(picker)
        pick(picker, damaged)
        waitForTag("pack_preview_summary")

        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("更新已有发音包", substring = true)
        composeRule.onNodeWithTag("pack_preview_changes")
            .performScrollTo()
            .assertTextContains("保留 1 条", substring = true)
            .assertTextContains("变更 0 条", substring = true)
            .assertTextContains("新增 1 条", substring = true)
            .assertTextContains("移除 2 条", substring = true)
            .assertTextContains("跳过 1 条", substring = true)
        composeRule.onNodeWithTag("pack_preview_lost")
            .performScrollTo()
            .assertTextContains("失去 2 条此前可播放的录音", substring = true)
        composeRule.onNodeWithTag("pack_replace_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_replace_confirm").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsNotEnabled()

        // Skip acknowledgement alone is not enough for a whole-pack replacement.
        composeRule.onNodeWithTag("pack_import_acknowledge").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_replace_required")
            .performScrollTo()
            .assertTextContains("取消会保留完整旧包", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("pack_replace_confirm").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_removed")
            .performScrollTo()
            .assertTextContains("已移除旧录音 2 条", substring = true)
            .assertTextContains("2 条此前可播放", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_skipped")
            .assertTextContains("已跳过错误文件 1 个", substring = true)

        assertEquals(2, count("pronunciation_recordings"))
        assertFalse(oldGenerationDir.exists())
        val replaced = runBlocking {
            database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        }
        assertEquals("1.1.0", replaced.version)
        assertEquals(
            2,
            File(rootDir, "packs/ja/${replaced.generation}").listFiles()?.count { it.isFile },
        )
        assertEquals(1, count("pronunciation_packs"))
    }

    @Test
    fun simpleZipWaitsForAnExplicitTargetThenConfirmsTheLoss() {
        val entries = listOf(
            "残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
            "明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
        )
        val first = simpleZip("第一份.zip", entries)
        runBlocking {
            val baseline = (repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE)
                as PronunciationPackInspectionOutcome.Preview).preview
            repository.install(baseline, acknowledged = false)
        }
        val installed = runBlocking { database.pronunciationPackDao().simplePacks("ja").single() }
        assertEquals(2, count("pronunciation_recordings"))

        val smaller = simpleZip(
            "第二份.zip",
            listOf("残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240)),
        )
        val picker = TestPicker()
        render(picker)
        pick(picker, smaller)
        waitForTag("pack_simple_language_prompt")
        composeRule.onNodeWithTag("pack_simple_language_ja").performScrollTo().performClick()
        waitForTag("pack_preview_summary")

        composeRule.onNodeWithTag("pack_simple_target_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pack_simple_target_new").assertIsOn()
        composeRule.onNodeWithTag("pack_preview_lost").assertDoesNotExist()
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("pack_simple_target_${installed.packUuid}")
            .performScrollTo()
            .performClick()
        waitForTag("pack_preview_lost")
        composeRule.onNodeWithTag("pack_simple_target_${installed.packUuid}").assertIsOn()
        composeRule.onNodeWithTag("pack_simple_target_new").assertIsOff()
        composeRule.onNodeWithTag("pack_preview_changes")
            .performScrollTo()
            .assertTextContains("保留 1 条", substring = true)
            .assertTextContains("移除 1 条", substring = true)
        composeRule.onNodeWithTag("pack_preview_lost")
            .assertTextContains("失去 1 条此前可播放的录音", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("pack_replace_confirm").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_removed")
            .performScrollTo()
            .assertTextContains("已移除旧录音 1 条", substring = true)

        assertEquals(1, count("pronunciation_packs"))
        assertEquals(1, count("pronunciation_recordings"))
        val replaced = runBlocking { database.pronunciationPackDao().simplePacks("ja").single() }
        assertEquals(installed.packUuid, replaced.packUuid)
    }
}
