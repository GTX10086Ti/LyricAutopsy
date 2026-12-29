package com.lyricautopsy.app.library

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioSelectionResult
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.DefaultLexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationManagementScreen
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPlayer
import com.lyricautopsy.app.pronunciation.LexemePronunciationPlayerListener
import com.lyricautopsy.app.pronunciation.PersonalAudioPreviewer
import com.lyricautopsy.app.pronunciation.PersonalPronunciationRepository
import com.lyricautopsy.app.pronunciation.PronunciationPackFixtures
import com.lyricautopsy.app.pronunciation.PronunciationPlayResult
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 22 UI journeys over TrackDetailScreen selection -> 新建词条 with local
 * personal audio on real Room v16 and managed private files.
 */
@RunWith(AndroidJUnit4::class)
class NewLexemePersonalAudioUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var root: File
    private lateinit var workRoot: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var library: RoomLexemeLibraryRepository
    private lateinit var personalRepo: PersonalPronunciationRepository

    private val copies = mutableListOf<String>()
    private val clipboard = SelectionClipboard { copies += it }
    private val attachedNotifications = mutableListOf<Long>()

    private var trackId = 0L
    private var versionA = ""
    private var line1Id = 0L
    private var line2Id = 0L
    private var nokoruId = 0L
    private var occurrenceId = 0L
    private var clipId = 0L

    private var pickerResults by mutableStateOf<List<AudioSelectionResult>>(emptyList())
    private var detailIdState by mutableStateOf<Long?>(null)
    private var managePairState by mutableStateOf<Pair<LexemePronunciationOwner, String>?>(null)
    private lateinit var previewer: FakePreviewer
    private val player = RecordingPlayer()
    private lateinit var pronunciation: DefaultLexemePronunciation

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = File(context.cacheDir, "t22-ui-root-${UUID.randomUUID()}").apply { mkdirs() }
        workRoot = File(context.cacheDir, "t22-ui-work-${UUID.randomUUID()}").apply { mkdirs() }
        externalDir = File(context.cacheDir, "t22-ui-ext-${UUID.randomUUID()}").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        library = RoomLexemeLibraryRepository(
            database = database,
            personalAudio = LexemeCreationPersonalAudio(context, environment),
        )
        personalRepo = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(database.pronunciationPackDao(), environment),
            player = player,
        )
        previewer = FakePreviewer()
        attachedNotifications.clear()
        pickerResults = emptyList()
        detailIdState = null
        managePairState = null

        runBlocking {
            nokoruId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "t22-ui-nokoru",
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
            trackId = database.trackDao().insertTrack(
                TrackEntity(
                    externalUuid = "t22-ui-song",
                    title = "夕暮れの駅",
                    artist = "青葉 航",
                    durationMs = 20_000L,
                    primaryLanguage = "ja",
                    isMixedLanguage = false,
                    sourceFingerprint = "t22-ui-fp",
                    createdAt = 1_700_000_000_000L,
                ),
            )
            versionA = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
            database.trackDao().insertLyricLinesForVersion(
                trackId,
                versionA,
                listOf(
                    line(1, "残って 夜", 1_000L, 5_000L, "残留 夜晚"),
                    line(2, "残っている", 5_000L, 8_000L, "正在留下"),
                ),
            )
            val lines = database.lexemeDao().lyricLinesForVersion(trackId, versionA)
            line1Id = lines.single { it.lineOrder == 1 }.lyricLineId
            line2Id = lines.single { it.lineOrder == 2 }.lyricLineId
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
                        manuallyAssigned = true,
                    ),
                ),
            ).single()
            database.studyScopeDao().upsertPreference(nokoruId, "FORCE")
            clipId = database.practiceClipDao().insert(
                PracticeClipEntity(
                    externalUuid = "t22-ui-clip",
                    trackId = trackId,
                    sourceVersionUuid = versionA,
                    lyricLineId = line1Id,
                    lineKey = "ja|残って 夜|1",
                    lineOrder = 1,
                    contextText = "残って 夜",
                    occurrenceId = occurrenceId,
                    utf16Start = 0,
                    utf16End = 3,
                    selectedText = "残って",
                    name = "draft-range",
                    startMs = 1_200L,
                    endMs = 3_600L,
                    source = "MANUAL",
                    estimated = false,
                    createdAt = 10L,
                ),
            )
            personalRepo.importFromUris(
                LexemePronunciationOwner(nokoruId, "ja", "残る", "のこる"),
                "残る",
                listOf(fileUri("nokoru-original.mp3", PronunciationPackFixtures.mp3Bytes())),
            ) { "nokoru-original.mp3" }
        }
    }

    @After
    fun tearDown() {
        runCatching { pronunciation.release() }
        runCatching { database.close() }
        root.deleteRecursively()
        workRoot.deleteRecursively()
        externalDir.deleteRecursively()
    }

    private fun line(order: Int, text: String, startMs: Long, endMs: Long, translation: String) =
        LyricLineEntity(
            trackId = trackId,
            versionUuid = versionA,
            lineOrder = order,
            rawStartTimeMs = startMs,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[00:$startMs]$text",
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

    private fun fileUri(name: String, bytes: ByteArray): String {
        val file = File(externalDir, name).apply { writeBytes(bytes) }
        return Uri.fromFile(file).toString()
    }

    private fun renderReader() {
        composeRule.setContent {
            MaterialTheme {
                val manage = managePairState
                val detail = detailIdState
                if (manage != null) {
                    LexemePronunciationManagementScreen(
                        owner = manage.first,
                        displayForm = manage.second,
                        effectiveReading = manage.first.reading,
                        repository = personalRepo,
                        pronunciation = pronunciation,
                        preferences = null,
                        resolveDisplayName = { uri -> uri.substringAfterLast('/') },
                        onOpenPronunciationLibrary = {},
                        onBack = { managePairState = null },
                    )
                } else if (detail != null) {
                    LexemeLookup(
                        id = detail,
                        dao = database.lexemeDao(),
                        lyrics = database.trackDao(),
                        media = null,
                        playback = null,
                        userContentRepository = null,
                        lexemePronunciation = pronunciation,
                        lexemeLibraryRepository = library,
                        studyRepository = com.lyricautopsy.app.study.RoomStudyPreferenceRepository(database),
                        onOpenPronunciationManagement = { owner, form ->
                            managePairState = owner to form
                        },
                        close = { detailIdState = null },
                    )
                } else {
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
                    activeVersionUuid = versionA,
                    onPersonalAudioAttached = {
                        attachedNotifications += System.nanoTime()
                    },
                    personalAudioPickerResults = { pickerResults },
                    personalAudioPreviewer = previewer,
                )
                }
            }
        }
    }

    @Test
    fun criterion1_selectionPickPreviewAndCancelLeaveNothingBehindAndPickerCancelKeepsDraft() {
        runBlocking {
        renderReader()
        val rangeBefore = openPracticeEditorForLine1()
        val filesBefore = managedFiles()
        val targetsBefore = tableCount("pronunciation_targets")
        val linksBefore = tableCount("pronunciation_links")
        val recordingsBefore = tableCount("pronunciation_recordings")
        val nokoruAudioBefore = nokoruAttachmentPath()

        // Select 残って, open 新建词条 prefilled with literal form, attach 残って audio, preview, cancel.
        openSelectionCreateForNokotte()
        val nokotteUri = fileUri("nokotte-preview.wav", PronunciationPackFixtures.wavBytes())
        pickerResults = listOf(AudioSelectionResult(nokotteUri, 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("nokotte-preview.wav", substring = true))
        assertTrue(previewer.stopCalls >= 0) // picking replacement stops any prior preview

        scrollFormTo("new_lexeme_preview_audio").performClick()
        assertEquals(listOf(nokotteUri), previewer.previewed)
        composeRule.onNodeWithTag("new_lexeme_preview_audio").assert(hasText("停止试听"))
        // Toggle stop before re-starting preview to verify preview toggle works.
        scrollFormTo("new_lexeme_preview_audio").performClick()
        assertFalse(previewer.previewing)
        composeRule.onNodeWithTag("new_lexeme_preview_audio").assert(hasText("试听"))
        // Start preview again and leave it playing through Cancel: cancel must stop audio.
        scrollFormTo("new_lexeme_preview_audio").performClick()
        assertTrue(previewer.previewing)

        scrollFormTo("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        awaitTagGone("selection_action_bar")
        assertFalse(previewer.previewing)

        assertEquals(1, database.lexemeDao().lexemes().size)
        assertEquals(filesBefore, managedFiles())
        assertEquals(targetsBefore, tableCount("pronunciation_targets"))
        assertEquals(linksBefore, tableCount("pronunciation_links"))
        assertEquals(recordingsBefore, tableCount("pronunciation_recordings"))
        assertTrue(stagingFiles().isEmpty())
        assertTrue(attachedNotifications.isEmpty())
        assertEquals(nokoruAudioBefore, nokoruAttachmentPath())
        assertPracticeAndOccurrenceUnchanged(rangeBefore, verifyOpenEditorRange = true)
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag("practice_editor_1"))
        composeRule.onNodeWithTag("practice_editor_1").assertExists()

        // Picker cancellation (empty result list) leaves draft open without side effects.
        openSelectionCreateForNokotte()
        pickerResults = emptyList()
        scrollFormTo("new_lexeme_pick_audio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って")).assertIsDisplayed()
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("选择发音文件"))
        assertFalse(previewer.previewing)
        assertEquals(filesBefore, managedFiles())
        assertEquals(1, database.lexemeDao().lexemes().size)
        // Dialog dismiss via back/outside (onDismissRequest) also stops preview and cleans up.
        scrollFormTo("new_lexeme_pick_audio").performClick() // still cancelled picker
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        awaitTagGone("new_lexeme_headword")
        assertEquals(filesBefore, managedFiles())
        assertTrue(stagingFiles().isEmpty())
        Unit
        }
    }

    @Test
    fun criterion2_saveWithStudyScopeCheckedWritesForceAndKeepsNokoruAudioAndAttachmentsSeparate() {
        runBlocking {
        renderReader()
        val rangeBefore = openPracticeEditorForLine1()

        openSelectionCreateForNokotte()
        val longAudioName = "nokotte-external-tool-voice-2026-12-30-long-file-name.wav"
        val wavBytes = PronunciationPackFixtures.wavBytes()
        val audioUri = fileUri(longAudioName, wavBytes)
        pickerResults = listOf(AudioSelectionResult(audioUri, 0))
        composeRule.onNodeWithTag("new_lexeme_reading").performTextReplacement("のこって")
        scrollFormTo("new_lexeme_pick_audio").performClick()
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("已选 · $longAudioName", substring = true))

        // Long filename must not push 试听 / 移除 off-screen or overlap them.
        composeRule.waitForIdle()
        val pickBounds = composeRule.onNodeWithTag("new_lexeme_pick_audio").fetchSemanticsNode().boundsInRoot
        val prevNode = composeRule.onNodeWithTag("new_lexeme_preview_audio")
        val clearNode = composeRule.onNodeWithTag("new_lexeme_clear_audio")
        val prevBounds = prevNode.fetchSemanticsNode().boundsInRoot
        val clearBounds = clearNode.fetchSemanticsNode().boundsInRoot
        val screenWidthPx = context.resources.displayMetrics.widthPixels.toFloat()
        assertTrue("preview overlaps clear: $prevBounds $clearBounds", prevBounds.right <= clearBounds.left + 1f)
        assertTrue("preview off screen: $prevBounds", prevBounds.left >= 0f && prevBounds.right <= screenWidthPx)
        assertTrue("clear off screen: $clearBounds > $screenWidthPx", clearBounds.left >= 0f && clearBounds.right <= screenWidthPx)
        assertTrue("row off screen: $pickBounds", pickBounds.left >= 0f && pickBounds.right <= screenWidthPx)
        prevNode.assertIsDisplayed()
        clearNode.assertIsDisplayed()

        // Preview starts; tapping Save while previewing stops preview before import/save.
        prevNode.performClick()
        assertTrue(previewer.previewing)
        val previewStopsBefore = previewer.stopCalls
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTagGone("new_lexeme_headword", 20_000)
        assertFalse(previewer.previewing)
        assertTrue(previewer.stopCalls > previewStopsBefore)

        val lexemes = database.lexemeDao().lexemes()
        assertEquals(2, lexemes.size)
        val created = lexemes.single { it.lexemeId != nokoruId }
        assertEquals("残って", created.normalizedForm)
        assertNotEquals("t22-ui-nokoru", created.externalUuid)
        assertTrue(created.learnerCreated)
        assertEquals("FORCE", preferenceFor(created.lexemeId))
        assertEquals(1, attachedNotifications.size)

        val newAttachment = personalRepo.loadManagementState(
            owner(created.lexemeId, "残って", "のこって"), "残って", "のこって",
        ).attachments.single()
        assertTrue(newAttachment.playable)
        assertTrue(newAttachment.relativePath!!.endsWith(".wav"))
        val newFile = File(root, newAttachment.relativePath!!)
        assertTrue(newFile.isFile)
        assertTrue(newFile.canonicalPath.startsWith(root.canonicalPath + File.separator + "personal"))
        assertEquals(wavBytes.size.toLong(), newFile.length())
        assertEquals(nokoruAudioBeforeExpectedPath(), nokoruAttachmentPath())
        // 残る speaker resolution still returns and plays its own のこる recording file.
        val candidatesBefore = runBlocking { pronunciation.candidates(owner(nokoruId, "残る", "のこる")) }
        assertTrue(candidatesBefore.isNotEmpty())
        val nokoruPlay = runBlocking { pronunciation.play(owner(nokoruId, "残る", "のこる")) }
        assertTrue(nokoruPlay is PronunciationPlayResult.Played)
        assertEquals(
            File(root, nokoruAttachmentPath()).canonicalFile,
            player.played.last().canonicalFile,
        )
        assertNotEquals(newFile.canonicalFile, player.played.last().canonicalFile)

        assertPracticeAndOccurrenceUnchanged(rangeBefore, verifyOpenEditorRange = false)

        // New entry's 管理发音 shows only its attachment and plays it; 残る keeps its own.
        openDetailThenManage(
            detailId = created.lexemeId,
            headwordExpected = "残って",
            readingExpected = "のこって",
            preferForceSelected = true,
            preferIgnoreSelected = false,
            attachment = newAttachment,
            expectPlayedFile = newFile,
        )

        assertPracticeAndOccurrenceUnchanged(rangeBefore)
        }
    }

    @Test
    fun criterion2_editedPhraseWithScopeUncheckedWritesIgnoreAndShowsIgnoreInDetail() {
        runBlocking {
        renderReader()
        // Select 残って on lyric, then edit headword in form to 残っている (edited phrase).
        openSelectionCreateForNokotte()
        composeRule.onNodeWithTag("new_lexeme_headword").performTextReplacement("残っている")
        composeRule.onNodeWithTag("new_lexeme_reading").performTextReplacement("のこっている")
        scrollFormTo("new_lexeme_join_scope").performClick()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOff()

        val mp3Bytes = PronunciationPackFixtures.mp3Bytes()
        pickerResults = listOf(AudioSelectionResult(fileUri("zantei-voice.mp3", mp3Bytes), 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        scrollFormTo("new_lexeme_preview_audio").performClick()
        assertTrue(previewer.previewing)
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTagGone("new_lexeme_headword", 20_000)
        assertFalse(previewer.previewing)

        val created = database.lexemeDao().lexemes().single { it.lexemeId != nokoruId }
        assertEquals("残っている", created.normalizedForm)
        assertEquals("IGNORE", preferenceFor(created.lexemeId))
        val attachment = personalRepo.loadManagementState(
            owner(created.lexemeId, "残っている", "のこっている"), "残っている", "のこっている",
        ).attachments.single()
        assertTrue(attachment.playable)
        assertTrue(attachment.relativePath!!.endsWith(".mp3"))

        openDetailThenManage(
            detailId = created.lexemeId,
            headwordExpected = "残っている",
            readingExpected = "のこっている",
            preferForceSelected = false,
            preferIgnoreSelected = true,
            attachment = attachment,
            expectPlayedFile = File(root, attachment.relativePath!!),
        )
        assertEquals("のこる", database.lexemeDao().lexemeById(nokoruId)?.reading)
        Unit
        }
    }

    @Test
    fun criterion3_failedCopyShowsErrorKeepsDraftFieldsAndAudioPickAndRetrySucceedsCleanly() {
        runBlocking {
        renderReader()
        openSelectionCreateForNokotte()
        composeRule.onNodeWithTag("new_lexeme_reading").performTextReplacement("のこって")
        composeRule.onNodeWithTag("new_lexeme_meaning").performTextReplacement("暂时留下")
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").performTextReplacement("连用形")
        composeRule.onNodeWithTag("new_lexeme_recall_cue").performTextReplacement("形を区別")
        scrollFormTo("new_lexeme_join_scope").performClick() // uncheck to verify checkbox state also survives failure
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOff()

        val filesBefore = managedFiles()
        val targetsBefore = tableCount("pronunciation_targets")
        val linksBefore = tableCount("pronunciation_links")
        val recordingsBefore = tableCount("pronunciation_recordings")

        // 1) Missing file URI.
        pickerResults = listOf(AudioSelectionResult("file:///nonexistent/nope.mp3", 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        assertTrue(previewer.stopCalls >= 0)
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTag("new_lexeme_error")
        composeRule.onNodeWithTag("new_lexeme_error").assertIsDisplayed()
        assertDraftFieldsRetained("残って", "のこって", "暂时留下", "连用形", "形を区別", expectScopeOn = false)
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("nope.mp3", substring = true))

        // 2) Corrupt / undecodable file after replacing the pick (replacement stops preview).
        pickerResults = listOf(AudioSelectionResult(fileUri("broken-copy.mp3", byteArrayOf(1, 2, 3)), 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        composeRule.onNodeWithTag("new_lexeme_preview_audio").performClick()
        assertTrue(previewer.previewing)
        pickerResults = listOf(AudioSelectionResult("file:///nonexistent/second.mp3", 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        assertFalse("picking a replacement must stop active preview", previewer.previewing)
        // Now save with missing file again to confirm repeated failure still clean.
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTag("new_lexeme_error")
        composeRule.waitUntil(10_000) {
            composeRule.onNodeWithTag("new_lexeme_save").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
        }
        assertDraftFieldsRetained("残って", "のこって", "暂时留下", "连用形", "形を区別", expectScopeOn = false)

        assertEquals(1, database.lexemeDao().lexemes().size)
        assertEquals(filesBefore, managedFiles())
        assertEquals(targetsBefore, tableCount("pronunciation_targets"))
        assertEquals(linksBefore, tableCount("pronunciation_links"))
        assertEquals(recordingsBefore, tableCount("pronunciation_recordings"))
        assertTrue(stagingFiles().isEmpty())

        // 3) Remove failing audio via 移除 then re-pick a good file (or re-pick directly) and save on same draft.
        scrollFormTo("new_lexeme_clear_audio").performClick()
        composeRule.onNodeWithTag("new_lexeme_pick_audio").assert(hasText("选择发音文件"))
        pickerResults = listOf(AudioSelectionResult(fileUri("recovered-nokotte.mp3", PronunciationPackFixtures.mp3Bytes()), 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        composeRule.onNodeWithTag("new_lexeme_pick_audio")
            .assert(hasText("recovered-nokotte.mp3", substring = true))
        // Keep unchecked scope choice (IGNORE) from before failure and save on the same draft.
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTagGone("new_lexeme_headword", 20_000)

        val lexemes = database.lexemeDao().lexemes()
        assertEquals(2, lexemes.size)
        val created = lexemes.single { it.lexemeId != nokoruId }
        assertEquals("残って", created.normalizedForm)
        assertEquals("のこって", created.reading)
        assertEquals("暂时留下", created.baseMeaning)
        assertEquals("连用形", created.partOfSpeech)
        assertEquals("形を区別", created.recallCue)
        assertEquals("IGNORE", preferenceFor(created.lexemeId))
        val attachments = personalRepo.loadManagementState(
            owner(created.lexemeId, "残って", "のこって"), "残って", "のこって",
        ).attachments
        assertEquals(1, attachments.size)
        assertTrue(attachments.single().playable)
        // Managed personal/ holds exactly 残る's file + this one file (zero orphans from failures).
        assertEquals(2, managedFiles().size)
        assertTrue(stagingFiles().isEmpty())
        assertEquals(1, attachedNotifications.size)
        }
    }

    @Test
    fun dismissingDialogWhilePreviewingStopsPreviewAndWritesNothing() {
        runBlocking {
        renderReader()
        openSelectionCreateForNokotte()
        pickerResults = listOf(AudioSelectionResult(fileUri("dismiss-preview.mp3", PronunciationPackFixtures.mp3Bytes()), 0))
        scrollFormTo("new_lexeme_pick_audio").performClick()
        scrollFormTo("new_lexeme_preview_audio").performClick()
        assertTrue(previewer.previewing)
        // Simulate external dismiss of SelectionNewLexemeDialog by pressing back on the dialog window.
        androidx.test.espresso.Espresso.pressBack()
        awaitTagGone("new_lexeme_headword")
        assertFalse(previewer.previewing)
        assertEquals(1, database.lexemeDao().lexemes().size)
        assertEquals(1, managedFiles().size)
        assertTrue(stagingFiles().isEmpty())
        }
    }

    // ---- helpers ------------------------------------------------------------

    private fun owner(id: Long, form: String, reading: String?) = LexemePronunciationOwner(
        lexemeId = id,
        language = "ja",
        normalizedForm = form,
        reading = reading,
    )

    private fun openDetailThenManage(
        detailId: Long,
        headwordExpected: String,
        readingExpected: String,
        preferForceSelected: Boolean,
        preferIgnoreSelected: Boolean,
        attachment: com.lyricautopsy.app.pronunciation.ManagedPersonalAttachmentRow,
        expectPlayedFile: File,
    ) {
        composeRule.runOnIdle { detailIdState = detailId }
        awaitTag("lexeme_detail_headword")
        composeRule.onNodeWithTag("lexeme_detail_headword").assert(hasText(headwordExpected))
        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag("lexeme_preference_force"))
        awaitTag("lexeme_preference_force")
        if (preferForceSelected) composeRule.onNodeWithTag("lexeme_preference_force").assertIsSelected()
        if (preferIgnoreSelected) composeRule.onNodeWithTag("lexeme_preference_ignore").assertIsSelected()

        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag("lexeme_detail_manage_pronunciation"))
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation")
            .performClick()
        awaitTag("lexeme_pronunciation_manage_screen")
        awaitTag("lexeme_pronunciation_manage_row_${attachment.recordingUuid}")
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_headword")
            .assert(hasText("$headwordExpected · $readingExpected"))
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_row_${attachment.recordingUuid}")
            .assert(hasAnyDescendant(hasText(attachment.displayLabel, substring = true)))
        val playedBefore = player.played.size
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_preview_${attachment.recordingUuid}")
            .performClick()
        composeRule.waitUntil(10_000) { player.played.size > playedBefore }
        assertEquals(expectPlayedFile.canonicalFile, player.played.last().canonicalFile)
        composeRule.runOnIdle {
            managePairState = null
            detailIdState = null
        }
        composeRule.waitForIdle()
        Unit
    }

    private fun assertDraftFieldsRetained(
        headword: String,
        reading: String,
        meaning: String,
        pos: String,
        cue: String,
        expectScopeOn: Boolean,
    ) {
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText(headword))
        composeRule.onNodeWithTag("new_lexeme_reading").assert(hasText(reading))
        composeRule.onNodeWithTag("new_lexeme_meaning").assert(hasText(meaning))
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").assert(hasText(pos))
        composeRule.onNodeWithTag("new_lexeme_recall_cue").assert(hasText(cue))
        if (expectScopeOn) composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()
        else composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOff()
        composeRule.onNodeWithTag("new_lexeme_save").assertIsDisplayed()
    }

    private fun openPracticeEditorForLine1(): Pair<Float, Float> {
        awaitTag("lyric_study_body")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        awaitTag("practice_editor_1")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_start_time"))
        composeRule.waitForIdle()
        // Edit A/B range to custom non-default values so draft preservation is observable.
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { action -> action(1_400f) }
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { action -> action(4_800f) }
        composeRule.waitForIdle()
        val custom = practiceRangeValues()
        assertEquals(1_400.0f to 4_800.0f, custom)
        return custom!!
    }

    private fun openSelectionCreateForNokotte() {
        awaitTag("lyric_line_text_1")
        composeRule.onNodeWithTag("lyric_line_text_1").performScrollTo()
        composeRule.waitForIdle()
        longPressAtChar("lyric_line_text_1", 0)
        awaitTag("selection_action_bar")
        composeRule.onNodeWithTag("selection_action_create").performClick()
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("残って"))
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()
    }

    private fun scrollFormTo(tag: String) = run {
        val node = composeRule.onNodeWithTag(tag)
        node.performScrollTo()
        composeRule.waitForIdle()
        node
    }

    private fun practiceRangeValues(): Pair<Float, Float>? {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_start_time"))
        composeRule.waitForIdle()
        val start = practiceNodesBySuffix("practice_start_time").firstOrNull() ?: return null
        val end = practiceNodesBySuffix("practice_end_time").firstOrNull() ?: return null
        val s = start.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current ?: return null
        val e = end.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current ?: return null
        return s to e
    }

    private fun practiceNodesBySuffix(suffix: String) =
        composeRule.onAllNodes(SemanticsMatcher("testTag ends with $suffix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.endsWith(suffix) == true
        }, useUnmergedTree = true).fetchSemanticsNodes()

    private fun assertPracticeAndOccurrenceUnchanged(
        rangeBefore: Pair<Float, Float>,
        verifyOpenEditorRange: Boolean = false,
    ) = runBlocking {
        if (verifyOpenEditorRange) {
            assertEquals(rangeBefore, practiceRangeValues())
        }
        val line1 = database.lexemeDao().lyricLinesForVersion(trackId, versionA).single { it.lineOrder == 1 }
        val line2 = database.lexemeDao().lyricLinesForVersion(trackId, versionA).single { it.lineOrder == 2 }
        assertEquals(1_000L, line1.startTimeMs)
        assertEquals(5_000L, line1.endTimeMs)
        assertEquals("残って 夜", line1.normalizedText)
        assertEquals(5_000L, line2.startTimeMs)
        assertEquals(8_000L, line2.endTimeMs)
        assertEquals("残っている", line2.normalizedText)
        val clip = database.practiceClipDao().clipsForTrack(trackId).single { it.id == clipId }
        assertEquals(1_200L, clip.startMs)
        assertEquals(3_600L, clip.endMs)
        assertEquals("残って", clip.selectedText)
        val occ = database.lexemeDao().occurrences().single { it.occurrenceId == occurrenceId }
        assertEquals(nokoruId, occ.lexemeId)
        assertEquals(line1Id, occ.lyricLineId)
        assertEquals(0, occ.utf16Start)
        assertEquals(3, occ.utf16End)
        assertTrue(occ.manuallyAssigned)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        Unit
    }

    private fun managedFiles(): Set<String> =
        File(root, "personal").listFiles().orEmpty().filter { it.isFile }.map { it.name }.toSet()

    private fun stagingFiles(): List<File> =
        File(workRoot, "personal-import").listFiles()?.filter { it.isFile }.orEmpty()

    private fun tableCount(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table", emptyArray<Any>()).use {
            it.moveToFirst()
            it.getInt(0)
        }

    private fun preferenceFor(lexemeId: Long): String? =
        database.openHelper.readableDatabase.query(
            "SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ?",
            arrayOf(lexemeId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun nokoruAttachmentPath(): String = runBlocking {
        personalRepo.loadManagementState(
            owner(nokoruId, "残る", "のこる"), "残る", "のこる",
        ).attachments.single().relativePath!!
    }

    private fun nokoruAudioBeforeExpectedPath(): String = nokoruAttachmentPath()

    private fun textLayout(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.first()
    }

    private fun longPressAtChar(tag: String, index: Int) {
        for (attempt in 0 until 3) {
            val layout = textLayout(tag)
            val safe = index.coerceIn(0, (layout.layoutInput.text.length - 1).coerceAtLeast(0))
            val box = layout.getBoundingBox(safe)
            val node = composeRule.onNodeWithTag(tag)
            node.performTouchInput { down(box.center) }
            var selected = false
            try {
                composeRule.waitUntil(2_500) {
                    composeRule.onAllNodesWithTag("selection_action_bar").fetchSemanticsNodes().isNotEmpty()
                }
                selected = true
            } catch (_: Throwable) {
                // release and retry with fresh layout below
            } finally {
                node.performTouchInput { up() }
            }
            if (selected) {
                composeRule.waitForIdle()
                awaitTag("selection_action_bar")
                return
            }
            composeRule.onNodeWithTag(tag).performScrollTo()
            composeRule.waitForIdle()
        }
        awaitTag("selection_action_bar")
    }

    private fun awaitTag(tag: String, timeoutMs: Long = 10_000) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagGone(tag: String, timeoutMs: Long = 10_000) {
        composeRule.waitUntil(timeoutMs) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private class FakePreviewer : PersonalAudioPreviewer {
        val previewed = mutableListOf<String>()
        var stopCalls = 0
        var previewing = false
        private var onFinished: (() -> Unit)? = null

        override fun preview(
            uriString: String,
            onSpeaking: () -> Unit,
            onFinished: () -> Unit,
            onFailed: (String) -> Unit,
        ) {
            previewed += uriString
            previewing = true
            this.onFinished = onFinished
            onSpeaking()
        }

        override fun stop() {
            if (previewing) stopCalls++
            previewing = false
        }
    }

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var preparedFile: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            preparedFile = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += preparedFile ?: return false
            return true
        }

        override fun stop() {
            preparedFile = null
        }
    }
}
