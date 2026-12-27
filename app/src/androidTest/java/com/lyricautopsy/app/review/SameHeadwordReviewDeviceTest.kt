package com.lyricautopsy.app.review

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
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
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.study.ScopeApplyOutcome
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.vocabulary.RoomVocabularyMembershipRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.VocabularyMembershipApplyOutcome
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 07 device seam: two 生 lexemes keep independent group eligibility,
 * recall cues, review prompts, provisional/submitted ratings, histories,
 * familiarity, schedules, preferences and backup round-trips.
 */
@RunWith(AndroidJUnit4::class)
class SameHeadwordReviewDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()
    private var scope: CoroutineScope? = null
    private val written = AtomicInteger(0)

    @After
    fun cleanUp() {
        scope?.cancel()
        scope = null
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun groupImportIncludesBothPeersWithoutCreatingLexemesAndPreferencesStayPerPeer() = runBlocking {
        val database = openInMemory()
        val (peerA, peerB) = seedTwoPeers(
            database,
            cueA = "厨房里的用法",
            cueB = null,
        )
        val preview = previewVocabularyImport(
            "headword,language,group\n生,ja,N5\n",
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = false, membership = true),
                mapping = VocabularyColumnMapping(headword = 0, language = 1, group = 2),
                defaultLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertTrue("unexpected blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())

        val membership = RoomVocabularyMembershipRepository(database)
        val plan = membership.plan(preview.validRows)
        assertEquals(1, plan.targetCount)
        assertEquals(1, plan.additions)
        val applied = membership.apply(plan)
        assertTrue(applied is VocabularyMembershipApplyOutcome.Applied)

        // One membership row by language + normalized headword; no extra lexeme or dictionary row.
        assertEquals(2, database.lexemeDao().lexemes().size)
        assertEquals(1, count(database, "vocabulary_memberships"))
        assertEquals(1, count(database, "vocabulary_groups"))
        assertEquals(0, count(database, "vocabulary_entries"))
        assertEquals(0, count(database, "vocabulary_senses"))
        assertEquals(0, count(database, "occurrences"))
        assertEquals(0, count(database, "review_events"))
        assertEquals(0, count(database, "review_states"))
        assertEquals(
            listOf(listOf("ja", "n5", "生")),
            rows(database, "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships"),
        )

        // Selecting the group makes both matching peers eligible.
        val scopeRepository = RoomLearningScopeRepository(database)
        val loaded = scopeRepository.load("ja")
        assertEquals(2, loaded.groups.first { it.groupKey == "n5" }.encounteredCount)
        val selected = scopeRepository.preview("ja", ScopeMode.SELECTED, setOf("n5"))
        assertEquals(2, selected.proposedTotal)
        assertTrue(scopeRepository.apply(selected) is ScopeApplyOutcome.Applied)

        val preferences = RoomStudyPreferenceRepository(database)
        val review = ReviewRepositoryImpl(database.lexemeDao())
        val detailA = requireNotNull(preferences.observeLexemeDetail(peerA, NOW).first())
        val detailB = requireNotNull(preferences.observeLexemeDetail(peerB, NOW).first())
        assertEquals(StudyPreference.FOLLOW, detailA.preference)
        assertEquals(StudyPreference.FOLLOW, detailB.preference)
        assertTrue(detailA.row.isInScope)
        assertTrue(detailB.row.isInScope)
        assertTrue(detailA.groups.any { it.groupKey == "n5" && it.selected })
        assertTrue(detailB.groups.any { it.groupKey == "n5" && it.selected })
        assertEquals(listOf(peerA, peerB), review.observeLexemeEntries(NOW).first().map { it.lexemeId })
        assertEquals(
            listOf("厨房里的用法", null),
            review.observeLexemeEntries(NOW).first().map { it.recallCue },
        )
        val summarySelected = review.observeLanguageSummaries(NOW).first().single { it.tag == "ja" }
        assertEquals(2, summarySelected.inScope)
        assertEquals(2, summarySelected.newCount)

        // FORCE on one peer, IGNORE on its twin: only the forced peer is reviewable.
        assertTrue(preferences.setPreference(peerA, StudyPreference.FORCE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertTrue(preferences.setPreference(peerB, StudyPreference.IGNORE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerA), review.observeLexemeEntries(NOW).first().map { it.lexemeId })
        assertEquals(1, review.observeLanguageSummaries(NOW).first().single { it.tag == "ja" }.inScope)
        assertEquals(
            listOf(peerA to "FORCE", peerB to "IGNORE"),
            preferenceRows(database),
        )
        // The designated default marker is not chosen by row order or preference.
        assertEquals(peerA, database.lexemeDao().findDesignatedLexeme("ja", "生")?.lexemeId)
        assertEquals(1, requireNotNull(database.lexemeDao().lexemeById(peerA)).recognitionDefault)
        assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recognitionDefault)

        // Swap: the other peer becomes the only eligible one while the default stays put.
        assertTrue(preferences.setPreference(peerA, StudyPreference.IGNORE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertTrue(preferences.setPreference(peerB, StudyPreference.FORCE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerB), review.observeLexemeEntries(NOW).first().map { it.lexemeId })
        assertEquals(peerA, database.lexemeDao().findDesignatedLexeme("ja", "生")?.lexemeId)

        // FOLLOW on A deletes only A's preference row; B keeps FORCE.
        assertTrue(preferences.setPreference(peerA, StudyPreference.FOLLOW) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerB to "FORCE"), preferenceRows(database))
        assertEquals(listOf(peerA, peerB), review.observeLexemeEntries(NOW).first().map { it.lexemeId })

        // FOLLOW + IGNORE under a selected group: only the following peer is included.
        assertTrue(preferences.setPreference(peerB, StudyPreference.IGNORE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerA), review.observeLexemeEntries(NOW).first().map { it.lexemeId })

        // Outside the selected group, FOLLOW excludes both peers; FORCE still includes one.
        val cleared = scopeRepository.preview("ja", ScopeMode.SELECTED, emptySet())
        assertEquals(0, cleared.proposedTotal)
        assertTrue(scopeRepository.apply(cleared) is ScopeApplyOutcome.Applied)
        assertTrue(review.observeLexemeEntries(NOW).first().isEmpty())
        assertTrue(preferences.setPreference(peerA, StudyPreference.FORCE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerA), review.observeLexemeEntries(NOW).first().map { it.lexemeId })
        assertTrue(preferences.setPreference(peerA, StudyPreference.FOLLOW) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertTrue(preferences.setPreference(peerB, StudyPreference.FORCE) is com.lyricautopsy.app.study.StudyPreferenceOutcome.Saved)
        assertEquals(listOf(peerB), review.observeLexemeEntries(NOW).first().map { it.lexemeId })

        // Preferences never touch cues, history or familiarity.
        assertEquals("厨房里的用法", requireNotNull(database.lexemeDao().lexemeById(peerA)).recallCue)
        assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recallCue)
        assertEquals(0, count(database, "review_events"))
        assertEquals(0, count(database, "review_states"))
        assertEquals(0, count(database, "user_lexeme_content"))
    }

    @Test
    fun recallPromptShowsOnlyPromptAndPopulatedCueThenRevealSubmitAndAdvanceIndependently() {
        val database = openInMemory()
        val (peerA, peerB) = runBlocking {
            seedTwoPeers(database, cueA = "厨房里的用法", cueB = null).also { seedSharedLine(database, it.first, it.second) }
        }
        val playback = RecordingPlayback()
        renderReviewHome(database, playback)
        awaitCount("review_count_ja", "到期 0 · 新词 2 · 范围内 2")

        composeRule.onNodeWithTag("review_start_ja").performClick()
        awaitTagText("review_recall_lexeme", "生")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_cue").assertTextEquals("区分提示：厨房里的用法")

        // Before reveal only the prompt, its own cue and the ordinary controls exist.
        val beforeReveal = dumpSemantics()
        val forbidden = listOf(
            "なま", "せい", "生的", "未经加工", "生命", "人生", "名词",
            "读音", "发音", "播放", "试听", "音频", "释义", "词性", "语境", "歌词",
        )
        forbidden.forEach { token ->
            assertFalse(
                "recall prompt leaked '$token': ${beforeReveal.values}",
                beforeReveal.values.any { it.contains(token) },
            )
        }
        assertTrue(beforeReveal.tags.none { tag -> audioOrAnswerTag(tag) })
        assertTrue(beforeReveal.values.any { it.contains("区分提示：厨房里的用法") })
        assertEquals(0, playback.playCalls)

        // Reveal by choosing a provisional rating: nothing is written yet, and it is silent.
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        awaitTag("review_detail_answer")
        composeRule.onNodeWithTag("review_detail_provisional").assertTextEquals("暂定判断：认识")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("生")
        awaitTagText("review_detail_base_meaning", "释义：生的；未经加工的")
        awaitTagText("review_detail_part_of_speech", "词性：名词")
        awaitTagText("review_detail_pronunciation", "读音（假名）：なま")
        awaitTagText("review_detail_recall_cue", "区分提示：厨房里的用法")
        assertEquals(0, playback.playCalls)
        runBlocking {
            assertEquals(0, database.reviewEventDao().count())
            assertEquals(0, database.reviewStateDao().count())
            assertEquals(Familiarity.UNKNOWN, familiarity(database, peerA))
            assertEquals(Familiarity.UNKNOWN, familiarity(database, peerB))
        }

        // Submit only peer A.
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        awaitWritten(1)
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("生")
        composeRule.onNodeWithTag("review_recall_cue").assertDoesNotExist()
        runBlocking {
            val events = database.reviewEventDao().events()
            assertEquals(1, events.size)
            assertEquals(peerA, events.single().lexemeId)
            assertEquals("KNOW", events.single().finalRating)
            val stateA = requireNotNull(database.reviewStateDao().stateFor(peerA))
            assertEquals("KNOW", stateA.lastRating)
            assertEquals(1, stateA.reviewCount)
            assertTrue(stateA.dueAt > stateA.lastReviewedAt)
            assertNull(database.reviewStateDao().stateFor(peerB))
            assertTrue(database.reviewEventDao().eventsForLexeme(peerB).isEmpty())
            // Peer B keeps its own cue, familiarity, preference and default marker.
            assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recallCue)
            assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recognitionDefault)
            assertEquals(Familiarity.UNKNOWN, familiarity(database, peerB))
            assertTrue(preferenceRows(database).isEmpty())
            assertEquals("厨房里的用法", requireNotNull(database.lexemeDao().lexemeById(peerA)).recallCue)
        }
        // The second card is still leak-free and silent.
        val secondCard = dumpSemantics()
        forbidden.forEach { token ->
            assertFalse(
                "second recall card leaked '$token': ${secondCard.values}",
                secondCard.values.any { it.contains(token) },
            )
        }
        assertTrue(secondCard.tags.none { tag -> audioOrAnswerTag(tag) })
        assertEquals(0, playback.playCalls)
    }

    @Test
    fun advancingToOtherPeerShowsItsOwnCueAndBothRatingsStayIndependent() {
        val database = openInMemory()
        val (peerA, peerB) = runBlocking {
            seedTwoPeers(database, cueA = "厨房里的用法", cueB = "正式场合的用法").also {
                seedSharedLine(database, it.first, it.second)
                val content = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
                content.setFamiliarity(it.first, Familiarity.LEARNING)
            }
        }
        val playback = RecordingPlayback()
        renderReviewHome(database, playback)
        awaitCount("review_count_ja", "到期 0 · 新词 2 · 范围内 2")

        composeRule.onNodeWithTag("review_start_ja").performClick()
        awaitTagText("review_recall_cue", "区分提示：厨房里的用法")
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        awaitTagText("review_detail_pronunciation", "读音（假名）：なま")
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        awaitWritten(1)

        // The other 生 comes up with its own cue, not the first peer's.
        awaitTagText("review_recall_cue", "区分提示：正式场合的用法")
        composeRule.onNodeWithTag("review_recall_cue").assertTextEquals("区分提示：正式场合的用法")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("生")
        runBlocking {
            assertNull(database.reviewStateDao().stateFor(peerB))
            assertTrue(database.reviewEventDao().eventsForLexeme(peerB).isEmpty())
            assertEquals(Familiarity.UNKNOWN, familiarity(database, peerB))
        }

        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FORGET)).performClick()
        awaitTagText("review_detail_pronunciation", "读音（假名）：せい")
        awaitTagText("review_detail_base_meaning", "释义：生命；人生")
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        awaitWritten(2)
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")

        runBlocking {
            val events = database.reviewEventDao().events()
            assertEquals(listOf(peerA, peerB), events.map { it.lexemeId })
            assertEquals(listOf("FUZZY", "FORGET"), events.map { it.finalRating })
            assertEquals(2, events.map { it.externalUuid }.toSet().size)
            val stateA = requireNotNull(database.reviewStateDao().stateFor(peerA))
            val stateB = requireNotNull(database.reviewStateDao().stateFor(peerB))
            assertEquals("FUZZY", stateA.lastRating)
            assertEquals("FORGET", stateB.lastRating)
            assertNotEquals(stateA.dueAt, stateB.dueAt)
            assertEquals(Familiarity.LEARNING, familiarity(database, peerA))
            assertEquals(Familiarity.UNKNOWN, familiarity(database, peerB))
            assertEquals("厨房里的用法", requireNotNull(database.lexemeDao().lexemeById(peerA)).recallCue)
            assertEquals("正式场合的用法", requireNotNull(database.lexemeDao().lexemeById(peerB)).recallCue)
        }
        assertEquals(0, playback.playCalls)
    }

    @Test
    fun editRecallCueForExtractedPeerTouchesOnlyThatPeerAndAppearsBeforeReveal() {
        val database = openInMemory()
        val (peerA, peerB) = runBlocking {
            seedTwoPeers(database, cueA = null, cueB = null).also { seedSharedLine(database, it.first, it.second) }
        }
        renderReviewHome(database, RecordingPlayback())
        awaitCount("review_count_ja", "到期 0 · 新词 2 · 范围内 2")

        composeRule.onNodeWithTag("review_start_ja").performClick()
        awaitTagText("review_recall_lexeme", "生")
        composeRule.onNodeWithTag("review_recall_cue").assertDoesNotExist()

        // Reveal peer A, then write its cue in the revealed answer editor.
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        awaitTag("review_detail_answer")
        composeRule.onNodeWithTag("lexeme_recall_cue_field")
            .performScrollTo()
            .performTextReplacement("厨房里的用法")
        composeRule.onNodeWithTag("lexeme_recall_cue_save").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.lexemeDao().lexemeById(peerA)?.recallCue == "厨房里的用法" }
        }
        runBlocking {
            assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recallCue)
            assertEquals(0, database.reviewEventDao().count())
            assertEquals(0, database.reviewStateDao().count())
        }
        awaitTagText("review_detail_recall_cue", "区分提示：厨房里的用法")

        // Discard the provisional rating, start a fresh round: the cue shows before reveal.
        composeRule.onNodeWithTag("review_detail_exit").performScrollTo().performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()
        awaitTag("review_home_title")
        composeRule.onNodeWithTag("review_start_ja").performClick()
        awaitTagText("review_recall_cue", "区分提示：厨房里的用法")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        runBlocking {
            assertEquals(0, database.reviewEventDao().count())
            assertEquals(0, database.reviewStateDao().count())
        }
    }

    @Test
    fun reopenAndBackupV4RestoreKeepBothPeersIndependentCuesPreferencesAndHistory() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "t07-peer-source-$suffix.db"
        val targetName = "t07-peer-target-$suffix.db"
        trackDatabases(sourceName, targetName)
        var source = openDatabase(sourceName)
        val (peerA, peerB) = seedTwoPeers(
            source,
            cueA = "厨房里的用法",
            cueB = "正式场合的用法",
            uuidA = "t07-peer-a",
            uuidB = "t07-peer-b",
        )
        val preferences = RoomStudyPreferenceRepository(source)
        preferences.setPreference(peerA, StudyPreference.FORCE)
        preferences.setPreference(peerB, StudyPreference.IGNORE)
        val content = UserContentRepositoryImpl(source.userContentDao(), source.lexemeDao())
        content.setFamiliarity(peerA, Familiarity.LEARNING)
        content.setFamiliarity(peerB, Familiarity.KNOWN)
        val writer = ReviewEventWriterImpl(
            dao = source.reviewRecordingDao(),
            schedulePolicy = SimpleReviewSchedulePolicy(),
            now = { NOW },
        )
        writer.record(
            ReviewFinalResult(
                lexemeId = peerA,
                initialRating = ReviewRating.FUZZY,
                finalRating = ReviewRating.KNOW,
                responseTimeMs = 500L,
            ),
            detailOpened = true,
            occurredAt = NOW,
        )

        // Reopen the source library and verify both peers kept independent state.
        source.close()
        source = openDatabase(sourceName)
        assertPeerState(source, peerA, peerB)

        val packageBytes = assemble(source).packageText.toByteArray(Charsets.UTF_8)
        source.close()

        val target = openDatabase(targetName)
        val service = DefaultMigrationImportService(
            target.migrationImportDao(),
            InMemoryMigrationImportAudioStore(),
        )
        val read = service.preview { java.io.ByteArrayInputStream(packageBytes) }
            as? MigrationImportRead.Ready ?: throw AssertionError("v4 preview rejected")
        assertFalse(read.preview.isBlocked)
        val result = service.confirm(
            MigrationImportPrepared(read) { java.io.ByteArrayInputStream(packageBytes) },
            MigrationImportMode.MERGE,
        )
        assertEquals(2, result.insertedLexemes)
        assertEquals(1, result.insertedEvents)

        val restoredA = requireNotNull(target.lexemeDao().findByExternalUuid("t07-peer-a"))
        val restoredB = requireNotNull(target.lexemeDao().findByExternalUuid("t07-peer-b"))
        assertEquals("厨房里的用法", restoredA.recallCue)
        assertEquals("正式场合的用法", restoredB.recallCue)
        assertEquals(1, restoredA.recognitionDefault)
        assertNull(restoredB.recognitionDefault)
        assertEquals(
            listOf(restoredA.lexemeId to "FORCE", restoredB.lexemeId to "IGNORE"),
            preferenceRows(target),
        )
        assertEquals(Familiarity.LEARNING, familiarity(target, restoredA.lexemeId))
        assertEquals(Familiarity.KNOWN, familiarity(target, restoredB.lexemeId))
        val events = target.reviewEventDao().events()
        assertEquals(1, events.size)
        assertEquals(restoredA.lexemeId, events.single().lexemeId)
        assertEquals("KNOW", events.single().finalRating)
        assertNull(target.reviewStateDao().stateFor(restoredB.lexemeId))
        assertTrue(target.lexemeDao().recognitionDefaultViolations().isEmpty())

        // Reopen the restored library: everything survives.
        target.close()
        val reopened = openDatabase(targetName)
        assertPeerState(
            reopened,
            requireNotNull(reopened.lexemeDao().findByExternalUuid("t07-peer-a")).lexemeId,
            requireNotNull(reopened.lexemeDao().findByExternalUuid("t07-peer-b")).lexemeId,
        )
    }

    // --- helpers ------------------------------------------------------------

    private fun openInMemory(): LyricAutopsyDatabase =
        Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { database -> cleanups += { runCatching { database.close() } } }

    private fun openDatabase(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
            .also { database -> cleanups += { runCatching { database.close() } } }

    private fun trackDatabases(vararg names: String) {
        for (name in names) cleanups += { deleteDatabase(name) }
    }

    private fun deleteDatabase(name: String) {
        val path = context.getDatabasePath(name)
        path.delete()
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
        File(path.path + "-journal").delete()
    }

    private suspend fun seedTwoPeers(
        database: LyricAutopsyDatabase,
        cueA: String?,
        cueB: String?,
        uuidA: String = "t07-peer-a",
        uuidB: String = "t07-peer-b",
    ): Pair<Long, Long> {
        val dao = database.lexemeDao()
        val peerA = dao.insertLexeme(
            LexemeEntity(
                externalUuid = uuidA,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的；未经加工的",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW,
                learnerCreated = false,
                recallCue = cueA,
                recognitionDefault = 1,
            ),
        )
        val peerB = dao.insertLexeme(
            LexemeEntity(
                externalUuid = uuidB,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "せい",
                baseMeaning = "生命；人生",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW + 1L,
                learnerCreated = false,
                recallCue = cueB,
                recognitionDefault = null,
            ),
        )
        return peerA to peerB
    }

    private suspend fun seedSharedLine(
        database: LyricAutopsyDatabase,
        peerA: Long,
        peerB: Long,
    ) {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t07-track-${System.nanoTime()}",
                title = "生の歌",
                artist = null,
                durationMs = 10_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "t07-fp-${System.nanoTime()}",
                createdAt = NOW,
            ),
        )
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "生と生",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "生と生",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val line = database.trackDao().observeLyricLines(trackId).first().single()
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = peerA,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 0,
                    utf16End = 1,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
                OccurrenceEntity(
                    lexemeId = peerB,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "生",
                    utf16Start = 2,
                    utf16End = 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
    }

    private fun renderReviewHome(database: LyricAutopsyDatabase, playback: RecordingPlayback) {
        val writer = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = SimpleReviewSchedulePolicy(),
            now = { NOW },
        )
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val library = RoomLexemeLibraryRepository(database, now = { NOW })
        val repository = ReviewRepositoryImpl(database.lexemeDao())
        val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = coroutineScope
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    onFinalResult = { result ->
                        coroutineScope.launch {
                            writer.record(result, detailOpened = true, occurredAt = NOW)
                            written.incrementAndGet()
                        }
                    },
                    userContentRepository = userContent,
                    playback = playback,
                    lexemeDao = database.lexemeDao(),
                    lexemeLibraryRepository = library,
                )
            }
        }
    }

    private suspend fun assertPeerState(
        database: LyricAutopsyDatabase,
        peerA: Long,
        peerB: Long,
    ) {
        assertEquals(2, database.lexemeDao().lexemes().size)
        assertEquals("厨房里的用法", requireNotNull(database.lexemeDao().lexemeById(peerA)).recallCue)
        assertEquals("正式场合的用法", requireNotNull(database.lexemeDao().lexemeById(peerB)).recallCue)
        assertEquals(peerA, database.lexemeDao().findDesignatedLexeme("ja", "生")?.lexemeId)
        assertNull(requireNotNull(database.lexemeDao().lexemeById(peerB)).recognitionDefault)
        assertEquals(
            listOf(peerA to "FORCE", peerB to "IGNORE"),
            preferenceRows(database),
        )
        assertEquals(Familiarity.LEARNING, familiarity(database, peerA))
        assertEquals(Familiarity.KNOWN, familiarity(database, peerB))
        val events = database.reviewEventDao().events()
        assertEquals(1, events.size)
        assertEquals(peerA, events.single().lexemeId)
        assertEquals("KNOW", events.single().finalRating)
        assertEquals("KNOW", requireNotNull(database.reviewStateDao().stateFor(peerA)).lastRating)
        assertNull(database.reviewStateDao().stateFor(peerB))
        assertTrue(database.reviewEventDao().eventsForLexeme(peerB).isEmpty())
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
    }

    private suspend fun familiarity(database: LyricAutopsyDatabase, lexemeId: Long): Familiarity =
        Familiarity.fromStorageKey(
            database.userContentDao().content(lexemeId)?.familiarity,
        )

    private fun preferenceRows(database: LyricAutopsyDatabase): List<Pair<Long, String>> =
        rows(database, "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId")
            .map { requireNotNull(it[0]).toLong() to requireNotNull(it[1]) }

    private fun count(database: LyricAutopsyDatabase, table: String): Int =
        rows(database, "SELECT COUNT(*) FROM $table").single().single()!!.toInt()

    private fun rows(
        database: LyricAutopsyDatabase,
        sql: String,
    ): List<List<String?>> {
        val db = database.openHelper.readableDatabase
        val result = mutableListOf<List<String?>>()
        db.query(sql, emptyArray()).use { cursor ->
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { index ->
                    if (cursor.isNull(index)) null else cursor.getString(index)
                }
            }
        }
        return result
    }

    private suspend fun assemble(database: LyricAutopsyDatabase): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(database.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.14.0-v4-ticket07", 1_140L),
            now = { NOW },
            practiceClips = RoomMigrationPracticeClipExportSource(database.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(database.migrationVocabularyExportDao()),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("device v4 export rejected: $result")).assembly
    }

    private fun awaitWritten(expected: Int) {
        composeRule.waitUntil(TIMEOUT) { written.get() == expected }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagText(tag: String, token: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(token) } == true
            }
        }
    }

    private fun awaitCount(tag: String, expected: String) {
        awaitTagText(tag, expected)
    }

    private fun dumpSemantics(): SemanticsDump {
        val root = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val values = mutableListOf<String>()
        val tags = mutableListOf<String>()
        fun visit(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { values += it.text }
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { values += it }
            node.config.getOrNull(SemanticsProperties.StateDescription)?.let { values += it }
            node.config.getOrNull(SemanticsProperties.EditableText)?.let { values += it.text }
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { tags += it }
            node.config.getOrNull(SemanticsActions.OnClick)?.label
                ?.takeIf { it.isNotEmpty() }
                ?.let { values += it }
            node.children.forEach(::visit)
        }
        visit(root)
        return SemanticsDump(values = values, tags = tags)
    }

    private fun audioOrAnswerTag(tag: String): Boolean {
        val lower = tag.lowercase()
        return listOf("speaker", "play", "audio", "pronounce", "detail", "context")
            .any { lower.contains(it) }
    }

    private data class SemanticsDump(
        val values: List<String>,
        val tags: List<String>,
    )

    private class RecordingPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        var playCalls = 0
            private set

        override fun playTrack(trackId: Long, uri: String) {
            playCalls += 1
        }

        override fun pauseMain() = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            playCalls += 1
        }

        override fun retryMain(uri: String) {
            playCalls += 1
        }

        override fun retryPreview() {
            playCalls += 1
        }

        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }

    private companion object {
        const val TIMEOUT = 30_000L
        const val NOW = 1_700_000_000_000L
    }
}
