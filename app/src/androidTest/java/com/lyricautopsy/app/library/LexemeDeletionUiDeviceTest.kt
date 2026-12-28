package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.lexicon.RoomLexemeDeletionRepository
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 09 · Storyboard A 04/A 05 journeys over real Room v16 and the real
 * lexeme detail screen: open 删除自建词条 from the detail overflow, inspect all
 * counts/personal/history/audio, cancel without writes, select a successor
 * without moving links, confirm destructive unlink-all, create a new peer from
 * the reassignment flow, and refresh a stale preview without writing.
 */
@RunWith(AndroidJUnit4::class)
class LexemeDeletionUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var library: RoomLexemeLibraryRepository
    private lateinit var deletion: RoomLexemeDeletionRepository
    private lateinit var userContent: UserContentRepositoryImpl
    private lateinit var root: File
    private var uuidCounter = 0

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        root = File(context.cacheDir, "t09-ui-root-${System.nanoTime()}").apply { mkdirs() }
        uuidCounter = 0
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter += 1
                "t09-ui-uuid-$uuidCounter"
            },
        )
        deletion = RoomLexemeDeletionRepository(database, managedFileRoot = root)
        userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
    }

    @After
    fun cleanUp() {
        database.close()
        root.deleteRecursively()
    }

    @Test
    fun detailFlowShowsImpactRequiresSuccessorAndUnlinksAfterCancelThenConfirm() = runBlocking {
        val fixture = seedUiFixture(withPeer = true)
        val peerId = requireNotNull(fixture.peerId)
        val closed = AtomicBoolean(false)
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = fixture.sourceId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = userContent,
                    studyRepository = RoomStudyPreferenceRepository(database),
                    now = 2_000L,
                    lexemeLibraryRepository = library,
                    lexemeDeletionRepository = deletion,
                    close = { closed.set(true) },
                )
            }
        }

        awaitTag("lexeme_detail_more")
        click("lexeme_detail_more")
        awaitTag("lexeme_detail_delete")
        click("lexeme_detail_delete")
        awaitTag("deletion_screen")
        awaitTag("deletion_occurrence_count")
        composeRule.onNodeWithTag("deletion_occurrence_count")
            .assertTextContains("受影响歌曲 1 首 · 歌词位置 3 处")
        composeRule.onNodeWithTag("deletion_version_breakdown")
            .assertTextContains("当前版本 2 处 · 非当前版本 1 处")
        composeRule.onNodeWithTag("deletion_song_${fixture.trackId}")
            .assertTextContains("夕暮れの駅", substring = true)
        composeRule.onNodeWithTag("deletion_song_${fixture.trackId}")
            .assertTextContains("非当前版本 · 旧版", substring = true)
        composeRule.onNodeWithTag("deletion_song_${fixture.trackId}")
            .assertTextContains("当前版本 · 主歌词", substring = true)
        composeRule.onNodeWithTag("deletion_clips_summary")
            .assertTextContains("精听片段 1 个将保留", substring = true)
        composeRule.onNodeWithTag("deletion_personal_note")
            .assertTextContains("笔记：第一处笔记")
        composeRule.onNodeWithTag("deletion_personal_tags")
            .assertTextContains("标签：jlpt")
        composeRule.onNodeWithTag("deletion_personal_familiarity")
            .assertTextContains("熟悉度：学习中")
        composeRule.onNodeWithTag("deletion_history_summary")
            .assertTextContains("复习历史：1 次记录", substring = true)
        composeRule.onNodeWithTag("deletion_audio_summary")
            .assertTextContains("无其它引用的个人录音 1 个将在提交后清理", substring = true)
        composeRule.onNodeWithTag("deletion_default_required")
            .assertTextContains("删除前必须选择继任者", substring = true)
        composeRule.onNodeWithTag("deletion_commit").assertIsNotEnabled()

        // Cancel from the preview: no changes and detail stays open.
        val beforeCancel = snapshotCore()
        click("deletion_back")
        awaitTagGone("deletion_screen")
        assertFalse(closed.get())
        assertEquals(beforeCancel, snapshotCore())
        assertTrue(File(root, "personal/sole.mp3").isFile)

        // Reopen, choose only the successor: no link moves and no plan selected yet.
        click("lexeme_detail_more")
        awaitTag("lexeme_detail_delete")
        click("lexeme_detail_delete")
        awaitTag("deletion_screen")
        awaitTag("deletion_successor_$peerId")
        scrollClick("deletion_successor_$peerId")
        composeRule.onNodeWithTag("deletion_commit").assertIsNotEnabled()
        assertEquals(fixture.sourceId, occurrence(fixture.activeSecondOccurrenceId).lexemeId)
        assertEquals(beforeCancel, snapshotCore())

        // Choose explicit unlink-all, then cancel the destructive confirmation.
        scrollClick("deletion_plan_unlink")
        composeRule.onNodeWithTag("deletion_commit")
            .assertIsEnabled()
            .assertTextContains("解除全部歌词关联并删除")
        click("deletion_commit")
        awaitTag("deletion_confirm_dialog")
        composeRule.onNodeWithTag("deletion_confirm_title").assertTextContains("确认删除自建词条")
        composeRule.onNodeWithTag("deletion_confirm_occurrences")
            .assertTextContains("受影响歌词位置：3 处（当前版本 2 · 非当前版本 1）")
        composeRule.onNodeWithTag("deletion_confirm_plan")
            .assertTextContains("解除全部歌词关联；原句、翻译、时间与精听片段保留。")
        composeRule.onNodeWithTag("deletion_confirm_default")
            .assertTextContains("默认匹配词条转移给「生 · せい」。")
        composeRule.onNodeWithTag("deletion_confirm_personal")
            .assertTextContains("个人数据", substring = true)
        click("deletion_confirm_cancel")
        awaitTagGone("deletion_confirm_dialog")
        assertEquals(beforeCancel, snapshotCore())

        // Confirm: deletion, default transfer and explicit unlinking commit together.
        click("deletion_commit")
        awaitTag("deletion_confirm_dialog")
        click("deletion_confirm_apply")
        composeRule.waitUntil(TIMEOUT) { closed.get() }
        awaitTagGone("deletion_screen")
        assertNull(database.lexemeDao().lexemeById(fixture.sourceId))
        assertEquals(1, database.lexemeDao().lexemeById(peerId)?.recognitionDefault)
        assertEquals(peerId, database.lexemeDao().findLexeme("ja", "生")?.lexemeId)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(0, database.lexemeDao().occurrences().count { it.lexemeId == fixture.sourceId })
        assertEquals(0, database.lexemeDao().occurrences().count { it.lexemeId == peerId })
        val clipAfter = database.practiceClipDao().clipsForTrack(fixture.trackId).single()
        assertNull(clipAfter.occurrenceId)
        assertEquals(1_200L, clipAfter.startMs)
        assertEquals(2_400L, clipAfter.endMs)
        assertTrue(database.lexemeDao().lyricLinesForVersion(fixture.trackId, fixture.versionUuid).first().normalizedText == "生の音に、生を感じる")
        assertTrue(database.lexemeDao().lyricLinesForVersion(fixture.trackId, fixture.inactiveVersionUuid).first().normalizedText == "生を見る")
        assertEquals("仍然保留", database.userContentDao().content(peerId)?.note)
        assertNull(database.userContentDao().content(fixture.sourceId))
        assertFalse(File(root, "personal/sole.mp3").exists())
        assertTrue(File(root, "personal/shared.mp3").isFile)
        assertTrue(File(root, "packs/ja/gen/pack.mp3").isFile)
        assertTrue(File(root, "personal/unrelated.mp3").isFile)
    }

    @Test
    fun reassignFlowCreatesNewPeerMovesEveryOccurrenceAndKeepsClip() = runBlocking {
        val fixture = seedUiFixture(withPeer = false)
        val closed = AtomicBoolean(false)
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = fixture.sourceId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = userContent,
                    studyRepository = RoomStudyPreferenceRepository(database),
                    now = 2_000L,
                    lexemeLibraryRepository = library,
                    lexemeDeletionRepository = deletion,
                    close = { closed.set(true) },
                )
            }
        }
        awaitTag("lexeme_detail_more")
        click("lexeme_detail_more")
        awaitTag("lexeme_detail_delete")
        click("lexeme_detail_delete")
        awaitTag("deletion_screen")
        awaitTag("deletion_default_info")
        composeRule.onNodeWithTag("deletion_default_info")
            .assertTextContains("唯一条目", substring = true)

        scrollClick("deletion_plan_reassign")
        awaitTag("deletion_reassign_no_peers")
        scrollClick("deletion_new_reassign_peer")
        awaitTag("deletion_new_peer_title")
        composeRule.onNodeWithTag("deletion_new_peer_reading").performTextInput("せい")
        composeRule.onNodeWithTag("deletion_new_peer_meaning").performTextInput("新义")
        scrollClick("deletion_new_peer_save")
        awaitTagGone("deletion_new_peer_title")
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.lexemeDao().lexemesForHeadword("ja", "生").size == 2 }
        }
        val newPeer = database.lexemeDao().lexemesForHeadword("ja", "生")
            .single { it.lexemeId != fixture.sourceId }
        assertTrue(newPeer.learnerCreated)
        assertEquals("せい", newPeer.reading)
        assertEquals("新义", newPeer.baseMeaning)
        assertNull(newPeer.recognitionDefault)
        awaitTag("deletion_status")
        composeRule.onNodeWithTag("deletion_status").assertTextContains("已新建同名词条")
        awaitTag("deletion_successor_${newPeer.lexemeId}")
        composeRule.onNodeWithTag("deletion_commit").assertIsNotEnabled()
        // Auto-selected reassignment target is shown, but a required successor is still missing.
        awaitTag("deletion_reassign_${newPeer.lexemeId}")
        scrollClick("deletion_successor_${newPeer.lexemeId}")
        composeRule.onNodeWithTag("deletion_commit")
            .assertIsEnabled()
            .assertTextContains("改关联到「せい」并删除")
        click("deletion_commit")
        awaitTag("deletion_confirm_dialog")
        composeRule.onNodeWithTag("deletion_confirm_plan")
            .assertTextContains("全部歌词关联改到「生 · せい」", substring = true)
        click("deletion_confirm_apply")
        composeRule.waitUntil(TIMEOUT) { closed.get() }
        awaitTagGone("deletion_screen")

        assertNull(database.lexemeDao().lexemeById(fixture.sourceId))
        assertEquals(1, database.lexemeDao().lexemeById(newPeer.lexemeId)?.recognitionDefault)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        val moved = database.lexemeDao().occurrences().filter {
            it.occurrenceId in fixture.sourceOccurrenceIds
        }
        assertEquals(3, moved.size)
        assertTrue(moved.all { it.lexemeId == newPeer.lexemeId && it.manuallyAssigned })
        val second = occurrence(fixture.activeSecondOccurrenceId)
        assertEquals(newPeer.lexemeId, second.lexemeId)
        assertEquals(5, second.utf16Start)
        assertEquals(6, second.utf16End)
        assertEquals("生", second.surface)
        val clip = database.practiceClipDao().clipsForTrack(fixture.trackId).single()
        assertEquals(fixture.activeSecondOccurrenceId, clip.occurrenceId)
        assertEquals(1_200L, clip.startMs)
        assertEquals(2_400L, clip.endMs)
        assertEquals(
            "从真实的声音里，感受生命。",
            database.lexemeDao().lyricLinesForVersion(fixture.trackId, fixture.versionUuid).first().translationText,
        )
    }

    @Test
    fun staleImpactAfterConfirmReloadsPreviewAndWritesNothing() = runBlocking {
        val fixture = seedUiFixture(withPeer = true)
        val peerId = requireNotNull(fixture.peerId)
        val closed = AtomicBoolean(false)
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = fixture.sourceId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = userContent,
                    studyRepository = RoomStudyPreferenceRepository(database),
                    now = 2_000L,
                    lexemeLibraryRepository = library,
                    lexemeDeletionRepository = deletion,
                    close = { closed.set(true) },
                )
            }
        }
        awaitTag("lexeme_detail_more")
        click("lexeme_detail_more")
        awaitTag("lexeme_detail_delete")
        click("lexeme_detail_delete")
        awaitTag("deletion_screen")
        awaitTag("deletion_successor_$peerId")
        scrollClick("deletion_successor_$peerId")
        scrollClick("deletion_plan_unlink")
        click("deletion_commit")
        awaitTag("deletion_confirm_dialog")

        // Impact changes while the confirmation is open: adding an occurrence invalidates it.
        val line = database.lexemeDao().lyricLinesForVersion(fixture.trackId, fixture.versionUuid).first()
        val extra = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = fixture.sourceId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "音",
                    utf16Start = 2,
                    utf16End = 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 99L,
                ),
            ),
        ).single()
        click("deletion_confirm_apply")
        awaitTagGone("deletion_confirm_dialog")
        awaitTag("deletion_status")
        composeRule.onNodeWithTag("deletion_status")
            .assertTextContains("删除影响范围已变化", substring = true)
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.lexemeDao().lexemeById(fixture.sourceId) != null }
        }
        // Reloaded preview shows the added occurrence and keeps the source intact.
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag("deletion_occurrence_$extra")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("deletion_occurrence_count")
            .assertTextContains("歌词位置 4 处", substring = true)
        assertFalse(closed.get())
        assertEquals(1, database.lexemeDao().lexemeById(fixture.sourceId)?.recognitionDefault)
        assertNull(database.lexemeDao().lexemeById(peerId)?.recognitionDefault)
        assertEquals(fixture.sourceId, occurrence(fixture.activeSecondOccurrenceId).lexemeId)
        assertTrue(File(root, "personal/sole.mp3").isFile)
        click("deletion_back")
        awaitTagGone("deletion_screen")
        assertFalse(closed.get())
    }

    // --- fixture and UI helpers --------------------------------------------

    private data class UiFixture(
        val trackId: Long,
        val versionUuid: String,
        val inactiveVersionUuid: String,
        val lineId: Long,
        val sourceId: Long,
        val peerId: Long?,
        val activeFirstOccurrenceId: Long,
        val activeSecondOccurrenceId: Long,
        val inactiveOccurrenceId: Long,
        val clipId: Long,
    ) {
        val sourceOccurrenceIds: Set<Long> = setOf(
            activeFirstOccurrenceId,
            activeSecondOccurrenceId,
            inactiveOccurrenceId,
        )
    }

    private suspend fun seedUiFixture(withPeer: Boolean): UiFixture {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t09-ui-song-${System.nanoTime()}",
                title = "夕暮れの駅",
                artist = "青葉 航",
                durationMs = 40_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-ui-song",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.lyricVersionDao().rename(trackId, versionUuid, "主歌词")
        val lineText = "生の音に、生を感じる"
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]$lineText",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = lineText,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|$lineText|1",
                    translationText = "从真实的声音里，感受生命。",
                    translationRow = 2,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
        val inactiveVersion = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "旧版",
            primaryLanguage = "ja",
            createdAt = 50L,
        ).versionUuid
        val inactiveText = "生を見る"
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            inactiveVersion,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = inactiveVersion,
                    lineOrder = 1,
                    rawStartTimeMs = 5_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:05.00]$inactiveText",
                    startTimeMs = 5_000L,
                    endTimeMs = 7_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = inactiveText,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|$inactiveText|1",
                    translationText = "看见生命",
                ),
            ),
        )
        val inactiveLine = database.lexemeDao().lyricLinesForVersion(trackId, inactiveVersion).single()

        val source = library.create(
            NewLexemeDraft(
                language = "ja",
                headword = "生",
                meaning = "生的；未经加工的",
                writtenReading = "なま",
                includeInStudyScope = true,
            ),
        ) as LexemeCreationOutcome.Created
        val peerId = if (withPeer) {
            val peer = library.create(
                NewLexemeDraft(
                    language = "ja",
                    headword = "生",
                    meaning = "生命；人生",
                    writtenReading = "せい",
                    includeInStudyScope = true,
                ),
            ) as LexemeCreationOutcome.Created
            peer.lexemeId
        } else {
            null
        }
        val ids = database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                ),
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 5,
                    utf16End = 6,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 10L,
                    manuallyAssigned = true,
                ),
                OccurrenceEntity(
                    lexemeId = source.lexemeId,
                    lyricLineId = inactiveLine.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = "生的；未经加工的",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 11L,
                ),
            ),
        )
        val clipId = database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t09-ui-clip-${System.nanoTime()}",
                trackId = trackId,
                sourceVersionUuid = versionUuid,
                lyricLineId = line.lyricLineId,
                lineKey = line.lineKey,
                lineOrder = 1,
                contextText = line.normalizedText,
                occurrenceId = ids[1],
                utf16Start = 5,
                utf16End = 6,
                selectedText = "生",
                name = "第二处 生",
                startMs = 1_200L,
                endMs = 2_400L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = 20L,
            ),
        )
        userContent.setNote(source.lexemeId, "第一处笔记")
        userContent.setFamiliarity(source.lexemeId, Familiarity.LEARNING)
        userContent.addTag(source.lexemeId, "jlpt")
        userContent.setOverride(source.lexemeId, UserOverrideField.MEANING, "纠正释义")
        database.studyScopeDao().upsertPreference(source.lexemeId, "FORCE")
        database.reviewRecordingDao().record(
            event = ReviewEventEntity(
                externalUuid = "t09-ui-event-src-${System.nanoTime()}",
                lexemeId = source.lexemeId,
                initialRating = ReviewRating.KNOW.storageKey,
                finalRating = ReviewRating.KNOW.storageKey,
                wasRerated = false,
                detailOpened = true,
                occurredAt = 100L,
                responseTimeMs = null,
                schedulerVersion = "t09-ui",
            ),
            state = ReviewStateEntity(
                lexemeId = source.lexemeId,
                lastRating = ReviewRating.KNOW.storageKey,
                lastReviewedAt = 100L,
                dueAt = 86_400_100L,
                reviewCount = 0,
                updatedAt = 100L,
            ),
        )
        peerId?.let { id ->
            userContent.setNote(id, "仍然保留")
            database.studyScopeDao().upsertPreference(id, "IGNORE")
        }
        // Audio: pack + shared personal + sole personal; peer shares rec-shared.
        val packDao = database.pronunciationPackDao()
        packDao.insertPack(
            com.lyricautopsy.app.data.PronunciationPackEntity(
                packUuid = "ui-pack-1",
                language = "ja",
                packageId = "ui-pkg-ja",
                version = "1.0",
                displayName = "日语基础包",
                enabled = true,
                priority = 0,
                generation = "gen",
            ),
        )
        packDao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = "ui-rec-pack",
                    packUuid = "ui-pack-1",
                    sourceId = "ui-pack-src",
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "标准发音",
                    sourceOrder = 0,
                    contentSha256 = "sha",
                    byteSize = 3,
                    durationMs = 500L,
                    relativePath = "packs/ja/gen/pack.mp3",
                ),
                PronunciationRecordingEntity(
                    recordingUuid = "ui-rec-shared",
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "分享录音",
                    sourceOrder = 0,
                    contentSha256 = "sha2",
                    byteSize = 3,
                    durationMs = 600L,
                    relativePath = "personal/shared.mp3",
                ),
                PronunciationRecordingEntity(
                    recordingUuid = "ui-rec-sole",
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "生",
                    readingKey = "なま",
                    label = "独用录音",
                    sourceOrder = 1,
                    contentSha256 = "sha3",
                    byteSize = 3,
                    durationMs = 700L,
                    relativePath = "personal/sole.mp3",
                ),
            ),
        )
        ExecHelper.exec(
            database,
            "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, normalizedForm, displayForm, flagged, readingNote) " +
                "VALUES (${source.lexemeId}, NULL, 'ja', '生', '生', 1, 'nama')",
        )
        val sourceTargetId = ExecHelper.long(
            database,
            "SELECT id FROM pronunciation_targets WHERE lexemeId = ${source.lexemeId}",
        )
        insertLink(sourceTargetId, "ui-rec-shared", "PERSONAL", "我选的", 0, 1)
        insertLink(sourceTargetId, "ui-rec-sole", "PERSONAL", null, 1, null)
        insertLink(sourceTargetId, "ui-rec-pack", "AUTO_STAR", null, 2, null)
        peerId?.let { id ->
            ExecHelper.exec(
                database,
                "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, normalizedForm, displayForm, flagged, readingNote) " +
                    "VALUES ($id, NULL, 'ja', '生', '生', 0, NULL)",
            )
            val peerTargetId = ExecHelper.long(
                database,
                "SELECT id FROM pronunciation_targets WHERE lexemeId = $id",
            )
            insertLink(peerTargetId, "ui-rec-shared", "PERSONAL", "同行共享", 0, 1)
        }
        ExecHelper.exec(
            database,
            "INSERT INTO pending_pronunciations (requestUuid, language, selectedText, lexemeId, trackExternalUuid, versionUuid, lineKey, contextText, createdAt) " +
                "VALUES ('ui-req-1', 'ja', '生', ${source.lexemeId}, 't09-ui-song', '$versionUuid', '${line.lineKey}', '${line.normalizedText}', 500)",
        )
        File(root, "personal/shared.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 1, 1))
        }
        File(root, "personal/sole.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(2, 2, 2))
        }
        File(root, "personal/unrelated.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(3, 3, 3))
        }
        File(root, "packs/ja/gen/pack.mp3").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(4, 4, 4))
        }
        return UiFixture(
            trackId = trackId,
            versionUuid = versionUuid,
            inactiveVersionUuid = inactiveVersion,
            lineId = line.lyricLineId,
            sourceId = source.lexemeId,
            peerId = peerId,
            activeFirstOccurrenceId = ids[0],
            activeSecondOccurrenceId = ids[1],
            inactiveOccurrenceId = ids[2],
            clipId = clipId,
        )
    }

    private fun insertLink(
        targetId: Long,
        recordingUuid: String,
        kind: String,
        customLabel: String?,
        sortOrder: Int,
        preferred: Int?,
    ) {
        val labelSql = customLabel?.let { "'$it'" } ?: "NULL"
        val preferredSql = preferred?.toString() ?: "NULL"
        ExecHelper.exec(
            database,
            "INSERT INTO pronunciation_links (targetId, recordingUuid, kind, customLabel, sortOrder, preferred) " +
                "VALUES ($targetId, '$recordingUuid', '$kind', $labelSql, $sortOrder, $preferredSql)",
        )
    }

    private suspend fun occurrence(occurrenceId: Long): OccurrenceEntity =
        database.lexemeDao().occurrences().single { it.occurrenceId == occurrenceId }

    private suspend fun snapshotCore(): Map<String, List<String>> {
        val tables = listOf(
            "tracks", "lyric_versions", "lyric_lines", "lexemes", "occurrences",
            "practice_clips", "review_events", "review_states", "user_lexeme_content",
            "lexeme_study_preferences", "lexeme_tags", "user_overrides", "pronunciation_targets", "pronunciation_links",
            "pronunciation_recordings", "pronunciation_packs", "pending_pronunciations",
        )
        return tables.associateWith { table ->
            val rows = mutableListOf<String>()
            database.openHelper.readableDatabase.query("SELECT * FROM `$table` ORDER BY rowid ASC").use { cursor ->
                while (cursor.moveToNext()) {
                    rows += (0 until cursor.columnCount).joinToString("|") { index ->
                        cursor.getString(index) ?: "<NULL>"
                    }
                }
            }
            rows
        }
    }

    private fun click(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun scrollClick(tag: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagGone(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private object ExecHelper {
        fun exec(db: LyricAutopsyDatabase, sql: String) {
            db.openHelper.writableDatabase.execSQL(sql)
        }

        fun long(db: LyricAutopsyDatabase, sql: String): Long =
            db.openHelper.readableDatabase.query(sql).use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else -1L
            }
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
