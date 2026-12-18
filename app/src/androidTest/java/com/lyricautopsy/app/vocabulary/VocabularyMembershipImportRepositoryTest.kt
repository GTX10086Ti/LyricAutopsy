package com.lyricautopsy.app.vocabulary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewStateDao
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 08 at the real Room seam: group-only import writes only groups and
 * memberships, preserves definitions, dictionary data, learner records and
 * personal tags, unions memberships idempotently, handles the 5,000 → 5,100 →
 * clear → 300 flow, rolls back on injected failure and rejects stale plans.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyMembershipImportRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "ticket08-membership-import-test.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var reviewStateDao: ReviewStateDao
    private lateinit var userContentRepository: UserContentRepository

    @Before
    fun openDatabase() {
        context.deleteDatabase(databaseName)
        database = open()
    }

    @After
    fun cleanUp() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
    }

    private fun open(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
            .also { db ->
                trackDao = db.trackDao()
                lexemeDao = db.lexemeDao()
                userContentDao = db.userContentDao()
                reviewStateDao = db.reviewStateDao()
                userContentRepository = UserContentRepositoryImpl(userContentDao, lexemeDao)
            }

    private fun reopen() {
        database.close()
        database = open()
    }

    private fun repository(failureHook: () -> Unit = {}): RoomVocabularyMembershipRepository =
        RoomVocabularyMembershipRepository(database, failureHook)

    private fun membershipRows(
        source: String,
        mapping: VocabularyColumnMapping = VocabularyColumnMapping(headword = 0),
        destinationGroup: String? = null,
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = false, membership = true),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
                destinationGroup = destinationGroup,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    @Test
    fun membershipOnlyImportWritesOnlyGroupsAndMembershipsAndPreservesEverythingElse() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        userContentRepository.setNote(lexemeId, "保留笔记")
        userContentRepository.addTag(lexemeId, "IELTS")
        userContentRepository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        userContentRepository.setHidden(lexemeId, true)
        userContentRepository.setOverride(lexemeId, UserOverrideField.MEANING, "我的纠正")
        val dueAt = 1_900_000_000_000L
        reviewStateDao.upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FUZZY",
                lastReviewedAt = NOW,
                dueAt = dueAt,
                reviewCount = 3,
                updatedAt = NOW,
            ),
        )
        seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "cet-4", "CET-4", selected = true),
        )
        database.vocabularyMembershipDao().insertMemberships(
            listOf(VocabularyMembershipEntity("en", "cet-4", "linger")),
        )
        database.vocabularyDictionaryDao().ensureLanguageState("en")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE vocabulary_language_state SET scopeMode = 'SELECTED', dictionaryRevision = 3 WHERE language = 'en'",
        )

        val before = bookkeepingCounts()
        val groupBefore = groupRow("en", "cet-4")
        val repo = repository()
        val plan = repo.plan(
            membershipRows(
                "headword\nHappy\nRain\n",
                destinationGroup = "IELTS",
            ),
        )
        assertEquals(1, plan.targetCount)
        assertEquals(1, plan.groupCreationCount)
        assertEquals(2, plan.additions)
        assertEquals(0, plan.unchanged)

        val outcome = repo.apply(plan)
        assertTrue(outcome is VocabularyMembershipApplyOutcome.Applied)
        val summary = (outcome as VocabularyMembershipApplyOutcome.Applied).summary
        assertEquals(1, summary.targetCount)
        assertEquals(1, summary.groupCreationCount)
        assertEquals(2, summary.additions)
        assertEquals(0, summary.unchanged)

        // Only vocabulary_groups and vocabulary_memberships gained rows.
        assertEquals(before, bookkeepingCounts())
        assertEquals(listOf("happy", "rain"), memberForms("en", "ielts"))
        assertEquals(Triple("ielts", "IELTS", false), groupRow("en", "ielts"))
        assertEquals(groupBefore, groupRow("en", "cet-4"))
        assertEquals(listOf("linger"), memberForms("en", "cet-4"))
        assertEquals(2, count("vocabulary_groups"))
        assertEquals(3, count("vocabulary_memberships"))

        // No dictionary entry/sense, lexeme/occurrence, learning record, tag or revision change.
        assertNull(database.vocabularyDictionaryDao().entry("en", "happy"))
        assertEquals("rain", database.vocabularyDictionaryDao().entry("en", "rain")!!.normalizedForm)
        assertEquals("雨", database.vocabularyDictionaryDao().senses("en", "rain").single().meaning)
        assertEquals(listOf("rain"), lexemeDao.importedHeadwordsFor("en"))
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals("SELECTED", languageState("en"))
        assertEquals("保留笔记", userContentRepository.observeContent(lexemeId).first()!!.note)
        assertEquals(listOf("ielts"), userContentRepository.observeTags(lexemeId).first())
        assertEquals("ielts", querySingleString("SELECT name FROM tags"))
        assertEquals(Familiarity.LEARNING, userContentRepository.observeContent(lexemeId).first()!!.familiarity)
        assertTrue(userContentRepository.observeContent(lexemeId).first()!!.hidden)
        assertEquals("我的纠正", userContentRepository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals(dueAt, reviewStateDao.stateFor(lexemeId)!!.dueAt)
        assertEquals(1, lexemeDao.occurrences().size)
        assertNotNull(lexemeDao.findLexeme("en", "linger"))
        assertNull(lexemeDao.findLexeme("en", "happy"))

        reopen()
        assertEquals("IELTS", database.vocabularyMembershipDao().group("en", "ielts")!!.displayName)
        assertEquals(listOf("happy", "rain"), memberForms("en", "ielts"))
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(1, database.vocabularyDao().observeEntryCount("en").first())
    }

    @Test
    fun duplicateRowsSharedWordsAcrossGroupsLanguagesAndRepeatApplyAreIdempotent() = runBlocking {
        // Existing group definition (display name and selected flag) must survive.
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS 雅思", selected = true),
        )
        val rows = membershipRows(
            "headword,language,group\n" +
                "happy,en,ielts\n" +
                "Happy,en,IELTS\n" +
                "rain,en,IELTS\n" +
                "rain,en,CET-4\n" +
                "saw,en,IELTS\n" +
                "saw,en,CET-4\n" +
                "saw,ja,CET-4\n",
            VocabularyColumnMapping(headword = 0, language = 1, group = 2),
        )
        val repo = repository()
        val plan = repo.plan(rows)
        assertEquals(3, plan.targetCount)
        assertEquals(2, plan.groupCreationCount)
        assertEquals(6, plan.additions)
        assertEquals(1, plan.duplicateRows)
        val ieltsPlan = plan.targets.first { it.key == VocabularyMembershipTargetKey("en", "ielts") }
        assertEquals("IELTS 雅思", ieltsPlan.displayName)
        assertTrue(ieltsPlan.groupExistedBefore)
        assertTrue(ieltsPlan.priorSelected)
        assertEquals(3, ieltsPlan.additions.size)

        assertTrue(repo.apply(plan) is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(Triple("ielts", "IELTS 雅思", true), groupRow("en", "ielts"))
        assertEquals(Triple("cet-4", "CET-4", false), groupRow("en", "cet-4"))
        assertEquals(Triple("cet-4", "CET-4", false), groupRow("ja", "cet-4"))
        assertEquals(3, count("vocabulary_groups"))
        assertEquals(listOf("happy", "rain", "saw"), memberForms("en", "ielts"))
        assertEquals(listOf("rain", "saw"), memberForms("en", "cet-4"))
        assertEquals(listOf("saw"), memberForms("ja", "cet-4"))
        assertEquals(6, count("vocabulary_memberships"))
        // Shared word is stored once per group, and languages stay separate.
        assertEquals(
            2,
            countWhere(
                "SELECT COUNT(*) FROM vocabulary_memberships WHERE normalizedForm = 'saw' AND language = 'en'",
            ),
        )
        assertTrue(database.vocabularyDictionaryDao().entriesForLanguage("en").isEmpty())
        assertNull(lexemeDao.findLexeme("en", "saw"))
        assertNull(lexemeDao.findLexeme("ja", "saw"))

        // The already applied plan is stale and writes nothing.
        assertTrue(repo.apply(plan) is VocabularyMembershipApplyOutcome.Stale)
        assertEquals(6, count("vocabulary_memberships"))

        // Repeating the same input builds a fresh plan with additions 0.
        val replay = repo.plan(rows)
        assertEquals(0, replay.additions)
        assertEquals(6, replay.unchanged)
        assertEquals(1, replay.duplicateRows)
        assertFalse(replay.hasChanges)
        val replayOutcome = repo.apply(replay)
        assertTrue(replayOutcome is VocabularyMembershipApplyOutcome.Applied)
        val replaySummary = (replayOutcome as VocabularyMembershipApplyOutcome.Applied).summary
        assertEquals(0, replaySummary.additions)
        assertEquals(6, replaySummary.unchanged)
        assertEquals(0, replaySummary.groupCreationCount)
        assertEquals(3, count("vocabulary_groups"))
        assertEquals(6, count("vocabulary_memberships"))
        assertEquals(Triple("ielts", "IELTS 雅思", true), groupRow("en", "ielts"))
    }

    @Test
    fun largeListFlowFiveThousandPreviewThreeHundredApplyTwiceClearAndReloadThreeHundred() = runBlocking {
        fun heads(range: IntRange): String = buildString {
            append("headword\n")
            for (index in range) append("word").append(index.toString().padStart(4, '0')).append('\n')
        }
        val repo = repository()
        val first = repo.plan(
            membershipRows(heads(0 until 5000), destinationGroup = "IELTS"),
        )
        assertEquals(0, first.unchanged)
        assertEquals(5000, first.additions)
        val appliedFirst = repo.apply(first)
        assertTrue(appliedFirst is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(5000, count("vocabulary_memberships"))
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_senses"))
        assertEquals(0, count("lexemes"))
        assertEquals(0, count("occurrences"))
        assertEquals(0L, lexemeDao.dictionaryRevisionFor("en") ?: 0L)

        // Preview 200 old + 100 new, then cancel (nothing applied).
        val smallerSource = heads(4800 until 5100)
        val preview = repo.plan(membershipRows(smallerSource, destinationGroup = "IELTS"))
        assertEquals(100, preview.additions)
        assertEquals(200, preview.unchanged)
        assertEquals(0, preview.duplicateRows)
        assertEquals(5000, count("vocabulary_memberships"))

        // Apply the 300 list twice: counts reach 5,100 and stay there.
        assertTrue(repo.apply(preview) is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(5100, count("vocabulary_memberships"))
        val secondPlan = repo.plan(membershipRows(smallerSource, destinationGroup = "IELTS"))
        assertEquals(0, secondPlan.additions)
        assertEquals(300, secondPlan.unchanged)
        assertTrue(repo.apply(secondPlan) is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(5100, count("vocabulary_memberships"))

        // Explicit clear keeps the definition and empties only this group.
        val cleared = repo.clearGroup("en", "ielts")
        assertTrue(cleared is VocabularyGroupClearOutcome.Cleared)
        assertEquals(5100, (cleared as VocabularyGroupClearOutcome.Cleared).removedMembers)
        assertEquals("IELTS", cleared.displayName)
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(Triple("ielts", "IELTS", false), groupRow("en", "ielts"))
        assertEquals(1, count("vocabulary_groups"))

        // Reloading the smaller list reaches 300.
        val reload = repo.plan(membershipRows(smallerSource, destinationGroup = "IELTS"))
        assertEquals(300, reload.additions)
        assertEquals(0, reload.unchanged)
        assertTrue(repo.apply(reload) is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(300, count("vocabulary_memberships"))
        assertEquals(300, database.vocabularyDao().observeGroups("en").first().single().memberCount)
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("lexemes"))
    }

    @Test
    fun clearGroupLeavesDefinitionOtherGroupsDictionaryTagsNotesRatingsAndSchedulesIntact() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        userContentRepository.setNote(lexemeId, "保留笔记")
        userContentRepository.addTag(lexemeId, "IELTS")
        userContentRepository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        userContentRepository.setHidden(lexemeId, true)
        val dueAt = 1_900_000_000_000L
        reviewStateDao.upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FUZZY",
                lastReviewedAt = NOW,
                dueAt = dueAt,
                reviewCount = 3,
                updatedAt = NOW,
            ),
        )
        seedEntry("en", "happy", "happy", "adjective", "高兴", "/ˈhæpi/")
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
        )
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "cet-4", "CET-4", selected = false),
        )
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("ja", "n5", "N5", selected = true),
        )
        val membershipDao = database.vocabularyMembershipDao()
        membershipDao.insertMemberships(
            listOf(
                VocabularyMembershipEntity("en", "ielts", "happy"),
                VocabularyMembershipEntity("en", "ielts", "rain"),
                VocabularyMembershipEntity("en", "cet-4", "rain"),
                VocabularyMembershipEntity("ja", "n5", "こころ"),
            ),
        )
        val before = bookkeepingCounts()
        val repo = repository()

        val outcome = repo.clearGroup("en", "ielts")
        assertTrue(outcome is VocabularyGroupClearOutcome.Cleared)
        assertEquals(2, (outcome as VocabularyGroupClearOutcome.Cleared).removedMembers)
        assertEquals("IELTS", outcome.displayName)

        assertTrue(memberForms("en", "ielts").isEmpty())
        assertEquals(listOf("rain"), memberForms("en", "cet-4"))
        assertEquals(listOf("こころ"), memberForms("ja", "n5"))
        assertEquals(Triple("ielts", "IELTS", true), groupRow("en", "ielts"))
        assertEquals(Triple("cet-4", "CET-4", false), groupRow("en", "cet-4"))
        assertEquals(Triple("n5", "N5", true), groupRow("ja", "n5"))
        assertEquals(3, count("vocabulary_groups"))
        assertEquals(2, count("vocabulary_memberships"))

        assertEquals(before, bookkeepingCounts())
        assertEquals("高兴", database.vocabularyDictionaryDao().senses("en", "happy").single().meaning)
        assertEquals("保留笔记", userContentRepository.observeContent(lexemeId).first()!!.note)
        assertEquals(listOf("ielts"), userContentRepository.observeTags(lexemeId).first())
        assertEquals("ielts", querySingleString("SELECT name FROM tags"))
        assertEquals(dueAt, reviewStateDao.stateFor(lexemeId)!!.dueAt)
        assertEquals(3, reviewStateDao.stateFor(lexemeId)!!.reviewCount)

        // Clearing a missing group changes nothing.
        val missing = repo.clearGroup("en", "toefl")
        assertTrue(missing is VocabularyGroupClearOutcome.Failed)
        assertEquals(2, count("vocabulary_memberships"))

        reopen()
        assertTrue(memberForms("en", "ielts").isEmpty())
        assertEquals(Triple("ielts", "IELTS", true), groupRow("en", "ielts"))
        assertEquals(listOf("rain"), memberForms("en", "cet-4"))
        assertEquals("高兴", database.vocabularyDictionaryDao().senses("en", "happy").single().meaning)
        assertEquals(dueAt, reviewStateDao.stateFor(lexemeId)!!.dueAt)
        assertEquals("ielts", querySingleString("SELECT name FROM tags"))
    }

    @Test
    fun injectedFailureRollsBackImportAndClearAndRetryAfterReopenCommitsOnce() = runBlocking {
        var failImport = false
        var failClear = false
        val failingRepo = repository {
            if (failImport) {
                failImport = false
                throw IllegalStateException("注入导入失败")
            }
            if (failClear) {
                failClear = false
                throw IllegalStateException("注入清空失败")
            }
        }
        val rows = membershipRows("headword\nHappy\nRain\nSaw\n", destinationGroup = "NewGroup")
        val plan = failingRepo.plan(rows)

        failImport = true
        val failedImport = failingRepo.apply(plan)
        assertTrue(failedImport is VocabularyMembershipApplyOutcome.Failed)
        assertTrue((failedImport as VocabularyMembershipApplyOutcome.Failed).reason.contains("未写入任何更改"))
        assertEquals(0, count("vocabulary_groups"))
        assertEquals(0, count("vocabulary_memberships"))
        assertNull(database.vocabularyMembershipDao().group("en", "newgroup"))

        reopen()
        val retried = repository().apply(plan)
        assertTrue(retried is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(3, count("vocabulary_memberships"))
        assertEquals(Triple("newgroup", "NewGroup", false), groupRow("en", "newgroup"))

        // Replaying the already applied plan is stale with zero writes.
        val replay = repository().apply(plan)
        assertTrue(replay is VocabularyMembershipApplyOutcome.Stale)
        assertEquals(3, count("vocabulary_memberships"))

        failClear = true
        val failedClear = failingRepo.clearGroup("en", "newgroup")
        assertTrue(failedClear is VocabularyGroupClearOutcome.Failed)
        assertTrue((failedClear as VocabularyGroupClearOutcome.Failed).reason.contains("未修改任何成员"))
        assertEquals(3, count("vocabulary_memberships"))
        assertEquals(Triple("newgroup", "NewGroup", false), groupRow("en", "newgroup"))

        reopen()
        val cleared = repository().clearGroup("en", "newgroup")
        assertTrue(cleared is VocabularyGroupClearOutcome.Cleared)
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(Triple("newgroup", "NewGroup", false), groupRow("en", "newgroup"))
    }

    @Test
    fun stalePlanIsRejectedWithoutWritesAfterRelevantGroupOrMembershipChanges() = runBlocking {
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS", selected = false),
        )
        database.vocabularyMembershipDao().insertMemberships(
            listOf(VocabularyMembershipEntity("en", "ielts", "rain")),
        )
        val rows = membershipRows("headword\nRain\nHappy\n", destinationGroup = "IELTS")
        val repo = repository()
        val plan = repo.plan(rows)
        assertEquals(1, plan.additions)
        assertEquals(1, plan.unchanged)

        // Group cleared after preview: applying the old plan must not add only Happy.
        database.vocabularyMembershipDao().deleteMembershipsForGroup("en", "ielts")
        val clearedOutcome = repo.apply(plan)
        assertTrue(clearedOutcome is VocabularyMembershipApplyOutcome.Stale)
        assertTrue((clearedOutcome as VocabularyMembershipApplyOutcome.Stale).reason.contains("刷新预览"))
        assertEquals(0, count("vocabulary_memberships"))

        // Definition flag changed after preview is stale as well.
        val planSelected = repo.plan(rows)
        database.openHelper.writableDatabase.execSQL(
            "UPDATE vocabulary_groups SET selected = 1 WHERE language = 'en' AND groupKey = 'ielts'",
        )
        assertTrue(repo.apply(planSelected) is VocabularyMembershipApplyOutcome.Stale)
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(Triple("ielts", "IELTS", true), groupRow("en", "ielts"))

        // A target group that appears after preview invalidates a new-group plan.
        val newPlan = repo.plan(membershipRows("headword\nHappy\n", destinationGroup = "Fresh"))
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "fresh", "Fresh", selected = false),
        )
        assertTrue(repo.apply(newPlan) is VocabularyMembershipApplyOutcome.Stale)
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(2, count("vocabulary_groups"))
    }

    @Test
    fun membershipsSupplyNoRecognitionCandidatesAndALaterSongFindsMembershipByHeadword() = runBlocking {
        val repo = repository()
        val plan = repo.plan(
            membershipRows(
                "headword,language,group\n" +
                    "Linger,en,IELTS\n" +
                    "心臓,ja,N5\n",
                VocabularyColumnMapping(headword = 0, language = 1, group = 2),
            ),
        )
        assertEquals(2, plan.additions)
        assertTrue(repo.apply(plan) is VocabularyMembershipApplyOutcome.Applied)
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_senses"))
        assertEquals(0, count("lexemes"))
        assertEquals(0, count("occurrences"))
        assertEquals(0, count("tags"))
        assertEquals(0, count("lexeme_tags"))
        assertEquals(0, count("pending_lexeme_extractions"))
        assertEquals(0L, lexemeDao.dictionaryRevisionFor("en") ?: 0L)
        assertEquals(0L, lexemeDao.dictionaryRevisionFor("ja") ?: 0L)
        // Memberships never become imported dictionary heads/candidates.
        assertTrue(lexemeDao.importedHeadwordsFor("en").isEmpty())
        assertTrue(lexemeDao.importedHeadwordsFor("ja").isEmpty())

        // Install the built-in packs, then encounter the heads in new Songs.
        val packDao = database.languagePackDao()
        packDao.insertIfAbsent(LanguagePackCatalog.descriptors(NOW))
        val extraction = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val result = extraction.extractTrack(line.trackId, line.versionUuid, NOW)
        result as LexemeExtractionResult.Extracted
        assertTrue(result.occurrenceCount > 0)
        val linger = lexemeDao.findLexeme("en", "linger")
        assertNotNull(linger)

        // The Japanese membership-only head 心臓 is outside the built-in pack;
        // had it been an imported dictionary entry it would be a recognition
        // candidate, but membership alone adds none.
        val jaLine = seedTrackAndLine("心臓の音がする。", language = "ja", trackUuid = "ja-membership-track")
        val jaResult = extraction.extractTrack(jaLine.trackId, jaLine.versionUuid, NOW)
        jaResult as LexemeExtractionResult.Extracted
        assertNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(0L, lexemeDao.dictionaryRevisionFor("ja") ?: 0L)
        assertTrue(database.vocabularyDictionaryDao().entriesForLanguage("ja").isEmpty())

        // The encountered Lexeme resolves its existing membership by language and Headword.
        val matchedGroups = database.openHelper.readableDatabase.query(
            "SELECT m.groupKey FROM vocabulary_memberships AS m " +
                "JOIN lexemes AS l ON l.language = m.language AND l.normalizedForm = m.normalizedForm " +
                "WHERE l.id = ? ORDER BY m.groupKey",
            arrayOf(linger!!.lexemeId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }
        assertEquals(listOf("ielts"), matchedGroups)
        // Unencountered membership is retained for a future Song.
        assertEquals(listOf("linger"), memberForms("en", "ielts"))
        assertEquals(listOf("心臓"), memberForms("ja", "n5"))
        assertTrue(database.vocabularyDictionaryDao().entriesForLanguage("en").isEmpty())
    }

    // --- helpers ------------------------------------------------------------

    private data class BookkeepingCounts(
        val entries: Int,
        val senses: Int,
        val lexemes: Int,
        val occurrences: Int,
        val notes: Int,
        val tags: Int,
        val lexemeTags: Int,
        val overrides: Int,
        val reviewStates: Int,
        val reviewEvents: Int,
    )

    private fun bookkeepingCounts(): BookkeepingCounts = BookkeepingCounts(
        entries = count("vocabulary_entries"),
        senses = count("vocabulary_senses"),
        lexemes = count("lexemes"),
        occurrences = count("occurrences"),
        notes = count("user_lexeme_content"),
        tags = count("tags"),
        lexemeTags = count("lexeme_tags"),
        overrides = count("user_overrides"),
        reviewStates = count("review_states"),
        reviewEvents = count("review_events"),
    )

    private fun count(table: String): Int = countWhere("SELECT COUNT(*) FROM $table")

    private fun countWhere(sql: String): Int =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun querySingleString(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun languageState(language: String): String =
        database.openHelper.readableDatabase.query(
            "SELECT scopeMode FROM vocabulary_language_state WHERE language = ?",
            arrayOf(language),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }

    private fun groupRow(language: String, groupKey: String): Triple<String, String, Boolean>? =
        database.openHelper.readableDatabase.query(
            "SELECT groupKey, displayName, selected FROM vocabulary_groups " +
                "WHERE language = ? AND groupKey = ?",
            arrayOf(language, groupKey),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            Triple(cursor.getString(0), cursor.getString(1), cursor.getInt(2) != 0)
        }

    private fun memberForms(language: String, groupKey: String): List<String> =
        database.openHelper.readableDatabase.query(
            "SELECT normalizedForm FROM vocabulary_memberships " +
                "WHERE language = ? AND groupKey = ? ORDER BY normalizedForm",
            arrayOf(language, groupKey),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private suspend fun seedEntry(
        language: String,
        normalized: String,
        display: String,
        pos: String?,
        meaning: String?,
        ipa: String?,
    ) {
        val dao = database.vocabularyDictionaryDao()
        dao.insertEntry(
            VocabularyEntryEntity(
                language = language,
                normalizedForm = normalized,
                displayForm = display,
                searchKey = vocabularySearchKey(language, display),
            ),
        )
        dao.insertSenses(
            listOf(VocabularySenseEntity(language, normalized, 0, pos, meaning, ipa, null)),
        )
    }

    private suspend fun seedTrackAndLine(
        text: String,
        language: String = "en",
        trackUuid: String = "membership-track",
    ): LyricLineEntity {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$trackUuid-${System.nanoTime()}",
                title = "Song $trackUuid",
                artist = null,
                durationMs = null,
                primaryLanguage = language,
                sourceFingerprint = "$trackUuid-fingerprint-${System.nanoTime()}",
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = text,
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return trackDao.observeLyricLines(trackId).first().single()
    }

    private suspend fun seedLexeme(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String = UUID,
        baseMeaning: String? = "逗留",
    ): Long {
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = uuid,
                        language = language,
                        normalizedForm = form,
                        displayForm = form,
                        partOfSpeech = "verb",
                        ipa = null,
                        reading = null,
                        baseMeaning = baseMeaning,
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        createdAt = NOW,
                    ),
                    occurrences = listOf(
                        OccurrenceEntity(
                            lexemeId = 0L,
                            lyricLineId = line.lyricLineId,
                            language = language,
                            surface = form,
                            utf16Start = 0,
                            utf16End = form.length.coerceAtMost(line.normalizedText.length),
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = NOW,
                        ),
                    ),
                ),
            ),
        )
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val UUID = "88888888-aaaa-bbbb-cccc-444444444444"
    }
}
