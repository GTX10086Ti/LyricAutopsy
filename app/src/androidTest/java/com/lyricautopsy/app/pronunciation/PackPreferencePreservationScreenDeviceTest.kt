package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.library.LexemeSpeakerControls
import com.lyricautopsy.app.library.LocalPronunciationAvailabilityEpoch
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 29 · import-preview and chooser UI for compatible pack updates: no
 * lost-recording notice for a compatible rename, loss notice for an
 * incompatible replacement, and the star visible in 选择发音 afterwards.
 */
@RunWith(AndroidJUnit4::class)
class PackPreferencePreservationScreenDeviceTest {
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
    private lateinit var preferences: RoomLexemePronunciationPreferences
    private lateinit var source: RoomLexemePronunciationSource
    private lateinit var pronunciation: DefaultLexemePronunciation
    private var lexemeId = 0L

    private class TestPicker : PronunciationPackPicker {
        var uri: String? = null
        override fun pick(onResult: (PronunciationPackSelection?) -> Unit) {
            onResult(uri?.let { PronunciationPackSelection(it, hasReadGrant = true) })
        }
    }

    private object StubPlayer : LexemePronunciationPlayer {
        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) = Unit
        override fun arm(): Boolean = true
        override fun start(): Boolean = true
        override fun stop() = Unit
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rootDir = File(context.filesDir, "ticket29-ui-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket29-ui-work-$token").apply { mkdirs() }
        sourceDir = File(context.cacheDir, "ticket29-ui-src-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        repository = PronunciationPackRepository(database, environment)
        preferences = RoomLexemePronunciationPreferences(
            database = database,
            pronunciationDao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
        )
        source = RoomLexemePronunciationSource(
            database.pronunciationPackDao(),
            environment,
            database.lexemeDao(),
        )
        pronunciation = DefaultLexemePronunciation(source, StubPlayer)
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
        sourceDir.deleteRecursively()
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

    private fun waitForTag(tag: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private suspend fun seedPackAndStar(
        rows: List<String>,
        audio: Map<String, ByteArray>,
        starSourceId: String,
        ownerForm: String = "残る",
        ownerReading: String? = "のこる",
    ): Pair<PronunciationRecordingEntity, LexemePronunciationOwner> {
        val zip = standardZip("ja-v1.zip", "1.0.0", rows, audio)
        val base = (repository.inspect(zip, zip.name, 0L) as PronunciationPackInspectionOutcome.Preview).preview
        assertTrue(repository.install(base, acknowledged = false) is PronunciationPackInstallOutcome.Applied)
        val pack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        val starred = database.pronunciationPackDao().recordingsForPack(pack.packUuid)
            .single { it.sourceId == starSourceId }
        lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = UUID.randomUUID().toString(),
                language = "ja",
                normalizedForm = ownerForm,
                displayForm = ownerForm,
                partOfSpeech = "verb",
                ipa = null,
                reading = ownerReading,
                baseMeaning = "remain",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
        val owner = LexemePronunciationOwner(lexemeId, "ja", ownerForm, ownerReading)
        assertEquals(PreferenceMutationResult.Updated, preferences.setPreferred(owner, starred.recordingUuid))
        return starred to owner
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

    @Test
    fun chooserShowsTheOriginalStarBeforeAnyUpdate() {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val (starred, owner) = runBlocking {
            seedPackAndStar(
                rows = listOf(
                    "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                    "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                ),
                audio = mapOf(
                    "audio/ja_000001.mp3" to mp3,
                    "audio/ja_000002.wav" to wav,
                ),
                starSourceId = "ja-1",
            )
        }
        val male = runBlocking {
            database.pronunciationPackDao().recordingsForPack(starred.packUuid!!)
                .single { it.sourceId == "ja-2" }
        }
        composeRule.setContent {
            LyricAutopsyTheme {
                MaterialTheme {
                    LexemeSpeakerControls(
                        headword = "残る",
                        owner = owner,
                        tagSuffix = lexemeId,
                        pronunciation = pronunciation,
                        pronunciationPreferences = preferences,
                    )
                }
            }
        }
        waitForTag("lexeme_pronunciation_choose_$lexemeId")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").performClick()
        waitForTag("lexeme_pronunciation_choice_sheet")
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_${starred.recordingUuid}")
            .assertContentDescriptionEquals("取消默认发音")
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_${male.recordingUuid}")
            .assertContentDescriptionEquals("设为默认发音")
    }

    @Test
    fun compatibleRenameThroughImportPreviewKeepsTheStarInChooser() {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val (starred, owner) = runBlocking {
            seedPackAndStar(
                rows = listOf(
                    "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                    "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                ),
                audio = mapOf(
                    "audio/ja_000001.mp3" to mp3,
                    "audio/ja_000002.wav" to wav,
                ),
                starSourceId = "ja-1",
            )
        }
        val male = runBlocking {
            database.pronunciationPackDao().recordingsForPack(starred.packUuid!!)
                .single { it.sourceId == "ja-2" }
        }
        val picker = TestPicker()
        var showChooser by mutableStateOf(false)
        var epoch by mutableIntStateOf(0)
        composeRule.setContent {
            LyricAutopsyTheme {
                if (!showChooser) {
                    PronunciationPackImportScreen(
                        repository = repository,
                        environment = environment,
                        onBack = {},
                        onInstalled = {
                            epoch += 1
                            showChooser = true
                        },
                        picker = picker,
                    )
                } else {
                    CompositionLocalProvider(LocalPronunciationAvailabilityEpoch provides epoch) {
                        LexemeSpeakerControls(
                            headword = "残る",
                            owner = owner,
                            tagSuffix = lexemeId,
                            pronunciation = pronunciation,
                            pronunciationPreferences = preferences,
                        )
                    }
                }
            }
        }
        waitForTag("pack_import_title")
        val update = standardZip(
            name = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,新版女声,audio/renamed_one.wav",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
            ),
            audio = mapOf(
                "audio/renamed_one.wav" to wav260,
                "audio/ja_000002.wav" to wav,
            ),
        )
        pick(picker, update)
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("更新已有发音包", substring = true)
        composeRule.onNodeWithTag("pack_preview_changes")
            .performScrollTo()
            .assertTextContains("保留 1 条", substring = true)
            .assertTextContains("变更 1 条", substring = true)
        assertTrue(
            "a compatible rename loses nothing",
            composeRule.onAllNodesWithTag("pack_preview_lost").fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("pack_replace_confirm").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("lexeme_pronunciation_choose_$lexemeId")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").performClick()
        waitForTag("lexeme_pronunciation_choice_sheet")
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_row_${starred.recordingUuid}")
            .assertIsDisplayed()
        composeRule.onNodeWithText("新版女声", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_${starred.recordingUuid}")
            .assertContentDescriptionEquals("取消默认发音")
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_${male.recordingUuid}")
            .assertContentDescriptionEquals("设为默认发音")
        runBlocking {
            assertEquals(starred.recordingUuid, preferences.preferredRecordingUuid(owner))
            assertEquals(1, count("pronunciation_links"))
            assertEquals("新版女声", source.candidates(owner).first().label)
            assertTrue(source.candidates(owner).first().preferred)
        }
    }

    @Test
    fun incompatibleUpdateThroughImportPreviewDropsStarAndChooserUsesFallback() {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val (starred, owner) = runBlocking {
            seedPackAndStar(
                rows = listOf(
                    "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                    "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                    "ja-3,残る,のこる,慢速,audio/ja_000003.wav",
                ),
                audio = mapOf(
                    "audio/ja_000001.mp3" to mp3,
                    "audio/ja_000002.wav" to wav,
                    "audio/ja_000003.wav" to wav260,
                ),
                starSourceId = "ja-1",
            )
        }
        val remaining = runBlocking {
            database.pronunciationPackDao().recordingsForPack(starred.packUuid!!)
                .filter { it.recordingUuid != starred.recordingUuid }
                .associateBy { it.sourceId!! }
        }
        val picker = TestPicker()
        var showChooser by mutableStateOf(false)
        var epoch by mutableIntStateOf(0)
        composeRule.setContent {
            LyricAutopsyTheme {
                if (!showChooser) {
                    PronunciationPackImportScreen(
                        repository = repository,
                        environment = environment,
                        onBack = {},
                        onInstalled = {
                            epoch += 1
                            showChooser = true
                        },
                        picker = picker,
                    )
                } else {
                    CompositionLocalProvider(LocalPronunciationAvailabilityEpoch provides epoch) {
                        LexemeSpeakerControls(
                            headword = "残る",
                            owner = owner,
                            tagSuffix = lexemeId,
                            pronunciation = pronunciation,
                            pronunciationPreferences = preferences,
                        )
                    }
                }
            }
        }
        waitForTag("pack_import_title")
        // ja-1 keeps its recording ID and headword but changes reading to あした,
        // so the old star must not follow it to a different pronunciation.
        val update = standardZip(
            name = "ja-v1.1-incompatible.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,あした,女声,audio/ja_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                "ja-3,残る,のこる,慢速,audio/ja_000003.wav",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.wav" to wav260,
            ),
        )
        pick(picker, update)
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_status")
            .assertTextContains("更新已有发音包", substring = true)
        composeRule.onNodeWithTag("pack_preview_changes")
            .performScrollTo()
            .assertTextContains("保留 2 条", substring = true)
            .assertTextContains("新增 1 条", substring = true)
            .assertTextContains("移除 1 条", substring = true)
        composeRule.onNodeWithTag("pack_preview_lost")
            .performScrollTo()
            .assertTextContains("失去 1 条此前可播放的录音", substring = true)
        composeRule.onNodeWithTag("pack_replace_confirm").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_import_confirm")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForTag("lexeme_pronunciation_choose_$lexemeId")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").performClick()
        waitForTag("lexeme_pronunciation_choice_sheet")
        // The old starred row is gone; the two compatible voices are the fallback.
        assertTrue(
            composeRule.onAllNodesWithTag(
                "lexeme_pronunciation_choice_row_${starred.recordingUuid}",
            ).fetchSemanticsNodes().isEmpty(),
        )
        remaining.values.forEach { row ->
            composeRule.onNodeWithTag("lexeme_pronunciation_choice_row_${row.recordingUuid}")
                .assertIsDisplayed()
            composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_${row.recordingUuid}")
                .assertContentDescriptionEquals("设为默认发音")
        }
        runBlocking {
            assertNull(preferences.preferredRecordingUuid(owner))
            assertEquals(0, count("pronunciation_links"))
            val resolved = source.candidates(owner)
            assertEquals(2, resolved.size)
            assertTrue(resolved.none { it.preferred })
            assertTrue(resolved.none { it.recordingUuid == starred.recordingUuid })
        }
    }
}
