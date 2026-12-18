package com.lyricautopsy.app.vocabulary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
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
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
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
 * Ticket 06 at the real Room seam: dictionary-only plan/apply, incremental
 * updates, partial blank/omitted values, duplicate/sense handling, language
 * isolation, learner-data preservation, rollback, stale rejection and the
 * imported fallback overlay (including removal fallback).
 */
@RunWith(AndroidJUnit4::class)
class VocabularyDictionaryImportRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "ticket06-dictionary-import-test.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var reviewStateDao: ReviewStateDao
    private lateinit var repository: UserContentRepository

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
                repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
            }

    private fun reopen() {
        database.close()
        database = open()
    }

    private fun repository(
        failureHook: () -> Unit = {},
    ): RoomVocabularyDictionaryImportRepository =
        RoomVocabularyDictionaryImportRepository(database, failureHook)

    private fun dictionaryRows(
        source: String,
        mapping: VocabularyColumnMapping,
        delimiter: VocabularyImportDelimiter = VocabularyImportDelimiter.CSV,
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = delimiter,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private val enMapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
        kana = 5,
    )

    @Test
    fun dictionaryOnlyImportAddsMatchesUpdatesRetainsAndBumpsEachAffectedLanguageOnce() = runBlocking {
        seedEntry("en", "saw", "saw", sense("noun", "锯", "/sɔː/"))
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        // An existing SELECTED scope row must never be rewritten by a dictionary bump.
        database.vocabularyDictionaryDao().ensureLanguageState("en")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE vocabulary_language_state SET scopeMode = 'SELECTED', dictionaryRevision = 4 WHERE language = 'en'",
        )

        val rows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "saw,en,noun,锯,/sɔː/,\n" +
                "rain,en,noun,雨水,/reɪn/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n" +
                "habit,en,noun,习惯,/ˈhæbɪt/,\n" +
                "心臓,ja,名詞,心脏,,しんぞう\n" +
                "フィルム,ja,名詞,胶卷,,フィルム\n",
            enMapping,
        )
        val repo = repository()
        val plan = repo.plan(rows)
        assertEquals(4, plan.additions)
        assertEquals(2, plan.matches)
        assertEquals(1, plan.updated)
        assertEquals(1, plan.retained)
        assertEquals(1, plan.changedFields)
        assertEquals(4, plan.addedSenses)
        assertEquals(0, plan.unresolved)
        assertEquals(listOf("en", "ja"), plan.affectedLanguages)

        val outcome = repo.apply(plan)
        assertTrue(outcome is VocabularyDictionaryApplyOutcome.Applied)
        val summary = (outcome as VocabularyDictionaryApplyOutcome.Applied).summary
        assertEquals(4, summary.additions)
        assertEquals(2, summary.matches)
        assertEquals(1, summary.updated)
        assertEquals(1, summary.retained)
        assertEquals(1, summary.changedFields)

        // Entries and ordered senses are exactly the accepted snapshot.
        assertEquals(
            listOf("habit", "happy", "rain", "saw"),
            database.vocabularyDictionaryDao().entriesForLanguage("en").map { it.normalizedForm }.sorted(),
        )
        assertEquals("happy", database.vocabularyDictionaryDao().entry("en", "happy")!!.displayForm)
        assertEquals("/ˈhæpi/", database.vocabularyDictionaryDao().senses("en", "happy").single().ipa)
        val rain = database.vocabularyDictionaryDao().senses("en", "rain").single()
        assertEquals("雨水", rain.meaning)
        assertEquals("/reɪn/", rain.ipa)
        assertEquals("noun", rain.partOfSpeech)
        assertEquals(listOf("フィルム", "心臓"), database.vocabularyDictionaryDao().entriesForLanguage("ja").map { it.normalizedForm }.sorted())

        // Revision bumps once per affected language; the existing scope survives.
        assertEquals(5L, lexemeDao.dictionaryRevisionFor("en"))
        val enState = database.openHelper.readableDatabase.query(
            "SELECT scopeMode, dictionaryRevision FROM vocabulary_language_state WHERE language = 'en'",
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getLong(1)
        }
        assertEquals("SELECTED" to 5L, enState)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(
            listOf("フィルム", "心臓", "habit", "happy", "rain", "saw").sorted(),
            (lexemeDao.importedHeadwordsFor("en") + lexemeDao.importedHeadwordsFor("ja")).sorted(),
        )

        // Repeating unchanged input is a no-op: no duplicate rows and no bump.
        val countsBefore = dictionaryCounts()
        val repeatedPlan = repo.plan(rows)
        assertFalse(repeatedPlan.hasChanges)
        assertEquals(0, repeatedPlan.additions)
        assertEquals(0, repeatedPlan.updated)
        assertEquals(6, repeatedPlan.matches)
        assertEquals(6, repeatedPlan.retained)
        val repeated = repo.apply(repeatedPlan)
        val repeatedSummary = (repeated as VocabularyDictionaryApplyOutcome.Applied).summary
        assertEquals(0, repeatedSummary.additions)
        assertEquals(0, repeatedSummary.updated)
        assertEquals(6, repeatedSummary.retained)
        assertEquals(countsBefore, dictionaryCounts())
        assertEquals(5L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
    }

    @Test
    fun repeatedPartialUpdatesKeepPriorIpaAbsentHeadsAndSeparateSameSpellingLanguages() = runBlocking {
        val repo = repository()
        val first = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "saw,en,noun,锯,/sɔː/,\n" +
                    "habit,en,noun,习惯,/ˈhæbɪt/,\n",
                enMapping,
            ),
        )
        assertTrue(repo.apply(first) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("en"))

        // Renamed file: blank IPA cell keeps prior IPA; absent head (saw) stays.
        val blankIpa = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "habit,en,noun,嗜好,,\n",
                enMapping,
            ),
        )
        val blankHead = blankIpa.languages.single().heads.single()
        assertEquals(
            listOf(sense("noun", "嗜好", "/ˈhæbɪt/")),
            blankHead.proposedSenses,
        )
        assertEquals(1, blankIpa.updated)
        assertTrue(repo.apply(blankIpa) is VocabularyDictionaryApplyOutcome.Applied)
        val habit = database.vocabularyDictionaryDao().senses("en", "habit").single()
        assertEquals("嗜好", habit.meaning)
        assertEquals("/ˈhæbɪt/", habit.ipa)
        assertEquals("saw", database.vocabularyDictionaryDao().entry("en", "saw")!!.normalizedForm)
        assertEquals("/sɔː/", database.vocabularyDictionaryDao().senses("en", "saw").single().ipa)
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("en"))

        // Omitted IPA column: same preservation, revision only moves on change.
        val omittedIpa = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning\nhabit,en,noun,癖好\n",
                VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3),
            ),
        )
        val omittedHead = omittedIpa.languages.single().heads.single()
        assertEquals(listOf(sense("noun", "癖好", "/ˈhæbɪt/")), omittedHead.proposedSenses)
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "嗜好", "癖好")),
            omittedHead.fieldChanges,
        )
        assertTrue(repo.apply(omittedIpa) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals("癖好", database.vocabularyDictionaryDao().senses("en", "habit").single().meaning)
        assertEquals("/ˈhæbɪt/", database.vocabularyDictionaryDao().senses("en", "habit").single().ipa)
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))

        // Same spelling in another language stays a separate identity.
        val japanese = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\nsaw,ja,名詞,锯,,のこぎり\n",
                enMapping,
            ),
        )
        assertEquals(1, japanese.additions)
        assertEquals("ja", japanese.languages.single().language)
        assertTrue(repo.apply(japanese) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals("/sɔː/", database.vocabularyDictionaryDao().senses("en", "saw").single().ipa)
        val jaSaw = database.vocabularyDictionaryDao().senses("ja", "saw").single()
        assertEquals("名詞", jaSaw.partOfSpeech)
        assertEquals("锯", jaSaw.meaning)
        assertEquals("のこぎり", jaSaw.reading)
        assertNull(jaSaw.ipa)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))

        // Repeating the same accepted rows again persists nothing new.
        val counts = dictionaryCounts()
        val replayPlan = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning\nhabit,en,noun,癖好\n",
                VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3),
            ),
        )
        assertFalse(replayPlan.hasChanges)
        assertEquals(
            VocabularyDictionaryAppliedSummary(
                listOf(
                    VocabularyLanguageAppliedSummary(
                        language = "en",
                        additions = 0,
                        matches = 1,
                        updated = 0,
                        retained = 1,
                        addedSenses = 0,
                        changedFields = 0,
                        retainedValues = 3,
                        unresolved = 0,
                    ),
                ),
            ),
            (repo.apply(replayPlan) as VocabularyDictionaryApplyOutcome.Applied).summary,
        )
        assertEquals(counts, dictionaryCounts())
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
    }

    @Test
    fun importKeepsLearnerDataOccurrencesAndSchedulesSeparateAndFeedsImportedFallback() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(
            line = line,
            form = "linger",
            language = "en",
            uuid = UUID,
            baseMeaning = "逗留",
            ipa = null,
            reading = null,
        )
        repository.setNote(lexemeId, "保留笔记")
        repository.addTag(lexemeId, "重点")
        repository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        repository.setHidden(lexemeId, true)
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
        val lexemeBefore = lexemeDao.findByExternalUuid(UUID)!!
        val occurrencesBefore = lexemeDao.occurrences()
        val countsBefore = libraryCounts()
        val entriesBefore = lexemeDao.observeLexemeEntries(listOf("en"), NOW).first()
        val contentBefore = repository.observeContent(lexemeId).first()!!

        val repo = repository()
        val plan = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "linger,en,verb,久久不散,/ˈlɪŋɡə/,\n" +
                    "happy,en,adjective,高兴,/ˈhæpi/,\n",
                enMapping,
            ),
        )
        assertEquals(2, plan.additions)
        assertEquals(2, plan.addedSenses)
        val outcome = repo.apply(plan)
        assertTrue(outcome is VocabularyDictionaryApplyOutcome.Applied)

        // Built-in lexeme columns and occurrences are untouched by the import.
        assertEquals(lexemeBefore, lexemeDao.findByExternalUuid(UUID))
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        val contentAfter = repository.observeContent(lexemeId).first()!!
        assertEquals(contentBefore, contentAfter)
        assertEquals("保留笔记", contentAfter.note)
        assertEquals(listOf("重点"), repository.observeTags(lexemeId).first())
        assertEquals(Familiarity.LEARNING, contentAfter.familiarity)
        assertTrue(contentAfter.hidden)
        val stateAfter = reviewStateDao.stateFor(lexemeId)!!
        assertEquals(dueAt, stateAfter.dueAt)
        assertEquals(3, stateAfter.reviewCount)
        assertEquals("FUZZY", stateAfter.lastRating)
        assertEquals(countsBefore, libraryCounts())
        assertEquals(entriesBefore, lexemeDao.observeLexemeEntries(listOf("en"), NOW).first())

        // Dictionary count includes the unmatched head happy too.
        assertEquals(2, database.vocabularyDao().observeEntryCount("en").first())

        // Effective fields: correction → built-in → imported → missing.
        val imported = importedLexemeFields(lexemeDao.observeImportedSenseRows("en", "linger").first())!!
        assertEquals("久久不散", imported.meaning)
        assertEquals("/ˈlɪŋɡə/", imported.ipa)
        assertEquals("verb", imported.partOfSpeech)
        val builtInResolution = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexemeAfterImport().baseMeaning,
            builtInIpa = lexemeAfterImport().ipa,
            builtInReading = null,
            builtInPartOfSpeech = lexemeAfterImport().partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
        )
        // Built-in meaning wins over the conflicting imported meaning; the
        // missing IPA falls back to the imported value with provenance.
        assertEquals("逗留", builtInResolution.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, builtInResolution.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", builtInResolution.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, builtInResolution.pronunciation.origin)

        repository.setOverride(lexemeId, UserOverrideField.MEANING, "我的纠正")
        val corrected = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexemeAfterImport().baseMeaning,
            builtInIpa = lexemeAfterImport().ipa,
            builtInReading = null,
            builtInPartOfSpeech = lexemeAfterImport().partOfSpeech,
            meaningOverride = repository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
        )
        assertEquals("我的纠正", corrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", corrected.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, corrected.pronunciation.origin)

        // Removal fallback (prepared for Ticket 11): deleting the dictionary
        // row removes the imported fallback; the surviving correction still
        // shows, and resetting it reveals the built-in value, never old import.
        // Simulates the Ticket 11 removal path at the table level: deleting the
        // entry cascades to its senses only.
        database.openHelper.writableDatabase.execSQL("DELETE FROM vocabulary_entries WHERE language = 'en'")
        val importedAfterRemoval = importedLexemeFields(
            lexemeDao.observeImportedSenseRows("en", "linger").first(),
        )
        assertNull(importedAfterRemoval)
        val afterRemovalWithCorrection = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexemeAfterImport().baseMeaning,
            builtInIpa = lexemeAfterImport().ipa,
            builtInReading = null,
            builtInPartOfSpeech = lexemeAfterImport().partOfSpeech,
            meaningOverride = repository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            ipaOverride = null,
            readingOverride = null,
            imported = importedAfterRemoval,
        )
        assertEquals("我的纠正", afterRemovalWithCorrection.meaning.value)
        assertTrue(afterRemovalWithCorrection.pronunciation.isMissing)

        repository.clearOverride(lexemeId, UserOverrideField.MEANING)
        val afterReset = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexemeAfterImport().baseMeaning,
            builtInIpa = lexemeAfterImport().ipa,
            builtInReading = null,
            builtInPartOfSpeech = lexemeAfterImport().partOfSpeech,
            meaningOverride = repository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            ipaOverride = null,
            readingOverride = null,
            imported = importedAfterRemoval,
        )
        assertEquals("逗留", afterReset.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, afterReset.meaning.origin)
        assertTrue(afterReset.pronunciation.isMissing)
        assertNull(lexemeDao.findByExternalUuid(UUID)!!.ipa)
    }

    @Test
    fun injectedFailureRollsBackEveryEntrySenseAndRevisionAndRetryCommitsOnce() = runBlocking {
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        database.vocabularyDictionaryDao().ensureLanguageState("en")
        database.openHelper.writableDatabase.execSQL(
            "UPDATE vocabulary_language_state SET dictionaryRevision = 3 WHERE language = 'en'",
        )
        val rows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "rain,en,noun,雨水,/reɪn/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n",
            enMapping,
        )
        val repo = repository()
        val plan = repo.plan(rows)
        assertEquals(1, plan.additions)
        assertEquals(1, plan.updated)

        val failing = RoomVocabularyDictionaryImportRepository(database) {
            throw IllegalStateException("injected write failure")
        }
        val failed = failing.apply(plan)
        assertTrue(failed is VocabularyDictionaryApplyOutcome.Failed)
        assertTrue((failed as VocabularyDictionaryApplyOutcome.Failed).reason.contains("未写入任何更改"))

        // Everything rolled back: no happy, unchanged rain, unchanged revision.
        val dao = database.vocabularyDictionaryDao()
        assertNull(dao.entry("en", "happy"))
        assertEquals("雨", dao.senses("en", "rain").single().meaning)
        assertEquals("/reɪn/", dao.senses("en", "rain").single().ipa)
        assertTrue(dao.senses("en", "happy").isEmpty())
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(listOf("rain"), dao.entriesForLanguage("en").map { it.normalizedForm })

        // Reopening after the failed write still shows the last committed state.
        reopen()
        val reopenedDao = database.vocabularyDictionaryDao()
        assertNull(reopenedDao.entry("en", "happy"))
        assertEquals("雨", reopenedDao.senses("en", "rain").single().meaning)
        assertEquals("/reɪn/", reopenedDao.senses("en", "rain").single().ipa)
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(listOf("rain"), reopenedDao.entriesForLanguage("en").map { it.normalizedForm })

        // Retrying the same accepted plan after the failure commits once.
        val retried = repository().apply(plan)
        assertTrue(retried is VocabularyDictionaryApplyOutcome.Applied)
        assertNotNull(reopenedDao.entry("en", "happy"))
        assertEquals("雨水", reopenedDao.senses("en", "rain").single().meaning)
        assertEquals("/reɪn/", reopenedDao.senses("en", "rain").single().ipa)
        assertEquals(4L, lexemeDao.dictionaryRevisionFor("en"))
        val counts = dictionaryCounts()
        // The already-applied plan is stale now and writes nothing.
        val replay = repository().apply(plan)
        assertTrue(replay is VocabularyDictionaryApplyOutcome.Stale)
        assertEquals(counts, dictionaryCounts())
        assertEquals(4L, lexemeDao.dictionaryRevisionFor("en"))
    }

    @Test
    fun stalePlanIsRejectedWithoutWritesAfterRelevantValueChanges() = runBlocking {
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        val rows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "rain,en,noun,雨水,/reɪn/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n",
            enMapping,
        )
        val repo = repository()
        val plan = repo.plan(rows)
        assertEquals(1, plan.additions)
        assertEquals(1, plan.updated)

        // A relevant dictionary value changes after preview: the planned head
        // happy is inserted and rain's sense changes behind the plan's back.
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "happy", "HAPPY", "happy"),
        )
        database.vocabularyDictionaryDao().deleteSenses("en", "rain")
        database.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "rain", 0, "noun", "另一释义", null, null)),
        )

        val outcome = repo.apply(plan)
        assertTrue(outcome is VocabularyDictionaryApplyOutcome.Stale)
        assertTrue((outcome as VocabularyDictionaryApplyOutcome.Stale).reason.contains("刷新预览"))
        assertEquals("HAPPY", database.vocabularyDictionaryDao().entry("en", "happy")!!.displayForm)
        assertTrue(database.vocabularyDictionaryDao().senses("en", "happy").isEmpty())
        assertEquals("另一释义", database.vocabularyDictionaryDao().senses("en", "rain").single().meaning)
        assertEquals(0L, lexemeDao.dictionaryRevisionFor("en") ?: 0L)

        // Revision-only change (another dictionary commit) is stale as well.
        val secondPlan = repo.plan(rows)
        val dao = database.vocabularyDictionaryDao()
        dao.ensureLanguageState("en")
        dao.bumpDictionaryRevision("en")
        val second = repo.apply(secondPlan)
        assertTrue(second is VocabularyDictionaryApplyOutcome.Stale)
        assertEquals("HAPPY", dao.entry("en", "happy")!!.displayForm)
        assertEquals("另一释义", dao.senses("en", "rain").single().meaning)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("en"))
    }

    @Test
    fun committedDictionarySurvivesReopenAndJapaneseMultiSenseUpdatesKeepPairing() = runBlocking {
        val repo = repository()
        val first = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "明日,ja,名詞,明天,,あす\n" +
                    "明日,ja,副詞,将来,,あした\n" +
                    "saw,en,noun,锯,/sɔː/,\n",
                enMapping,
            ),
        )
        assertEquals(2, first.additions)
        assertTrue(repo.apply(first) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))

        reopen()
        val dao = database.vocabularyDictionaryDao()
        assertEquals(2, dao.senses("ja", "明日").size)
        assertEquals("あす", dao.senses("ja", "明日")[0].reading)
        assertEquals("あした", dao.senses("ja", "明日")[1].reading)
        assertEquals("/sɔː/", dao.senses("en", "saw").single().ipa)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("en"))

        // Reordered rows for an existing multi-sense head are a no-op.
        val reorderedRows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "明日,ja,副詞,将来,,あした\n" +
                "明日,ja,名詞,明天,,あす\n",
            enMapping,
        )
        val reordered = repository().plan(reorderedRows)
        assertFalse(reordered.hasChanges)
        val noOp = repository().apply(reordered)
        assertTrue(noOp is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(0, (noOp as VocabularyDictionaryApplyOutcome.Applied).summary.updated)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals("明天", dao.senses("ja", "明日")[0].meaning)
        assertEquals("将来", dao.senses("ja", "明日")[1].meaning)

        // Patch exactly one reading's meaning and persist it across reopen.
        val patchedRows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n明日,ja,名詞,明日,,あす\n",
            enMapping,
        )
        val patchPlan = repository().plan(patchedRows)
        assertEquals(1, patchPlan.updated)
        assertTrue(repository().apply(patchPlan) is VocabularyDictionaryApplyOutcome.Applied)
        reopen()
        val reopened = database.vocabularyDictionaryDao().senses("ja", "明日")
        assertEquals("明日", reopened[0].meaning)
        assertEquals("あす", reopened[0].reading)
        assertEquals("将来", reopened[1].meaning)
        assertEquals("あした", reopened[1].reading)
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))

        // Ambiguous conflict is deferred: old senses retained, nothing applied.
        val ambiguousRows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n明日,ja,,未来,,\n",
            enMapping,
        )
        val ambiguousPlan = repository().plan(ambiguousRows)
        val ambiguousHead = ambiguousPlan.languages.single().heads.single()
        assertTrue(ambiguousHead.hasUnresolved)
        assertFalse(ambiguousHead.hasChanges)
        assertTrue(repository().apply(ambiguousPlan) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals("明日", database.vocabularyDictionaryDao().senses("ja", "明日")[0].meaning)
    }

    @Test
    fun japaneseImportedKanaFillsMissingReadingWhileBuiltInMeaningWins() = runBlocking {
        val line = seedTrackAndLine("心臓の音がする。", language = "ja", trackUuid = "ja-song")
        seedLexeme(
            line = line,
            form = "心臓",
            language = "ja",
            uuid = JA_UUID,
            baseMeaning = "心脏；心",
            ipa = null,
            reading = null,
        )
        val repo = repository()
        val plan = repo.plan(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n心臓,ja,名詞,心脏,,しんぞう\n",
                enMapping,
            ),
        )
        assertTrue(repo.apply(plan) is VocabularyDictionaryApplyOutcome.Applied)
        val imported = importedLexemeFields(
            lexemeDao.observeImportedSenseRows("ja", "心臓").first(),
        )!!
        assertEquals("しんぞう", imported.reading)
        assertNull(imported.ipa)
        val builtIn = lexemeDao.findByExternalUuid(JA_UUID)!!
        assertNull(builtIn.reading)
        val resolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = builtIn.baseMeaning,
            builtInIpa = builtIn.ipa,
            builtInReading = builtIn.reading,
            builtInPartOfSpeech = builtIn.partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
        )
        assertEquals("心脏；心", resolved.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.meaning.origin)
        assertEquals("しんぞう", resolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.pronunciation.origin)
    }

    // --- fixtures & helpers -------------------------------------------------

    private suspend fun lexemeAfterImport(): LexemeEntity = lexemeDao.findByExternalUuid(UUID)!!

    private fun sense(
        pos: String?,
        meaning: String?,
        ipa: String? = null,
        reading: String? = null,
    ): VocabularySenseTuple = VocabularySenseTuple.normalized(pos, meaning, ipa, reading)

    private suspend fun seedEntry(
        language: String,
        normalized: String,
        display: String,
        vararg senses: VocabularySenseTuple,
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
        if (senses.isNotEmpty()) {
            dao.deleteSenses(language, normalized)
            dao.insertSenses(
                senses.mapIndexed { index, tuple ->
                    VocabularySenseEntity(
                        language = language,
                        normalizedForm = normalized,
                        senseOrder = index,
                        partOfSpeech = tuple.partOfSpeech,
                        meaning = tuple.meaning,
                        ipa = tuple.ipa,
                        reading = tuple.reading,
                    )
                },
            )
        }
    }

    private data class DictionaryCounts(
        val entries: Int,
        val senses: Int,
        val enEntries: List<String>,
        val jaEntries: List<String>,
        val enSenses: List<VocabularySenseEntity>,
        val jaSenses: List<VocabularySenseEntity>,
    )

    private suspend fun dictionaryCounts(): DictionaryCounts {
        val dao = database.vocabularyDictionaryDao()
        return DictionaryCounts(
            entries = dao.entriesForLanguage("en").size + dao.entriesForLanguage("ja").size,
            senses = dao.sensesForLanguage("en").size + dao.sensesForLanguage("ja").size,
            enEntries = dao.entriesForLanguage("en").map { it.normalizedForm },
            jaEntries = dao.entriesForLanguage("ja").map { it.normalizedForm },
            enSenses = dao.sensesForLanguage("en"),
            jaSenses = dao.sensesForLanguage("ja"),
        )
    }

    private data class LibraryCounts(
        val notes: Long,
        val tags: Long,
        val overrides: Long,
        val reviewStates: Long,
        val lexemes: Long,
        val occurrences: Long,
    )

    private fun libraryCounts(): LibraryCounts = LibraryCounts(
        notes = count("user_lexeme_content"),
        tags = count("lexeme_tags"),
        overrides = count("user_overrides"),
        reviewStates = count("review_states"),
        lexemes = count("lexemes"),
        occurrences = count("occurrences"),
    )

    private fun count(table: String): Long =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    private suspend fun seedTrackAndLine(
        text: String,
        language: String = "en",
        trackUuid: String = "track-uuid",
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
        ipa: String? = null,
        reading: String? = null,
    ): Long {
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = uuid,
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "verb",
                ipa = ipa,
                reading = reading,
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
        )
        lexemeDao.upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val UUID = "66666666-aaaa-bbbb-cccc-444444444444"
        const val JA_UUID = "66666666-dddd-eeee-ffff-444444444444"
    }
}
