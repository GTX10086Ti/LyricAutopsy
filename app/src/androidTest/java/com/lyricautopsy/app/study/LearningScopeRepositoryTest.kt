package com.lyricautopsy.app.study

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 13 Room contracts: default ALL, reference-only exclusion, group
 * preview encountered matches vs management counts, atomic per-language apply,
 * reopen, retained selections, explicit empty, stale rejection and rollback.
 */
@RunWith(AndroidJUnit4::class)
class LearningScopeRepositoryTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun absentStateIsAllAndDictionaryOnlyHeadsNeverCount() = runBlocking {
        val happy = database.lexemeDao().insertLexeme(lexeme("en", "happy"))
        val rain = database.lexemeDao().insertLexeme(lexeme("en", "rain"))
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "habit", "habit", "habit"),
        )
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "half", "half", "half"),
        )

        val repository = RoomLearningScopeRepository(database)
        val loaded = repository.load("en")
        val summary = ReviewRepositoryImpl(database.lexemeDao())
            .observeLanguageSummaries(SCOPE_FIXED_NOW)
            .first()
            .single { it.tag == "en" }
        val entries = ReviewRepositoryImpl(database.lexemeDao())
            .observeLexemeEntries(SCOPE_FIXED_NOW)
            .first()
            .filter { it.languageTag == "en" }

        assertEquals(ScopeMode.ALL, loaded.savedMode)
        assertEquals(emptySet<String>(), loaded.savedSelectedKeys)
        assertEquals(2, loaded.savedTotal) // happy + rain, never habit/half
        assertEquals(2, summary.inScope)
        assertEquals(2, summary.newCount)
        assertEquals(0, summary.due)
        assertEquals(setOf(happy, rain), entries.map { it.lexemeId }.toSet())
        // Presets are named in the editor with zero memberships/encounters.
        val ielts = loaded.groups.single { it.groupKey == "ielts" }
        assertEquals(0, ielts.memberCount)
        assertEquals(0, ielts.encounteredCount)
    }

    @Test
    fun scopeRowEncounteredMatchesDifferFromManagementMembershipCount() = runBlocking {
        database.lexemeDao().insertLexeme(lexeme("en", "happy"))
        database.lexemeDao().insertLexeme(lexeme("en", "rain"))
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
        )
        database.vocabularyMembershipDao().insertMemberships(
            listOf(
                VocabularyMembershipEntity("en", "ielts", "happy"),
                VocabularyMembershipEntity("en", "ielts", "rain"),
                VocabularyMembershipEntity("en", "ielts", "habit"), // unmatched head
            ),
        )

        val managementCount = database.vocabularyDao().observeGroups("en").first().single().memberCount
        val scopeRow = database.studyScopeDao().scopeGroups("en").single()

        assertEquals(3, managementCount)
        assertEquals(3, scopeRow.memberCount)
        assertEquals(2, scopeRow.encounteredCount)

        val repository = RoomLearningScopeRepository(database)
        val proposal = repository.preview("en", ScopeMode.SELECTED, setOf("ielts"))
        assertEquals(2, proposal.proposedTotal)
        assertEquals(2, proposal.groups.single { it.groupKey == "ielts" }.encounteredCount)
    }

    @Test
    fun previewIeltsPlusCet4AppliesAtomicallyReopensAndLeavesJapaneseAlone() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)

        val loaded = repository.load("en")
        val japaneseBefore = repository.load("ja")
        assertEquals(ScopeMode.SELECTED, loaded.savedMode)
        assertEquals(setOf("ielts"), loaded.savedSelectedKeys)
        assertEquals(4, loaded.savedTotal)
        assertEquals(4, loaded.groups.single { it.groupKey == "ielts" }.encounteredCount)
        assertEquals(4, loaded.groups.single { it.groupKey == "cet-4" }.encounteredCount)
        assertEquals(setOf("n5", "n4"), japaneseBefore.savedSelectedKeys)
        assertEquals(3, japaneseBefore.savedTotal)
        assertEquals(0, japaneseBefore.groups.single { it.groupKey == "n2" }.encounteredCount)
        assertEquals(1, japaneseBefore.groups.single { it.groupKey == "n2" }.memberCount)

        val proposal = repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4"))
        assertEquals(4, proposal.savedTotal)
        assertEquals(7, proposal.proposedTotal) // happy counted once

        val outcome = repository.apply(proposal)
        assertTrue(outcome is ScopeApplyOutcome.Applied)

        // Persisted atomically: mode + selected flags, dictionaryRevision untouched.
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-6'"))
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='ja'"))
        assertEquals(2, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='ja'"))

        // Reopen with a fresh repository instance returns the same choice.
        val reopened = RoomLearningScopeRepository(database).load("en")
        assertEquals(ScopeMode.SELECTED, reopened.savedMode)
        assertEquals(setOf("ielts", "cet-4"), reopened.savedSelectedKeys)
        assertEquals(7, reopened.savedTotal)

        val review = ReviewRepositoryImpl(database.lexemeDao())
        val summaries = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first()
        val english = summaries.single { it.tag == "en" }
        val japanese = summaries.single { it.tag == "ja" }
        assertEquals(1, english.due)
        assertEquals(4, english.newCount)
        assertEquals(7, english.inScope)
        assertEquals(1, japanese.due)
        assertEquals(2, japanese.newCount)
        assertEquals(3, japanese.inScope)

        val entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
        val englishEntries = entries.filter { it.languageTag == "en" }
        val japaneseEntries = entries.filter { it.languageTag == "ja" }
        // four new (happy, rain, light, dream) + harbor due = five English cards
        assertEquals(5, englishEntries.size)
        assertEquals(listOf("dream", "happy", "harbor", "light", "rain"), englishEntries.map { it.normalizedForm })
        // Japanese unchanged: 夜 new, 空 new, 心 due = three cards
        assertEquals(3, japaneseEntries.size)
        assertEquals(
            listOf(ids.yoru, ids.sora, ids.kokoro).toSet(),
            japaneseEntries.map { it.lexemeId }.toSet(),
        )
        assertEquals(8, entries.size)
        assertEquals(english.due + english.newCount, englishEntries.size)
        assertEquals(japanese.due + japanese.newCount, japaneseEntries.size)
        assertEquals(
            5,
            ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "en").orderedLexemeIds.size,
        )
        assertEquals(8, ReviewQueueState.fromEntries(entries, ReviewQueueMode.MIXED).orderedLexemeIds.size)
    }

    @Test
    fun returningToAllRetainsPriorSelectedGroupsAndSelectedRestoresThem() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        val selected = repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4"))
        assertTrue(repository.apply(selected) is ScopeApplyOutcome.Applied)

        // Switching to ALL keeps the stored selected flags and selects all 8.
        val allProposal = repository.preview("en", ScopeMode.ALL, setOf("ielts", "cet-4"))
        assertEquals(7, allProposal.savedTotal)
        assertEquals(8, allProposal.proposedTotal)
        assertTrue(repository.apply(allProposal) is ScopeApplyOutcome.Applied)

        val afterAll = RoomLearningScopeRepository(database).load("en")
        assertEquals(ScopeMode.ALL, afterAll.savedMode)
        assertEquals(setOf("ielts", "cet-4"), afterAll.savedSelectedKeys)
        assertEquals(8, afterAll.savedTotal)
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))

        // Returning to SELECTED uses those retained choices without re-picking.
        val back = repository.preview("en", ScopeMode.SELECTED, afterAll.savedSelectedKeys)
        assertEquals(8, back.savedTotal)
        assertEquals(7, back.proposedTotal)
        assertTrue(repository.apply(back) is ScopeApplyOutcome.Applied)
        assertEquals(7, RoomLearningScopeRepository(database).load("en").savedTotal)
    }

    @Test
    fun explicitEmptySelectionIsAllowedAndZeroLeavesJapaneseCards() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        val empty = repository.preview("en", ScopeMode.SELECTED, emptySet())
        assertEquals(4, empty.savedTotal)
        assertEquals(0, empty.proposedTotal)
        assertTrue(repository.apply(empty) is ScopeApplyOutcome.Applied)

        val reopened = repository.load("en")
        assertEquals(ScopeMode.SELECTED, reopened.savedMode)
        assertEquals(emptySet<String>(), reopened.savedSelectedKeys)
        assertEquals(0, reopened.savedTotal)

        val review = ReviewRepositoryImpl(database.lexemeDao())
        val summaries = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first()
        val english = summaries.single { it.tag == "en" }
        assertEquals(0, english.due)
        assertEquals(0, english.newCount)
        assertEquals(0, english.inScope)
        val japanese = summaries.single { it.tag == "ja" }
        assertEquals(1, japanese.due)
        assertEquals(2, japanese.newCount)
        assertEquals(3, japanese.inScope)
        val entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
        assertEquals(0, entries.count { it.languageTag == "en" })
        assertEquals(3, entries.count { it.languageTag == "ja" })
        assertEquals(3, entries.size) // mixed queue retains three Japanese cards
        assertEquals(3, ReviewQueueState.fromEntries(entries, ReviewQueueMode.MIXED).orderedLexemeIds.size)
        assertEquals(0, ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "en").orderedLexemeIds.size)

        // A FORCE exception shows up in the explicit empty preview as its real count.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (${reopenedLexeme("rain")}, 'FORCE')",
        )
        val forced = repository.preview("en", ScopeMode.SELECTED, emptySet())
        assertEquals(1, forced.savedTotal) // the forced card is in saved scope too
        assertEquals(1, forced.proposedTotal)
    }

    @Test
    fun staleGroupOrMembershipSelectionIsRejectedWithZeroWritesThenRefreshes() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        val proposal = repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4"))
        assertEquals(7, proposal.proposedTotal)

        // Membership changes after preview: clear CET-4's memberships.
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM vocabulary_memberships WHERE language='en' AND groupKey='cet-4'",
        )
        val rejected = repository.apply(proposal)
        assertTrue(rejected is ScopeApplyOutcome.Stale)
        // Zero writes: mode, selected flags and revision stay exactly as seeded.
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_memberships WHERE language='en' AND groupKey='cet-4'"))

        // Refreshed preview reflects live memberships and then commits.
        val refreshed = repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4"))
        assertEquals(4, refreshed.proposedTotal)
        assertTrue(repository.apply(refreshed) is ScopeApplyOutcome.Applied)
        assertEquals(setOf("ielts", "cet-4"), repository.load("en").savedSelectedKeys)

        // A selected flag changed elsewhere is also stale for the old snapshot.
        val flagProposal = repository.preview("en", ScopeMode.SELECTED, setOf("ielts"))
        database.openHelper.writableDatabase.execSQL(
            "UPDATE vocabulary_groups SET selected = 1 WHERE language='en' AND groupKey='cet-6'",
        )
        assertTrue(repository.apply(flagProposal) is ScopeApplyOutcome.Stale)
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))
    }

    @Test
    fun failedApplyRollsBackModeSelectionAndPresetCreationThenRetrySucceeds() = runBlocking {
        database.seedAfterTheRainFixture()
        var failNext = true
        val repository = RoomLearningScopeRepository(database) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("注入保存失败")
            }
        }
        // TOEFL is a preset that has not been persisted yet.
        val proposal = repository.preview("en", ScopeMode.ALL, setOf("ielts", "toefl"))
        assertEquals(8, proposal.proposedTotal)
        val outcome = repository.apply(proposal)
        assertTrue(outcome is ScopeApplyOutcome.Failed)
        assertTrue((outcome as ScopeApplyOutcome.Failed).reason.contains("未写入任何更改"))

        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_groups WHERE language='en' AND groupKey='toefl'"))

        // Same proposal retries successfully and persists the preset on first use.
        assertTrue(repository.apply(proposal) is ScopeApplyOutcome.Applied)
        assertEquals("ALL", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='toefl'"))
    }

    @Test
    fun dueEqualityFutureMasteredHiddenAndPreferencesFollowTheEligibilityTable() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val review = ReviewRepositoryImpl(database.lexemeDao())

        // Seeded IELTS: harbor due exactly now, fade future, quiet mastered unrated, happy new.
        var english = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(1, english.due)
        assertEquals(1, english.newCount)
        assertEquals(4, english.inScope)
        var entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first()
            .filter { it.languageTag == "en" }
        assertEquals(listOf("happy", "harbor"), entries.map { it.normalizedForm })
        assertTrue(entries.none { it.lexemeId == ids.fade }) // future card excluded
        assertTrue(entries.none { it.lexemeId == ids.quiet }) // mastered unrated excluded

        // Mastered due card still reviews inside scope; hidden affects visibility only.
        database.reviewStateDao().upsertState(
            com.lyricautopsy.app.data.ReviewStateEntity(
                lexemeId = ids.quiet,
                lastRating = "KNOW",
                lastReviewedAt = SCOPE_FIXED_NOW - 1_000,
                dueAt = SCOPE_FIXED_NOW,
                reviewCount = 1,
                updatedAt = SCOPE_FIXED_NOW,
            ),
        )
        english = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(2, english.due) // harbor + mastered due quiet
        assertEquals(1, english.newCount) // quiet still not new
        assertEquals(4, english.inScope)
        entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first().filter { it.languageTag == "en" }
        assertEquals(listOf("happy", "harbor", "quiet"), entries.map { it.normalizedForm })

        // Add CET-4: hidden rain is still new and eligible.
        val repository = RoomLearningScopeRepository(database)
        assertTrue(
            repository.apply(repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4")))
                is ScopeApplyOutcome.Applied,
        )
        english = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(2, english.due)
        assertEquals(4, english.newCount) // happy, rain(hidden), light, dream
        assertEquals(7, english.inScope)
        entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first().filter { it.languageTag == "en" }
        assertTrue(ids.rain in entries.map { it.lexemeId })

        // IGNORE removes a due card; FORCE includes an outside future/mastered card
        // without making it new or due.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (${ids.harbor}, 'IGNORE')",
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (${ids.silver}, 'FORCE')",
        )
        english = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(1, english.due) // quiet only; ignored harbor excluded
        assertEquals(5, english.newCount) // 4 + forced silver new
        assertEquals(7, english.inScope) // 7 - harbor + silver
        entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first().filter { it.languageTag == "en" }
        assertTrue(entries.none { it.lexemeId == ids.harbor })
        assertEquals(6, entries.size)

        // FORCE on a future and a mastered card never makes them due/new.
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (${ids.fade}, 'FORCE')",
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (${ids.quiet}, 'FORCE')",
        )
        val afterForce = review.observeLanguageSummaries(SCOPE_FIXED_NOW).first().single { it.tag == "en" }
        assertEquals(1, afterForce.due) // fade future and quiet no longer due? quiet due still yes -> 1
        assertEquals(5, afterForce.newCount)
        entries = review.observeLexemeEntries(SCOPE_FIXED_NOW).first().filter { it.languageTag == "en" }
        assertTrue(entries.none { it.lexemeId == ids.fade })
    }

    @Test
    fun wordAndSongScopeSeamReuseTheSameProjection() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        val trackId = database.seedAfterTheRainSong(ids)
        val eligibility = RoomStudyEligibilityRepository(database)

        val happyRow = database.studyScopeDao().observeLexemeScope(ids.happy, SCOPE_FIXED_NOW).first()
        assertTrue(happyRow!!.isInScope)
        assertTrue(happyRow.isMarked)
        assertTrue(happyRow.isNewCard)
        val quietRow = database.studyScopeDao().observeLexemeScope(ids.quiet, SCOPE_FIXED_NOW).first()!!
        assertTrue(quietRow.isInScope)
        assertFalse(quietRow.isMarked)

        var trackScope = eligibility.observeTrackScope(trackId, SCOPE_FIXED_NOW).first()
        assertEquals(TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 4, markedLexemes = 3), trackScope)

        val repository = RoomLearningScopeRepository(database)
        assertTrue(
            repository.apply(repository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4")))
                is ScopeApplyOutcome.Applied,
        )
        trackScope = eligibility.observeTrackScope(trackId, SCOPE_FIXED_NOW).first()
        assertEquals(TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 7, markedLexemes = 6), trackScope)
    }

    private suspend fun reopenedLexeme(form: String): Long =
        requireNotNull(database.lexemeDao().findLexeme("en", form)).lexemeId

    private fun lexeme(language: String, form: String) = LexemeEntity(
        externalUuid = "lexeme-${System.nanoTime()}-$language-$form",
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = null,
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = SCOPE_FIXED_NOW,
    )

    private fun stringValue(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun intValue(sql: String): Int =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else -1
        }
}
