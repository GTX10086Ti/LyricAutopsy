package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioSelectionResult
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LexemeCreationPersonalAudio
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 27 · Criteria 1–3 Compose UI journeys on real Room and managed files:
 * picker/target-cancel separation, attachment preview, explicit same-headword
 * peer choice, new entry after source-song deletion, retry after decoding and
 * commit failures, and the final empty pending list.
 */
@RunWith(AndroidJUnit4::class)
class PendingPronunciationBindingUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var workRoot: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var pendingRepo: RoomPendingPronunciationRepository
    private lateinit var flagRepo: RoomPronunciationFlagRepository
    private lateinit var personalRepo: PersonalPronunciationRepository
    private lateinit var bindingRepo: RoomPendingPronunciationBindingRepository
    private lateinit var previewer: FakePreviewer
    private var pickerResults by mutableStateOf<List<AudioSelectionResult>>(emptyList())
    private var failCommit by mutableStateOf(false)
    private var storageBlocked by mutableStateOf(false)
    private var peer1Id = 0L
    private var peer2Id = 0L
    private var u1 = ""
    private var u2 = ""
    private var u3 = ""

    @Before
    fun setUp() = runBlocking {
        val suffix = UUID.randomUUID()
        root = File(context.cacheDir, "t27-ui-root-$suffix").apply { mkdirs() }
        workRoot = File(context.cacheDir, "t27-ui-work-$suffix").apply { mkdirs() }
        externalDir = File(context.cacheDir, "t27-ui-ext-$suffix").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        pendingRepo = RoomPendingPronunciationRepository(database)
        flagRepo = RoomPronunciationFlagRepository(database, database.pronunciationPackDao(), database.lexemeDao())
        personalRepo = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        previewer = FakePreviewer()
        pickerResults = emptyList()
        failCommit = false
        storageBlocked = false
        bindingRepo = buildBindingRepo()
        seed()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        root.deleteRecursively()
        workRoot.deleteRecursively()
        externalDir.deleteRecursively()
    }

    private fun buildBindingRepo(): RoomPendingPronunciationBindingRepository {
        val actualEnvironment = object : PronunciationPackEnvironment by environment {
            override fun pronunciationRoot(): File {
                if (!storageBlocked) return environment.pronunciationRoot()
                return File(externalDir, "blocked-root").apply {
                    if (!exists()) writeText("not a directory")
                }
            }
        }
        val audio = object : LexemeCreationPersonalAudio(context, actualEnvironment) {
            override suspend fun bindPersonalRecording(
                dao: PronunciationPackDao,
                lexemeId: Long,
                language: String,
                normalizedForm: String,
                reading: String?,
                displayForm: String,
                staged: PersonalAudioImportAccepted,
                sortOrder: Int?,
            ): String {
                val uuid = super.bindPersonalRecording(
                    dao, lexemeId, language, normalizedForm, reading, displayForm, staged, sortOrder,
                )
                if (failCommit) throw IllegalStateException("injected commit failure")
                return uuid
            }
        }
        return RoomPendingPronunciationBindingRepository(database, audio)
    }

    private suspend fun seed() {
        peer1Id = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t27-ui-peer-1", language = "ja",
                normalizedForm = "残る", displayForm = "残る",
                partOfSpeech = "五段動詞", ipa = null, reading = "のこる",
                baseMeaning = "留下", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L, learnerCreated = false, recallCue = "第一义项",
                recognitionDefault = 1,
            ),
        )
        peer2Id = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t27-ui-peer-2", language = "ja",
                normalizedForm = "残る", displayForm = "残る",
                partOfSpeech = "五段動詞", ipa = null, reading = "のこる",
                baseMeaning = "残留", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 2L, learnerCreated = true, recallCue = "第二义项",
                recognitionDefault = null,
            ),
        )
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t27-ui-song", title = "夕暮れの駅", artist = "青葉 航",
                durationMs = 20_000L, primaryLanguage = "ja", isMixedLanguage = false,
                sourceFingerprint = "fp-t27-ui", createdAt = 1_700_000_000_000L,
            ),
        )
        val version = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            version,
            listOf(
                LyricLineEntity(
                    trackId = trackId, versionUuid = version, lineOrder = 1,
                    rawStartTimeMs = 1_000L, rawEndTimeMs = null, rawLineNumber = 1,
                    rawText = "[00:01]残って 夜", startTimeMs = 1_000L, endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "残って 夜", language = "ja", inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|残って 夜|1", translationText = "残留 夜晚", translationRow = 1,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, version).single()
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = peer1Id, lyricLineId = line.lyricLineId, language = "ja",
                    surface = "残って", utf16Start = 0, utf16End = 3, contextualMeaning = null,
                    provenance = LexemeProvenance.GENERATED.storageKey, createdAt = 3L,
                ),
            ),
        )
        flagRepo.saveFlagAndNote(owner(peer1Id), "残る", true, "peer1-note")
        flagRepo.saveFlagAndNote(owner(peer2Id), "残る", false, "peer2-note")
        u1 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", lexemeId = peer1Id,
                trackExternalUuid = "t27-ui-song", versionUuid = version,
                lineKey = "ja|残って 夜|1", contextText = "残って 夜", createdAt = 10_000L,
            ),
        )
        u2 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", lexemeId = peer1Id,
                trackExternalUuid = "t27-ui-song", versionUuid = version,
                lineKey = "ja|残って 夜|1", contextText = "残って 夜", createdAt = 10_000L,
            ),
        )
        u3 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "夜", trackExternalUuid = "t27-ui-song",
                versionUuid = version, lineKey = "ja|残って 夜|1",
                contextText = "残って 夜", createdAt = 11_000L,
            ),
        )
    }

    private fun owner(id: Long, reading: String = "のこる") = LexemePronunciationOwner(
        lexemeId = id, language = "ja", normalizedForm = "残る", reading = reading,
    )

    private fun fileUri(name: String, bytes: ByteArray): String {
        val file = File(externalDir, name)
        file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    private fun personalFiles(): Set<String> =
        File(root, "personal").listFiles().orEmpty().filter { it.isFile }.map { it.name }.toSet()

    private fun stagingFiles(): List<File> =
        File(workRoot, "personal-import").listFiles()?.filter { it.isFile }.orEmpty()

    private fun render() {
        composeRule.setContent {
            MaterialTheme {
                PronunciationTasksScreen(
                    pendingRepository = pendingRepo,
                    flagRepository = flagRepo,
                    lexemeDao = database.lexemeDao(),
                    bindingRepository = bindingRepo,
                    pickAudioResults = { pickerResults },
                    resolveUriDisplayName = { uri -> File(Uri.parse(uri).path ?: "").name },
                    audioPreviewer = previewer,
                    initialTab = PRONUNCIATION_TASKS_TAB_PENDING,
                    onBack = {},
                )
            }
        }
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

    @Test
    fun cancelledPickerAndTargetSelectionAreSeparateAndExplicitPeerChoiceBindsOnlyItsRequest() = runBlocking {
        render()
        awaitTag("pending_card_$u1")
        composeRule.onNodeWithTag("tasks_tab_pending").assert(hasText("待补充发音 3"))
        assertEquals(1, composeRule.onAllNodesWithTag("pending_bind_$u1").fetchSemanticsNodes().size)
        val beforeFiles = personalFiles()

        // 1. Picker cancellation: no target chooser, no write.
        pickerResults = emptyList()
        composeRule.onNodeWithTag("pending_bind_$u1").performClick()
        assertTrue(composeRule.onAllNodesWithTag("pending_bind_chooser").fetchSemanticsNodes().isEmpty())
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles, personalFiles())

        // 2. File picked -> attachment preview + two distinguishable same-headword peers.
        val peer2Uri = fileUri("peer2-v2.wav", PronunciationPackFixtures.wavBytes(frequency = 440.0))
        pickerResults = listOf(AudioSelectionResult(peer2Uri, 0))
        composeRule.onNodeWithTag("pending_bind_$u2").performClick()
        awaitTag("pending_bind_chooser")
        composeRule.onNodeWithTag("pending_bind_file_name").assert(hasText("已选 · peer2-v2.wav"))
        composeRule.onNodeWithTag("pending_bind_request_text").assert(hasText("待补 · 残って"))
        awaitTag("pending_bind_target_${peer1Id}")
        composeRule.onNodeWithTag("pending_bind_target_meta_${peer1Id}", useUnmergedTree = true)
            .assert(hasText("のこる · 留下 · 第一义项"))
        composeRule.onNodeWithTag("pending_bind_target_meta_${peer2Id}", useUnmergedTree = true)
            .assert(hasText("のこる · 残留 · 第二义项"))
        composeRule.onNodeWithTag("pending_bind_preview").performClick()
        assertEquals(listOf(peer2Uri), previewer.previewed)
        composeRule.onNodeWithTag("pending_bind_preview").assert(hasText("停止试听")).performClick()
        assertTrue("preview must stop", !previewer.previewing)

        // 3. Target-selection cancellation: no partial link, request remains.
        composeRule.onNodeWithTag("pending_bind_cancel").performClick()
        awaitTagGone("pending_bind_chooser")
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles, personalFiles())
        assertEquals(0, personalRepo.loadManagementState(owner(peer2Id), "残る", "のこる").attachments.size)

        // 4. Explicitly select peer2 for u2 (one of two identical 残って requests).
        composeRule.onNodeWithTag("pending_bind_$u2").performClick()
        awaitTag("pending_bind_target_${peer2Id}")
        composeRule.onNodeWithTag("pending_bind_target_${peer2Id}").performClick()
        awaitTag("pending_bind_status")
        composeRule.onNodeWithTag("tasks_tab_pending").assert(hasText("待补充发音 2"))
        assertEquals(setOf(u1, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(1, personalRepo.loadManagementState(owner(peer2Id), "残る", "のこる").attachments.size)
        assertEquals(0, personalRepo.loadManagementState(owner(peer1Id), "残る", "のこる").attachments.size)
        assertEquals("peer1-note", flagRepo.observeFlag(owner(peer1Id)).first().readingNote)
        assertTrue(flagRepo.observeFlag(owner(peer1Id)).first().flagged)
        assertEquals("peer2-note", flagRepo.observeFlag(owner(peer2Id)).first().readingNote)
        assertFalse(flagRepo.observeFlag(owner(peer2Id)).first().flagged)
        assertTrue(stagingFiles().isEmpty())

        // 5. Delete original song, then complete u1 by creating a new entry with attached audio.
        val songId = database.openHelper.readableDatabase.query(
            "SELECT id FROM tracks WHERE externalUuid = ?", arrayOf("t27-ui-song"),
        ).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
        database.openHelper.writableDatabase.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf(songId))
        // Raw SQLite is invisible to Room's Flow until invalidation is refreshed.
        database.invalidationTracker.refreshVersionsAsync()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("pending_item_source_$u1")
                    .assert(hasText("日语 · 原歌曲已删除"))
                true
            }.getOrDefault(false)
        }
        val createdUri = fileUri("created-v2.wav", PronunciationPackFixtures.wavBytes(frequency = 660.0))
        pickerResults = listOf(AudioSelectionResult(createdUri, 0))
        composeRule.onNodeWithTag("pending_bind_$u1").performClick()
        awaitTag("pending_bind_create_new")
        composeRule.onNodeWithTag("pending_bind_create_new").performClick()
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って"))
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("已选 · created-v2.wav"))
        composeRule.onNodeWithTag("new_lexeme_preview_audio").performClick()
        assertEquals(listOf(peer2Uri, createdUri), previewer.previewed)
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTag("pending_bind_status")
        assertEquals(listOf(u3), pendingRepo.allPending().map { it.requestUuid })
        val createdLexeme = database.lexemeDao().lexemes().single { it.displayForm == "残って" }
        assertEquals("残って", createdLexeme.normalizedForm)
        assertEquals(1, personalRepo.loadManagementState(
            LexemePronunciationOwner(createdLexeme.lexemeId, "ja", "残って", null), "残って", null,
        ).attachments.size)

        // 6. Complete the final request to reach the empty list.
        pickerResults = listOf(AudioSelectionResult(
            fileUri("peer1-v3.wav", PronunciationPackFixtures.wavBytes()), 0,
        ))
        composeRule.onNodeWithTag("pending_bind_$u3").performClick()
        awaitTag("pending_bind_target_${peer1Id}")
        composeRule.onNodeWithTag("pending_bind_target_${peer1Id}").performClick()
        awaitTag("pending_empty_state")
        composeRule.onNodeWithTag("pending_empty_state").assert(hasText("待补充列表已清空"))
        assertTrue(pendingRepo.allPending().isEmpty())
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun decodingStorageAndCommitFailuresShowErrorKeepRequestAndAllowRetry() = runBlocking {
        render()
        awaitTag("pending_card_$u1")
        val beforeFiles = personalFiles()

        // Decoding failure: target chooser shows the error, request and files stay intact.
        pickerResults = listOf(AudioSelectionResult(
            fileUri("broken.bin", byteArrayOf(1, 2, 3)), 0,
        ))
        composeRule.onNodeWithTag("pending_bind_$u1").performClick()
        awaitTag("pending_bind_target_${peer2Id}")
        composeRule.onNodeWithTag("pending_bind_target_${peer2Id}").performClick()
        awaitTag("pending_bind_error")
        assertEquals(1, composeRule.onAllNodesWithTag("pending_bind_chooser").fetchSemanticsNodes().size)
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())

        // Storage failure: re-pick a valid file, block managed storage, tap target again.
        val goodUri = fileUri("retry.wav", PronunciationPackFixtures.wavBytes())
        storageBlocked = true
        pickerResults = listOf(AudioSelectionResult(goodUri, 0))
        composeRule.onNodeWithTag("pending_bind_repick").performClick()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("pending_bind_file_name", useUnmergedTree = true)
                    .assert(hasText("已选 · retry.wav"))
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("pending_bind_target_${peer2Id}").performClick()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("pending_bind_error", useUnmergedTree = true)
                    .assert(hasText("读取音频失败", substring = true))
                true
            }.getOrDefault(false)
        }
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())

        // Commit failure after staging: rolled back, staged file reclaimed, request intact.
        storageBlocked = false
        failCommit = true
        composeRule.onNodeWithTag("pending_bind_target_${peer2Id}").performClick()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("pending_bind_error", useUnmergedTree = true)
                    .assert(hasText("绑定失败", substring = true))
                true
            }.getOrDefault(false)
        }
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())
        assertEquals(0, personalRepo.loadManagementState(owner(peer2Id), "残る", "のこる").attachments.size)

        // Retry from the same chooser succeeds after the failure clears.
        failCommit = false
        composeRule.onNodeWithTag("pending_bind_target_${peer2Id}").performClick()
        awaitTag("pending_bind_status")
        awaitTagGone("pending_bind_chooser")
        assertEquals(setOf(u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(1, personalRepo.loadManagementState(owner(peer2Id), "残る", "のこる").attachments.size)
        assertEquals(beforeFiles.size + 1, personalFiles().size)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
    }

    private class FakePreviewer : PersonalAudioPreviewer {
        val previewed = mutableListOf<String>()
        var previewing = false

        override fun preview(
            uriString: String,
            onSpeaking: () -> Unit,
            onFinished: () -> Unit,
            onFailed: (String) -> Unit,
        ) {
            previewed += uriString
            previewing = true
            onSpeaking()
        }

        override fun stop() {
            previewing = false
        }
    }
}
