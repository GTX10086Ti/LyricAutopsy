package com.lyricautopsy.app.vocabulary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import kotlinx.coroutines.CancellationException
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
 * Ticket 09 at the real Room seam: combined commute import (add harmony,
 * preserve the preferred happy effective gloss, update habit keeping its prior
 * IPA, match rain and add four members to 通勤词汇), acknowledged rejected row
 * excluded from both uses, mixed English/Japanese atomic commit, stale
 * dictionary/membership/conflict inputs rejected without writes, injected
 * interruption/failure rolling back both uses, explicit binding resolution and
 * idempotent repetition after reopen.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyCombinedImportRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "ticket09-combined-import-test.db"
    private lateinit var database: LyricAutopsyDatabase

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

    private fun reopen() {
        database.close()
        database = open()
    }

    private fun repository(failureHook: () -> Unit = {}): RoomVocabularyCombinedImportRepository =
        RoomVocabularyCombinedImportRepository(database, failureHook)

    private val groupName = "通勤词汇"
    private val groupKey = VocabularyGroupPolicy.normalizeKey(groupName)

    private val commuteCsv = "headword,language,pos,meaning,ipa\n" +
        "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
        "happy,en,adjective,快乐,\n" +
        "habit,en,noun,旧习,\n" +
        "rain,en,noun,雨,\n" +
        ",en,noun,缺少,\n"

    private val commuteMapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
    )

    private fun combinedPreview(
        source: String,
        mapping: VocabularyColumnMapping,
        destinationGroup: String? = null,
    ): VocabularyImportPreview = previewVocabularyImport(
        source,
        VocabularyImportConfiguration(
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
            uses = VocabularyImportUses(dictionary = true, membership = true),
            mapping = mapping,
            defaultLanguage = SupportedLanguage.ENGLISH,
            destinationGroup = destinationGroup,
        ),
    )

    private fun combinedRows(
        source: String,
        mapping: VocabularyColumnMapping,
        destinationGroup: String? = null,
    ): List<VocabularyValidRow> {
        val preview = combinedPreview(source, mapping, destinationGroup)
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        return preview.validRows
    }

    @Test
    fun commuteCombinedImportCommitsBothUsesPreservesEffectiveGlossAndRepeatsAsNoOp() = runBlocking {
        seedEntry("en", "happy", "happy", "adjective", "高兴", "/ˈhæpi/")
        seedEntry("en", "habit", "habit", "noun", "习惯", "/ˈhæbɪt/")
        seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", groupKey, groupName, selected = true),
        )

        // Preview reports four valid rows, a missing Headword on source row 6
        // and one destination group; errors require explicit acknowledgment.
        val preview = combinedPreview(commuteCsv, commuteMapping, destinationGroup = groupName)
        assertTrue(preview.blockers.isEmpty())
        assertEquals(4, preview.validRowCount)
        assertEquals(1, preview.rejectedRowCount)
        val rejected = preview.rejectedRows.single()
        assertEquals(6, rejected.sourceRowNumber)
        assertTrue(rejected.reason.contains("缺少词头"))
        assertTrue(preview.requiresErrorAcknowledgment)
        assertFalse(preview.canConfirm(errorsAcknowledged = false))
        assertTrue(preview.canConfirm(errorsAcknowledged = true))
        assertTrue(preview.validRows.none { it.sourceRowNumber == 6 })

        val repo = repository()
        val plan = repo.plan(preview.validRows)
        assertEquals(4, plan.validRowCount)
        assertEquals(1, plan.newHeads)
        assertEquals(3, plan.matchedHeads)
        assertEquals(2, plan.updatedHeads)
        assertEquals(1, plan.retainedHeads)
        assertEquals(2, plan.fieldConflicts)
        assertEquals(1, plan.membershipTargetCount)
        assertEquals(4, plan.membershipAdditions)
        assertEquals(0, plan.membershipUnchanged)
        assertTrue(plan.hasChanges)

        // Distinguish new heads, matched heads, field conflicts and membership.
        val languagePlan = plan.dictionaryPlan.languages.single()
        assertEquals("en", languagePlan.language)
        assertEquals(listOf("harmony"), languagePlan.additions.map { it.normalizedForm })
        assertEquals(listOf("happy", "habit", "rain"), languagePlan.matches.map { it.normalizedForm })
        assertEquals(listOf("happy", "habit"), languagePlan.updated.map { it.normalizedForm })
        assertEquals(listOf("rain"), languagePlan.retained.map { it.normalizedForm })
        assertEquals(listOf(2, 3, 4, 5), languagePlan.heads.flatMap { it.sourceRowNumbers }.sorted())

        val harmony = languagePlan.heads.first { it.normalizedForm == "harmony" }
        assertEquals(
            listOf(VocabularySenseTuple.normalized("adjective", "和谐", "/ˈhɑːməni/", null)),
            harmony.proposedSenses,
        )
        val happy = languagePlan.heads.first { it.normalizedForm == "happy" }
        assertTrue(happy.existedBefore)
        assertEquals(
            listOf(VocabularySenseTuple.normalized("adjective", "高兴", "/ˈhæpi/", null)),
            happy.priorSenses,
        )
        assertEquals(
            listOf(VocabularySenseTuple.normalized("adjective", "快乐", "/ˈhæpi/", null)),
            happy.proposedSenses,
        )
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "高兴", "快乐")),
            happy.fieldChanges,
        )
        assertTrue(
            happy.retainedValues.contains(
                VocabularyRetainedValue(0, VocabularyDictionaryField.IPA, "/ˈhæpi/"),
            ),
        )
        val habit = languagePlan.heads.first { it.normalizedForm == "habit" }
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "习惯", "旧习")),
            habit.fieldChanges,
        )
        assertEquals(
            listOf(VocabularySenseTuple.normalized("noun", "旧习", "/ˈhæbɪt/", null)),
            habit.proposedSenses,
        )
        val rain = languagePlan.heads.first { it.normalizedForm == "rain" }
        assertFalse(rain.hasChanges)
        assertEquals(rain.priorSenses, rain.proposedSenses)

        val target = plan.membershipPlan.targets.single()
        assertEquals(VocabularyMembershipTargetKey("en", groupKey), target.key)
        assertEquals(groupName, target.displayName)
        assertTrue(target.groupExistedBefore)
        assertTrue(target.priorSelected)
        assertEquals(listOf("habit", "happy", "harmony", "rain"), target.additions.map { it.normalizedForm }.sorted())
        assertEquals(0, target.unchanged.size)
        assertEquals(listOf(2, 3, 4, 5), target.members.flatMap { it.sourceRowNumbers }.sorted())
        assertEquals(1, plan.membershipPlan.targetCount)

        val outcome = repo.apply(plan)
        assertTrue(outcome is VocabularyCombinedApplyOutcome.Applied)
        val summary = (outcome as VocabularyCombinedApplyOutcome.Applied).summary
        assertEquals(4, summary.validRowCount)
        assertEquals(1, summary.newHeads)
        assertEquals(3, summary.matchedHeads)
        assertEquals(2, summary.updatedHeads)
        assertEquals(1, summary.retainedHeads)
        assertEquals(2, summary.fieldConflicts)
        assertEquals(1, summary.membershipTargetCount)
        assertEquals(4, summary.membershipAdditions)
        assertEquals(0, summary.membershipUnchanged)

        // Dictionary changes: harmony added, happy updates its meaning only,
        // habit updates its meaning while keeping prior IPA, rain matches.
        val dao = database.vocabularyDictionaryDao()
        assertEquals(
            listOf("habit", "happy", "harmony", "rain"),
            dao.entriesForLanguage("en").map { it.normalizedForm }.sorted(),
        )
        assertEquals("和谐", dao.senses("en", "harmony").single().meaning)
        assertEquals("/ˈhɑːməni/", dao.senses("en", "harmony").single().ipa)
        assertEquals("快乐", dao.senses("en", "happy").single().meaning)
        assertEquals("/ˈhæpi/", dao.senses("en", "happy").single().ipa)
        assertEquals("旧习", dao.senses("en", "habit").single().meaning)
        assertEquals("/ˈhæbɪt/", dao.senses("en", "habit").single().ipa)
        assertEquals("雨", dao.senses("en", "rain").single().meaning)
        assertEquals("/reɪn/", dao.senses("en", "rain").single().ipa)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))

        // Four members in 通勤词汇; the existing group definition survives.
        assertEquals(
            listOf("habit", "happy", "harmony", "rain"),
            memberForms("en", groupKey),
        )
        assertEquals(Triple(groupKey, groupName, true), groupRow("en", groupKey))
        assertEquals(1, count("vocabulary_groups"))
        assertEquals(4, count("vocabulary_memberships"))
        assertEquals(4, count("vocabulary_entries"))
        assertEquals(4, count("vocabulary_senses"))

        // Zero review cards, learning records, lexemes, occurrences or tags.
        assertEquals(0, count("lexemes"))
        assertEquals(0, count("occurrences"))
        assertEquals(0, count("user_lexeme_content"))
        assertEquals(0, count("user_overrides"))
        assertEquals(0, count("review_states"))
        assertEquals(0, count("review_events"))
        assertEquals(0, count("tags"))
        assertEquals(0, count("lexeme_tags"))

        // Effective values: the learner correction wins, then the built-in
        // gloss; the changed imported meaning stays a fallback.
        val importedHappy = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows("en", "happy").first(),
        )!!
        assertEquals("快乐", importedHappy.meaning)
        val corrected = resolveLexemeFields(
            language = "en",
            builtInMeaning = "高兴",
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = "开心",
            ipaOverride = null,
            readingOverride = null,
            imported = importedHappy,
        )
        assertEquals("开心", corrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.meaning.origin)
        val builtInWins = resolveLexemeFields(
            language = "en",
            builtInMeaning = "高兴",
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = importedHappy,
        )
        assertEquals("高兴", builtInWins.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, builtInWins.meaning.origin)

        val importedHabit = importedLexemeFields(
            database.lexemeDao().observeImportedSenseRows("en", "habit").first(),
        )!!
        val habitEffective = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = importedHabit,
        )
        assertEquals("旧习", habitEffective.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, habitEffective.meaning.origin)
        assertEquals("/ˈhæbɪt/", habitEffective.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, habitEffective.pronunciation.origin)

        // Reopen: the committed state is visible, and repeating is a no-op.
        reopen()
        assertEquals(
            listOf("habit", "happy", "harmony", "rain"),
            database.vocabularyDictionaryDao().entriesForLanguage("en").map { it.normalizedForm }.sorted(),
        )
        assertEquals(listOf("habit", "happy", "harmony", "rain"), memberForms("en", groupKey))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        val reopenedRepo = repository()
        val replayPlan = reopenedRepo.plan(preview.validRows)
        assertEquals(0, replayPlan.newHeads)
        assertEquals(4, replayPlan.matchedHeads)
        assertEquals(0, replayPlan.updatedHeads)
        assertEquals(4, replayPlan.retainedHeads)
        assertEquals(0, replayPlan.fieldConflicts)
        assertEquals(0, replayPlan.membershipAdditions)
        assertEquals(4, replayPlan.membershipUnchanged)
        assertFalse(replayPlan.hasChanges)
        val replayOutcome = reopenedRepo.apply(replayPlan)
        assertTrue(replayOutcome is VocabularyCombinedApplyOutcome.Applied)
        val replaySummary = (replayOutcome as VocabularyCombinedApplyOutcome.Applied).summary
        assertEquals(0, replaySummary.newHeads)
        assertEquals(0, replaySummary.membershipAdditions)
        assertEquals(4, replaySummary.membershipUnchanged)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals(4, count("vocabulary_entries"))
        assertEquals(4, count("vocabulary_senses"))
        assertEquals(4, count("vocabulary_memberships"))
        assertEquals(1, count("vocabulary_groups"))

        // Replaying the already-applied plan is stale and writes nothing.
        assertTrue(reopenedRepo.apply(plan) is VocabularyCombinedApplyOutcome.Stale)
        assertEquals(4, count("vocabulary_entries"))
        assertEquals(4, count("vocabulary_memberships"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
    }

    private val mixedCsv = "headword,language,pos,meaning,ipa,kana,group\n" +
        "harmony,en,adjective,和谐,/ˈhɑːməni/,,通勤词汇\n" +
        "夜,ja,名詞,夜晚,,よる,夜間\n" +
        "空,ja,名詞,天空,,そら,夜間\n"

    private val mixedMapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
        kana = 5,
        group = 6,
    )

    @Test
    fun mixedEnglishAndJapaneseRowsCommitBothUsesAcrossLanguagesAtomically() = runBlocking {
        val rows = combinedRows(mixedCsv, mixedMapping)
        val plan = repository().plan(rows)
        assertEquals(3, plan.dictionaryPlan.additions)
        assertEquals(2, plan.membershipTargetCount)
        assertEquals(3, plan.membershipAdditions)
        assertEquals(listOf("en", "ja"), plan.dictionaryPlan.affectedLanguages)

        val outcome = repository().apply(plan)
        assertTrue(outcome is VocabularyCombinedApplyOutcome.Applied)
        assertEquals(
            listOf("harmony"),
            database.vocabularyDictionaryDao().entriesForLanguage("en").map { it.normalizedForm },
        )
        assertEquals(
            listOf("夜", "空"),
            database.vocabularyDictionaryDao().entriesForLanguage("ja").map { it.normalizedForm }.sorted(),
        )
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
        assertEquals(listOf("harmony"), memberForms("en", groupKey))
        assertEquals(listOf("夜", "空"), memberForms("ja", "夜間"))
        assertEquals(Triple("夜間", "夜間", false), groupRow("ja", "夜間"))
        assertEquals(2, count("vocabulary_groups"))
        assertEquals(3, count("vocabulary_memberships"))
        assertEquals(3, count("vocabulary_entries"))
        assertEquals(0, count("lexemes"))
        assertEquals(0, count("review_states"))
        assertEquals(0, count("tags"))

        // Repeat after reopen changes nothing.
        reopen()
        val replay = repository().plan(rows)
        assertFalse(replay.hasChanges)
        assertTrue(repository().apply(replay) is VocabularyCombinedApplyOutcome.Applied)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
        assertEquals(3, count("vocabulary_entries"))
        assertEquals(3, count("vocabulary_memberships"))
    }

    @Test
    fun staleDestinationRevisionRejectsCombinedPlanWithZeroWritesInAnyLanguage() = runBlocking {
        val rows = combinedRows(mixedCsv, mixedMapping)
        val plan = repository().plan(rows)
        val dao = database.vocabularyDictionaryDao()
        dao.ensureLanguageState("ja")
        dao.bumpDictionaryRevision("ja")

        val outcome = repository().apply(plan)
        assertTrue(outcome is VocabularyCombinedApplyOutcome.Stale)
        assertTrue((outcome as VocabularyCombinedApplyOutcome.Stale).reason.contains("刷新预览"))
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_senses"))
        assertEquals(0, count("vocabulary_groups"))
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("en") ?: 0L)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
    }

    @Test
    fun staleMembershipOrConflictInputRejectsCombinedPlanWithZeroWrites() = runBlocking {
        // Membership changed after preview: the planned group loses a member.
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", groupKey, groupName, selected = false),
        )
        database.vocabularyMembershipDao().insertMemberships(
            listOf(com.lyricautopsy.app.data.VocabularyMembershipEntity("en", groupKey, "harmony")),
        )
        val commuteRows = combinedRows(commuteCsv, commuteMapping, destinationGroup = groupName)
        val membershipPlan = repository().plan(commuteRows)
        assertEquals(3, membershipPlan.membershipAdditions)
        assertEquals(1, membershipPlan.membershipUnchanged)
        database.vocabularyMembershipDao().deleteMembershipsForGroup("en", groupKey)
        val membershipStale = repository().apply(membershipPlan)
        assertTrue(membershipStale is VocabularyCombinedApplyOutcome.Stale)
        assertTrue((membershipStale as VocabularyCombinedApplyOutcome.Stale).reason.contains("刷新预览"))
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("en") ?: 0L)

        // Conflict input changed after preview: a stored sense was edited.
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "habit", "habit", vocabularySearchKey("en", "habit")),
        )
        database.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "habit", 0, "noun", "习惯", "/ˈhæbɪt/", null)),
        )
        val conflictPlan = repository().plan(commuteRows)
        assertEquals(1, conflictPlan.updatedHeads)
        database.vocabularyDictionaryDao().deleteSenses("en", "habit")
        database.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "habit", 0, "noun", "另义", null, null)),
        )
        val conflictStale = repository().apply(conflictPlan)
        assertTrue(conflictStale is VocabularyCombinedApplyOutcome.Stale)
        assertEquals("另义", database.vocabularyDictionaryDao().senses("en", "habit").single().meaning)
        assertNull(database.vocabularyDictionaryDao().entry("en", "harmony"))
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(1, count("vocabulary_groups"))
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("en") ?: 0L)
    }

    @Test
    fun interruptionOrFailureBetweenWritesRollsBackBothUsesAndRetryCommitsOnce() = runBlocking {
        val rows = combinedRows(mixedCsv, mixedMapping)
        val plan = repository().plan(rows)

        // Interruption: CancellationException propagates and rolls back all writes.
        var cancelNext = true
        val interrupting = repository {
            if (cancelNext) {
                cancelNext = false
                throw CancellationException("注入中断")
            }
        }
        val cancelled = runCatching { interrupting.apply(plan) }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_senses"))
        assertEquals(0, count("vocabulary_groups"))
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("en") ?: 0L)
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("ja") ?: 0L)

        // Failure injected between dictionary and membership writes.
        val failed = repository { throw IllegalStateException("注入写入失败") }.apply(plan)
        assertTrue(failed is VocabularyCombinedApplyOutcome.Failed)
        assertTrue((failed as VocabularyCombinedApplyOutcome.Failed).reason.contains("未写入任何更改"))
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("vocabulary_senses"))
        assertEquals(0, count("vocabulary_groups"))
        assertEquals(0, count("vocabulary_memberships"))
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("en") ?: 0L)
        assertEquals(0L, database.lexemeDao().dictionaryRevisionFor("ja") ?: 0L)

        // The same accepted plan retries successfully and commits both uses once.
        val retried = repository().apply(plan)
        assertTrue(retried is VocabularyCombinedApplyOutcome.Applied)
        assertEquals(3, count("vocabulary_entries"))
        assertEquals(3, count("vocabulary_senses"))
        assertEquals(2, count("vocabulary_groups"))
        assertEquals(3, count("vocabulary_memberships"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
        assertEquals(listOf("harmony"), memberForms("en", groupKey))
        assertEquals(listOf("夜", "空"), memberForms("ja", "夜間"))
    }

    @Test
    fun unresolvedJapaneseBindingCanBeResolvedExplicitlyBeforeCommittingBothUses() = runBlocking {
        val source = "headword,language,pos,meaning,kana,group\n" +
            "ふぃるむ,ja,名詞,胶卷,ふぃるむ,N5\n"
        val mapping = VocabularyColumnMapping(
            headword = 0,
            language = 1,
            partOfSpeech = 2,
            meaning = 3,
            kana = 4,
            group = 5,
        )
        val rows = combinedRows(source, mapping)
        val sourceIdentity = VocabularyHeadIdentity("ja", "ふぃるむ")
        val unresolved = repository().plan(rows)
        val unresolvedHead = unresolved.dictionaryPlan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UNRESOLVED, unresolvedHead.status)
        assertTrue(unresolvedHead.bindingUnresolved)
        assertEquals(0, unresolved.newHeads)
        assertEquals(listOf("フィルム"), unresolvedHead.bindingCandidates.map { it.identity.normalizedForm })

        val resolvedPlan = repository().plan(
            rows,
            VocabularyImportResolutions(
                bindings = mapOf(sourceIdentity to VocabularyBindingResolution.KeepSeparate),
            ),
        )
        val resolvedHead = resolvedPlan.dictionaryPlan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, resolvedHead.status)
        assertEquals(1, resolvedPlan.newHeads)
        assertEquals(1, resolvedPlan.membershipAdditions)
        val outcome = repository().apply(resolvedPlan)
        assertTrue(outcome is VocabularyCombinedApplyOutcome.Applied)
        val dao = database.vocabularyDictionaryDao()
        assertNotNull(dao.entry("ja", "ふぃるむ"))
        assertNull(dao.entry("ja", "フィルム"))
        assertEquals("胶卷", dao.senses("ja", "ふぃるむ").single().meaning)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
        assertEquals(listOf("ふぃるむ"), memberForms("ja", "n5"))
    }

    // --- helpers ------------------------------------------------------------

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
            listOf(
                VocabularySenseEntity(
                    language = language,
                    normalizedForm = normalized,
                    senseOrder = 0,
                    partOfSpeech = pos,
                    meaning = meaning,
                    ipa = ipa,
                    reading = null,
                ),
            ),
        )
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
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

    private fun groupRow(language: String, groupKey: String): Triple<String, String, Boolean>? =
        database.openHelper.readableDatabase.query(
            "SELECT groupKey, displayName, selected FROM vocabulary_groups " +
                "WHERE language = ? AND groupKey = ?",
            arrayOf(language, groupKey),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            Triple(cursor.getString(0), cursor.getString(1), cursor.getInt(2) != 0)
        }
}
