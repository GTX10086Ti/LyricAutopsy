package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 13 · 导入预览 (Storyboard A 9): component toggles, the local-difference
 * notice, individually reported file errors, the disabled confirmation and the
 * acknowledgement gate.
 */
@RunWith(AndroidJUnit4::class)
class ResourceEditionImportScreenDeviceTest {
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

    private val packageId = "lyricautopsy.ja.everyday"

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
        rootDir = File(context.filesDir, "pronunciation-ui13-$token")
        workRoot = File(context.cacheDir, "pronunciation-ui13-work-$token")
        sourceDir = File(context.cacheDir, "pronunciation-ui13-src-$token")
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
            composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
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

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun dictionaryCsv(): String =
        "headword,kana,meaning,pos\n" +
            "残る,のこる,留下；剩下,动词\n" +
            "明日,あした,明天,名词\n"

    private fun dictionaryEdition(): File = PronunciationPackFixtures.rawZip(
        File(sourceDir, "ja-dictionary.zip"),
        listOf(
            "manifest.json" to PronunciationPackFixtures.manifestJson(
                packageId = packageId,
                version = "1.0.0",
                name = "日语日常词典",
                language = "ja",
                type = "dictionary",
            ).toByteArray(),
            "dictionary.csv" to dictionaryCsv().toByteArray(),
        ),
    )

    private fun combinedEdition(vararg rows: String): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, "ja-combined.zip"),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = packageId,
            version = "1.0.0",
            name = "日语日常资源包",
            language = "ja",
            type = "combined",
        ),
        table = PronunciationPackFixtures.tableCsv(*rows),
        audio = mapOf(
            "audio/ja_000001.mp3" to PronunciationPackFixtures.mp3Bytes(),
            "audio/ja_000002.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
        ),
        extraEntries = mapOf("dictionary.csv" to dictionaryCsv().toByteArray()),
    )

    /** Installs the text edition and then enriches one sense locally. */
    private fun seedAppliedThenEnrichedText() = runBlocking {
        val zip = dictionaryEdition()
        val preview = (repository.inspect(zip, zip.name, 0L) as PronunciationPackInspectionOutcome.Preview).preview
        repository.install(preview, ResourceComponentSelection.DICTIONARY_ONLY, acknowledged = false)
        val dictionary = RoomVocabularyDictionaryImportRepository(database)
        dictionary.apply(
            dictionary.plan(
                listOf(
                    VocabularyValidRow(
                        sourceRowNumber = 2,
                        language = SupportedLanguage.JAPANESE,
                        displayForm = "残る",
                        normalizedForm = VocabularyHeadwordNormalizer.normalize(
                            SupportedLanguage.JAPANESE,
                            "残る",
                        ),
                        meaning = "本地补充释义",
                        partOfSpeech = "动词",
                        reading = "のこる",
                    ),
                ),
            ),
        )
        val revision = database.vocabularyDictionaryDao().dictionaryRevision("ja")
        assertNotNull(revision)
    }

    private fun revision(): Long = runBlocking {
        database.vocabularyDictionaryDao().dictionaryRevision("ja") ?: 0L
    }

    @Test
    fun combinedEditionSelectsOnlyMissingAudioAndShowsLocalDictionaryDifference() {
        seedAppliedThenEnrichedText()
        val revisionBefore = revision()
        val receiptBefore = runBlocking {
            database.pronunciationPackDao().findDictionaryReceipt("ja", packageId)
        }
        val zip = combinedEdition(
            "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
            "ja-2,明日,あした,女声,audio/ja_000002.wav",
        )
        val picker = TestPicker().apply { uri = fileUri(zip) }
        render(picker)

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("合并包", substring = true)
        composeRule.onNodeWithTag("pack_component_dictionary_detail")
            .assertTextContains("本地已有修改", substring = true)
        composeRule.onNodeWithTag("pack_dictionary_local_changes").assertIsDisplayed()
        composeRule.onNodeWithTag("pack_component_dictionary").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("pack_component_audio").performScrollTo().assertIsOn()

        // 查看词典差异 shows the local value next to the package's proposal.
        composeRule.onNodeWithTag("pack_dictionary_diff").performScrollTo().performClick()
        waitForTag("pack_dictionary_diff_sheet")
        composeRule.onNodeWithTag("pack_dictionary_diff_row_0")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNode(hasText("本地补充释义", substring = true)).assertIsDisplayed()
        composeRule.onNodeWithTag("pack_dictionary_diff_close").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("pack_dictionary_diff_sheet")
                .fetchSemanticsNodes().isEmpty()
        }

        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 2 条", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_dictionary").assertDoesNotExist()

        assertEquals(revisionBefore, revision())
        assertEquals(receiptBefore, runBlocking {
            database.pronunciationPackDao().findDictionaryReceipt("ja", packageId)
        })
        assertEquals(2, count("pronunciation_recordings"))
        assertEquals(2, count("vocabulary_entries"))
    }

    @Test
    fun dictionaryOnlyEditionRejectsAnEmptySelectionAndInstallsText() {
        val zip = dictionaryEdition()
        val picker = TestPicker().apply { uri = fileUri(zip) }
        render(picker)

        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_dictionary_counts")
            .assertTextContains("可用词条 2 条", substring = true)
            .assertTextContains("新增 2", substring = true)
        composeRule.onNodeWithTag("pack_component_audio").assertDoesNotExist()
        composeRule.onNodeWithTag("pack_component_dictionary").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsEnabled()

        // Turning the only selected component off disables confirmation.
        composeRule.onNodeWithTag("pack_component_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_selection_blocked")
            .performScrollTo()
            .assertTextContains("请至少选择", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsNotEnabled()
        assertEquals(0, count("vocabulary_entries"))

        composeRule.onNodeWithTag("pack_component_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_dictionary")
            .assertTextContains("已更新词典：新增 2", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("未改动录音", substring = true)
        composeRule.onNodeWithTag("pack_import_applied_dictionary_revision")
            .assertTextContains("合并后修订 1", substring = true)

        assertEquals(2, count("vocabulary_entries"))
        assertEquals(0, count("pronunciation_packs"))
        val receipt = runBlocking {
            database.pronunciationPackDao().findDictionaryReceipt("ja", packageId)
        }
        assertNotNull(receipt)
        assertEquals(1L, receipt!!.appliedRevision)
    }

    @Test
    fun brokenRecordingsAreListedIndividuallyAndNeedAcknowledgement() {
        val zip = PronunciationPackFixtures.zip(
            file = File(sourceDir, "broken.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.broken",
                version = "1.0.0",
                name = "日语破损资源包",
                language = "ja",
                type = "combined",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "p-1,残る,のこる,女声,audio/good.wav",
                "p-2,明日,あした,女声,audio/missing.wav",
                "p-3,生,なま,女声,audio/bad.mp3",
            ),
            audio = mapOf(
                "audio/good.wav" to PronunciationPackFixtures.wavBytes(),
                "audio/bad.mp3" to "not audio".toByteArray(),
            ),
            extraEntries = mapOf("dictionary.csv" to dictionaryCsv().toByteArray()),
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
        composeRule.onNodeWithTag("pack_error_reason_0")
            .performScrollTo()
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
            .assertIsOff()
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
        composeRule.onNodeWithTag("pack_import_applied_dictionary")
            .assertTextContains("新增 2", substring = true)

        assertEquals(2, count("vocabulary_entries"))
        assertEquals(1, count("pronunciation_recordings"))
    }
}
