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
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewEventEntity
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
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ResolvedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 11 at the real Room seam: removal deletes only the selected
 * language's imported dictionary (entries cascade to senses), bumps that
 * language's revision once, leaves scope, the other language, groups and all
 * learner records intact across reopen, removes lookup/recognition fallback,
 * rolls back on injected failure, and allows re-import without duplicating
 * learning records.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyDictionaryRemovalRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "ticket11-dictionary-removal-test.db"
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

    private fun repository(
        failureHook: () -> Unit = {},
    ): RoomVocabularyDictionaryImportRepository =
        RoomVocabularyDictionaryImportRepository(database, failureHook)

    @Test
    fun removalDeletesOnlySelectedLanguageDictionaryAndPreservesEverythingElseAcrossReopen() = runBlocking {
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        seedEntry("en", "happy", "happy", sense("adjective", "高兴", "/ˈhæpi/"))
        seedEntry("ja", "明日", "明日", sense("名詞", "明天", null, "あす"))
        setLanguageState("en", "SELECTED", 7L)
        setLanguageState("ja", "ALL", 2L)

        database.vocabularyDao().insertGroup(VocabularyGroupEntity("en", "ielts", "IELTS", selected = true))
        database.vocabularyDao().insertGroup(VocabularyGroupEntity("ja", "n5", "N5", selected = true))
        database.vocabularyMembershipDao().insertMemberships(
            listOf(
                VocabularyMembershipEntity("en", "ielts", "rain"),
                VocabularyMembershipEntity("en", "ielts", "happy"),
                VocabularyMembershipEntity("ja", "n5", "明日"),
            ),
        )

        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val jaLine = seedTrackAndLine("明日の空", language = "ja", trackUuid = "ja-track")
        val lexemeId = seedLexeme(line, "linger", "en", EN_UUID, baseMeaning = "逗留")
        val jaLexemeId = seedLexeme(jaLine, "明日", "ja", JA_UUID, baseMeaning = "明天", reading = "あす")
        userContentRepository.setNote(lexemeId, "保留笔记")
        userContentRepository.addTag(lexemeId, "重点")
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
        reviewStateDao.upsertState(
            ReviewStateEntity(
                lexemeId = jaLexemeId,
                lastRating = "KNOWN",
                lastReviewedAt = NOW,
                dueAt = dueAt + 1_000L,
                reviewCount = 2,
                updatedAt = NOW,
            ),
        )
        database.reviewRecordingDao().insertEvent(
            ReviewEventEntity(
                externalUuid = "event-en-1",
                lexemeId = lexemeId,
                initialRating = "FUZZY",
                finalRating = "FUZZY",
                wasRerated = false,
                detailOpened = true,
                occurredAt = NOW,
                schedulerVersion = "v1",
            ),
        )
        database.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "clip-en-1",
                trackId = line.trackId,
                sourceVersionUuid = line.versionUuid,
                lyricLineId = line.lyricLineId,
                lineKey = "line-1",
                lineOrder = 1,
                contextText = line.normalizedText,
                occurrenceId = null,
                utf16Start = 0,
                utf16End = 5,
                selectedText = "Every",
                name = "练习片段",
                startMs = 1_000L,
                endMs = 3_000L,
                source = PRACTICE_CLIP_SOURCE_SONG,
                estimated = false,
                createdAt = NOW,
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO lexeme_study_preferences (lexemeId, preference) VALUES (?, 'FORCE')",
            arrayOf<Any>(lexemeId),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO pending_lexeme_extractions (versionUuid, language) VALUES (?, 'en')",
            arrayOf<Any>(line.versionUuid),
        )

        val lexemeBefore = lexemeDao.findByExternalUuid(EN_UUID)!!
        val jaLexemeBefore = lexemeDao.findByExternalUuid(JA_UUID)!!
        val occurrencesBefore = lexemeDao.occurrences()
        val contentBefore = userContentRepository.observeContent(lexemeId).first()!!
        val tagsBefore = userContentRepository.observeTags(lexemeId).first()
        val stateBefore = reviewStateDao.stateFor(lexemeId)!!
        val eventsBefore = database.reviewEventDao().events()
        val clipsBefore = database.practiceClipDao().observeTrackClips(line.trackId).first()
        val tablesBefore = preservedTableCounts()
        val jaStateBefore = languageStateRow("ja")
        assertEquals("SELECTED" to 7L, languageStateRow("en"))

        val outcome = repository().remove("en")
        assertTrue(outcome is VocabularyDictionaryRemoveOutcome.Removed)
        val removed = outcome as VocabularyDictionaryRemoveOutcome.Removed
        assertEquals("en", removed.language)
        assertEquals(2, removed.removedEntries)
        assertEquals(8L, removed.dictionaryRevision)

        // Only the selected language's dictionary rows disappear; senses cascade.
        val dao = database.vocabularyDictionaryDao()
        assertTrue(dao.entriesForLanguage("en").isEmpty())
        assertTrue(dao.sensesForLanguage("en").isEmpty())
        assertEquals(listOf("明日"), dao.entriesForLanguage("ja").map { it.normalizedForm })
        assertEquals(1, dao.sensesForLanguage("ja").size)

        // Revision bumps once for the removed language; its scope survives.
        assertEquals(8L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(8L, dao.dictionaryRevision("en"))
        assertEquals("SELECTED" to 8L, languageStateRow("en"))
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(jaStateBefore, languageStateRow("ja"))

        // Every non-dictionary table is byte-for-byte unchanged in counts/rows.
        assertEquals(tablesBefore, preservedTableCounts())
        assertEquals(lexemeBefore, lexemeDao.findByExternalUuid(EN_UUID))
        assertEquals(jaLexemeBefore, lexemeDao.findByExternalUuid(JA_UUID))
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(contentBefore, userContentRepository.observeContent(lexemeId).first())
        assertEquals(tagsBefore, userContentRepository.observeTags(lexemeId).first())
        assertEquals(stateBefore, reviewStateDao.stateFor(lexemeId))
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(clipsBefore, database.practiceClipDao().observeTrackClips(line.trackId).first())

        // Reopening shows the persisted removal and preserved learner data.
        reopen()
        val reopenedDao = database.vocabularyDictionaryDao()
        assertTrue(reopenedDao.entriesForLanguage("en").isEmpty())
        assertTrue(reopenedDao.sensesForLanguage("en").isEmpty())
        assertEquals(listOf("明日"), reopenedDao.entriesForLanguage("ja").map { it.normalizedForm })
        assertEquals("SELECTED" to 8L, languageStateRow("en"))
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(1, database.vocabularyDao().observeEntryCount("ja").first())
        assertEquals(0, database.vocabularyDao().observeEntryCount("en").first())
        assertEquals(lexemeBefore, lexemeDao.findByExternalUuid(EN_UUID))
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(contentBefore, userContentRepository.observeContent(lexemeId).first())
        assertEquals(tagsBefore, userContentRepository.observeTags(lexemeId).first())
        assertEquals(stateBefore, reviewStateDao.stateFor(lexemeId))
        assertEquals(dueAt, reviewStateDao.stateFor(lexemeId)!!.dueAt)
        assertEquals(eventsBefore, database.reviewEventDao().events())
        assertEquals(clipsBefore, database.practiceClipDao().observeTrackClips(line.trackId).first())
        assertEquals(tablesBefore, preservedTableCounts())
        val enGroups = database.vocabularyDao().observeGroups("en").first()
        assertEquals(1, enGroups.size)
        assertEquals("ielts", enGroups.single().groupKey)
        assertTrue(enGroups.single().selected)
        assertEquals(2, enGroups.single().memberCount)
        assertEquals(listOf("happy", "rain"), membershipForms("en", "ielts"))
        assertEquals(listOf("明日"), membershipForms("ja", "n5"))
        assertEquals(1, count("tags"))
        assertEquals(1, count("lexeme_study_preferences"))
        assertEquals(1, count("pending_lexeme_extractions"))
    }

    @Test
    fun removingAlreadyEmptyLanguageIsANoOpWithoutRevisionBump() = runBlocking {
        seedEntry("ja", "明日", "明日", sense("名詞", "明天", null, "あす"))
        setLanguageState("en", "ALL", 5L)
        setLanguageState("ja", "ALL", 1L)

        val outcome = repository().remove("en")
        assertTrue(outcome is VocabularyDictionaryRemoveOutcome.Removed)
        val removed = outcome as VocabularyDictionaryRemoveOutcome.Removed
        assertEquals(0, removed.removedEntries)
        assertEquals(5L, removed.dictionaryRevision)
        assertEquals(5L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(listOf("明日"), database.vocabularyDictionaryDao().entriesForLanguage("ja").map { it.normalizedForm })
    }

    @Test
    fun fallbackAfterRemovalCoversCorrectionBuiltInAndMissingAndResetNeverResurrectsImportedData() = runBlocking {
        // English dictionary supplies meaning/IPA fallbacks for three lexemes.
        seedEntry("en", "linger", "linger", sense("verb", "久久不散", "/ˈlɪŋɡə/"))
        seedEntry("en", "rain", "rain", sense("noun", "雨水", "/reɪn-import/"))
        seedEntry("en", "happy", "happy", sense("adjective", "高兴", "/ˈhæpi/"))
        // Japanese dictionary supplies kana readings.
        seedEntry("ja", "心臓", "心臓", sense("名詞", "心脏", null, "しんぞう"))
        seedEntry("ja", "明日", "明日", sense("名詞", "明日", null, "あした"))

        val enLine = seedTrackAndLine("Every memory seems to linger in the dark.")
        val jaLine = seedTrackAndLine("心臓の音がする。明日の空", language = "ja", trackUuid = "ja-fallback")
        val lingerId = seedLexeme(enLine, "linger", "en", LINGER_UUID, baseMeaning = "逗留", ipa = null, reading = null)
        val rainId = seedLexeme(enLine, "rain", "en", RAIN_UUID, baseMeaning = "雨", ipa = "/ˈreɪn/", reading = null)
        val happyId = seedLexeme(
            enLine,
            "happy",
            "en",
            HAPPY_UUID,
            baseMeaning = null,
            ipa = null,
            reading = null,
            partOfSpeech = null,
        )
        val shinzoId = seedLexeme(jaLine, "心臓", "ja", SHINZO_UUID, baseMeaning = "心脏；心", ipa = null, reading = null)
        val asuId = seedLexeme(jaLine, "明日", "ja", ASU_UUID, baseMeaning = "明天", ipa = null, reading = "あす")
        userContentRepository.setOverride(lingerId, UserOverrideField.MEANING, "我的纠正")

        // Before removal: imported fallback fills what built-in/correction lack.
        val lingerBefore = resolve(lingerId, "en", LINGER_UUID)
        assertEquals("我的纠正", lingerBefore.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, lingerBefore.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", lingerBefore.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, lingerBefore.pronunciation.origin)

        val rainBefore = resolve(rainId, "en", RAIN_UUID)
        assertEquals("雨", rainBefore.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, rainBefore.meaning.origin)
        assertEquals("/ˈreɪn/", rainBefore.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, rainBefore.pronunciation.origin)

        val happyBefore = resolve(happyId, "en", HAPPY_UUID)
        assertEquals("高兴", happyBefore.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, happyBefore.meaning.origin)
        assertEquals("/ˈhæpi/", happyBefore.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, happyBefore.pronunciation.origin)

        val shinzoBefore = resolve(shinzoId, "ja", SHINZO_UUID)
        assertEquals("心脏；心", shinzoBefore.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, shinzoBefore.meaning.origin)
        assertEquals("しんぞう", shinzoBefore.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, shinzoBefore.pronunciation.origin)

        assertTrue(repository().remove("en") is VocabularyDictionaryRemoveOutcome.Removed)

        // (a) surviving correction keeps its value and origin; its other
        // field falls to missing, never the removed imported IPA.
        val lingerAfter = resolve(lingerId, "en", LINGER_UUID)
        assertEquals("我的纠正", lingerAfter.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, lingerAfter.meaning.origin)
        assertTrue(lingerAfter.pronunciation.isMissing)
        assertNull(lingerAfter.pronunciation.value)
        assertNull(importedLexemeFields(lexemeDao.observeImportedSenseRows("en", "linger").first()))

        // Resetting that correction reveals built-in meaning, never 久久不散.
        userContentRepository.clearOverride(lingerId, UserOverrideField.MEANING)
        val lingerReset = resolve(lingerId, "en", LINGER_UUID)
        assertEquals("逗留", lingerReset.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, lingerReset.meaning.origin)
        assertTrue(lingerReset.pronunciation.isMissing)

        // (b) built-in values remain displayed with their origin.
        val rainAfter = resolve(rainId, "en", RAIN_UUID)
        assertEquals("雨", rainAfter.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, rainAfter.meaning.origin)
        assertEquals("/ˈreɪn/", rainAfter.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, rainAfter.pronunciation.origin)

        // (c) a lexeme with neither built-in nor imported value is missing.
        val happyAfter = resolve(happyId, "en", HAPPY_UUID)
        assertTrue(happyAfter.meaning.isMissing)
        assertTrue(happyAfter.pronunciation.isMissing)
        assertTrue(happyAfter.partOfSpeech.isMissing)
        assertNull(happyAfter.meaning.value)

        // Removing the Japanese dictionary too drops the imported kana fallback.
        assertTrue(repository().remove("ja") is VocabularyDictionaryRemoveOutcome.Removed)
        val shinzoAfter = resolve(shinzoId, "ja", SHINZO_UUID)
        assertEquals("心脏；心", shinzoAfter.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, shinzoAfter.meaning.origin)
        assertTrue(shinzoAfter.pronunciation.isMissing)
        assertNull(importedLexemeFields(lexemeDao.observeImportedSenseRows("ja", "心臓").first()))

        // A surviving kana correction still shows; resetting it reveals the
        // built-in reading, never the removed imported reading あした.
        userContentRepository.setOverride(asuId, UserOverrideField.READING, "あした（纠正）")
        val asuCorrected = resolve(asuId, "ja", ASU_UUID)
        assertEquals("あした（纠正）", asuCorrected.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, asuCorrected.pronunciation.origin)
        userContentRepository.clearOverride(asuId, UserOverrideField.READING)
        val asuReset = resolve(asuId, "ja", ASU_UUID)
        assertEquals("あす", asuReset.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, asuReset.pronunciation.origin)

        // A reading correction on a lexeme without built-in reading falls to missing.
        userContentRepository.setOverride(shinzoId, UserOverrideField.READING, "しんぞう（纠正）")
        assertEquals(
            FieldOrigin.USER_CORRECTION,
            resolve(shinzoId, "ja", SHINZO_UUID).pronunciation.origin,
        )
        userContentRepository.clearOverride(shinzoId, UserOverrideField.READING)
        val shinzoReset = resolve(shinzoId, "ja", SHINZO_UUID)
        assertTrue(shinzoReset.pronunciation.isMissing)
        assertNull(shinzoReset.pronunciation.value)
    }

    @Test
    fun removedDictionaryContributesNoLookupOverlayOrRecognitionCandidates() = runBlocking {
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        seedEntry("en", "happy", "happy", sense("adjective", "高兴", "/ˈhæpi/"))
        seedEntry("ja", "明日", "明日", sense("名詞", "明天", null, "あす"))
        // Group memberships alone must never become recognition candidates.
        database.vocabularyDao().insertGroup(VocabularyGroupEntity("en", "ielts", "IELTS", selected = true))
        database.vocabularyMembershipDao().insertMemberships(
            listOf(VocabularyMembershipEntity("en", "ielts", "rain")),
        )
        assertEquals(listOf("happy", "rain"), lexemeDao.importedHeadwordsFor("en"))
        assertEquals(listOf("明日"), lexemeDao.importedHeadwordsFor("ja"))

        assertTrue(repository().remove("en") is VocabularyDictionaryRemoveOutcome.Removed)

        assertTrue(lexemeDao.importedHeadwordsFor("en").isEmpty())
        assertEquals(listOf("明日"), lexemeDao.importedHeadwordsFor("ja"))
        assertTrue(lexemeDao.observeImportedSenseRows("en", "rain").first().isEmpty())
        assertNull(importedLexemeFields(lexemeDao.observeImportedSenseRows("en", "rain").first()))
        assertNotNull(importedLexemeFields(lexemeDao.observeImportedSenseRows("ja", "明日").first()))

        val dictionaryDao = database.vocabularyDictionaryDao()
        assertTrue(dictionaryDao.entriesForLanguage("en").isEmpty())
        assertTrue(dictionaryDao.sensesForLanguage("en").isEmpty())
        assertTrue(dictionaryDao.entriesBySearchKeys("en", listOf("rain", "happy")).isEmpty())
        assertEquals(listOf("明日"), dictionaryDao.entriesForLanguage("ja").map { it.normalizedForm })
        // Membership rows survive even though they never supply lookup candidates.
        assertEquals(1, count("vocabulary_memberships"))
        assertEquals(0, database.vocabularyDao().observeEntryCount("en").first())
        assertEquals(1, database.vocabularyDao().observeEntryCount("ja").first())
    }

    @Test
    fun injectedFailureRollsBackRemovalAndRetryCommitsOnce() = runBlocking {
        seedEntry("en", "rain", "rain", sense("noun", "雨", "/reɪn/"))
        seedEntry("en", "happy", "happy", sense("adjective", "高兴", "/ˈhæpi/"))
        seedEntry("ja", "明日", "明日", sense("名詞", "明天", null, "あす"))
        setLanguageState("en", "SELECTED", 4L)
        setLanguageState("ja", "ALL", 1L)
        val tablesBefore = preservedTableCounts()

        val failing = repository {
            throw IllegalStateException("注入移除失败")
        }
        val failed = failing.remove("en")
        assertTrue(failed is VocabularyDictionaryRemoveOutcome.Failed)
        val reason = (failed as VocabularyDictionaryRemoveOutcome.Failed).reason
        assertTrue(reason.contains("未修改任何内容"))
        assertTrue(reason.contains("注入移除失败"))

        // Everything rolled back: entries, senses, revision and scope are unchanged.
        val dao = database.vocabularyDictionaryDao()
        assertEquals(listOf("happy", "rain"), dao.entriesForLanguage("en").map { it.normalizedForm })
        assertEquals(2, dao.sensesForLanguage("en").size)
        assertEquals("雨", dao.senses("en", "rain").single().meaning)
        assertEquals(4L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals("SELECTED" to 4L, languageStateRow("en"))
        assertEquals(listOf("明日"), dao.entriesForLanguage("ja").map { it.normalizedForm })
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(tablesBefore, preservedTableCounts())

        // Reopening after the failed write still shows the last committed state.
        reopen()
        val reopenedDao = database.vocabularyDictionaryDao()
        assertEquals(listOf("happy", "rain"), reopenedDao.entriesForLanguage("en").map { it.normalizedForm })
        assertEquals(2, reopenedDao.sensesForLanguage("en").size)
        assertEquals(4L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals("SELECTED" to 4L, languageStateRow("en"))

        // Retrying without the failure hook commits once and bumps once.
        val retried = repository().remove("en")
        assertTrue(retried is VocabularyDictionaryRemoveOutcome.Removed)
        val removed = retried as VocabularyDictionaryRemoveOutcome.Removed
        assertEquals(2, removed.removedEntries)
        assertEquals(5L, removed.dictionaryRevision)
        assertTrue(reopenedDao.entriesForLanguage("en").isEmpty())
        assertTrue(reopenedDao.sensesForLanguage("en").isEmpty())
        assertEquals(5L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals("SELECTED" to 5L, languageStateRow("en"))
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(listOf("明日"), reopenedDao.entriesForLanguage("ja").map { it.normalizedForm })
        assertEquals(tablesBefore, preservedTableCounts())

        // A second removal on the now-empty language writes nothing and does not bump.
        val second = repository().remove("en")
        assertTrue(second is VocabularyDictionaryRemoveOutcome.Removed)
        assertEquals(0, (second as VocabularyDictionaryRemoveOutcome.Removed).removedEntries)
        assertEquals(5L, lexemeDao.dictionaryRevisionFor("en"))
    }

    @Test
    fun reimportAfterRemovalFillsGapsWithoutDuplicatingLearningRecords() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en", EN_UUID, baseMeaning = "逗留")
        userContentRepository.setNote(lexemeId, "保留笔记")
        userContentRepository.addTag(lexemeId, "重点")
        userContentRepository.setFamiliarity(lexemeId, Familiarity.LEARNING)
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

        val rows = dictionaryRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "linger,en,verb,久久不散,/ˈlɪŋɡə/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n",
        )
        val firstPlan = repository().plan(rows)
        assertEquals(2, firstPlan.additions)
        assertTrue(repository().apply(firstPlan) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("en"))

        val removal = repository().remove("en")
        assertTrue(removal is VocabularyDictionaryRemoveOutcome.Removed)
        assertEquals(2, (removal as VocabularyDictionaryRemoveOutcome.Removed).removedEntries)
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("en"))

        val lexemeBefore = lexemeDao.findByExternalUuid(EN_UUID)!!
        val occurrencesBefore = lexemeDao.occurrences()
        val contentBefore = userContentRepository.observeContent(lexemeId).first()
        val tagsBefore = userContentRepository.observeTags(lexemeId).first()
        val reviewStateBefore = reviewStateDao.stateFor(lexemeId)
        val countsBefore = preservedTableCounts()
        val allReviewStatesBefore = count("review_states")
        assertEquals(1L, allReviewStatesBefore)

        // Re-importing the same file after removal fills the gaps again.
        val reimportPlan = repository().plan(rows)
        assertEquals(2, reimportPlan.additions)
        assertEquals(0, reimportPlan.matches)
        assertTrue(repository().apply(reimportPlan) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(2, database.vocabularyDictionaryDao().entriesForLanguage("en").size)
        assertEquals(2, database.vocabularyDictionaryDao().sensesForLanguage("en").size)
        assertEquals("久久不散", database.vocabularyDictionaryDao().senses("en", "linger").single().meaning)
        assertEquals("/ˈlɪŋɡə/", database.vocabularyDictionaryDao().senses("en", "linger").single().ipa)

        // Existing learning records are reused, never duplicated or rewritten.
        assertEquals(lexemeBefore, lexemeDao.findByExternalUuid(EN_UUID))
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(contentBefore, userContentRepository.observeContent(lexemeId).first())
        assertEquals(tagsBefore, userContentRepository.observeTags(lexemeId).first())
        assertEquals(reviewStateBefore, reviewStateDao.stateFor(lexemeId))
        assertEquals(countsBefore, preservedTableCounts())
        assertEquals(1L, count("lexemes"))
        assertEquals(1L, count("review_states"))
        assertEquals(2, database.vocabularyDictionaryDao().entriesForLanguage("en").size)

        // The restored imported overlay contributes fallback again, while the
        // learner correction still wins its own field.
        val resolvedAfterReimport = resolve(lexemeId, "en", EN_UUID)
        assertEquals("我的纠正", resolvedAfterReimport.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolvedAfterReimport.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", resolvedAfterReimport.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolvedAfterReimport.pronunciation.origin)
        assertEquals(listOf("happy", "linger"), lexemeDao.importedHeadwordsFor("en"))

        reopen()
        assertEquals(3L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(2, database.vocabularyDictionaryDao().entriesForLanguage("en").size)
        assertEquals(lexemeBefore, lexemeDao.findByExternalUuid(EN_UUID))
        assertEquals(reviewStateBefore, reviewStateDao.stateFor(lexemeId))
        assertEquals(countsBefore, preservedTableCounts())
    }

    // --- fixtures & helpers -------------------------------------------------

    private val enMapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
        kana = 5,
    )

    private fun dictionaryRows(source: String): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = enMapping,
                defaultLanguage = SupportedLanguage.ENGLISH,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private fun sense(
        pos: String?,
        meaning: String?,
        ipa: String? = null,
        reading: String? = null,
    ): VocabularySenseTuple = VocabularySenseTuple.normalized(pos, meaning, ipa, reading)

    private fun setLanguageState(language: String, scopeMode: String, revision: Long) {
        database.openHelper.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
                "VALUES (?, ?, ?)",
            arrayOf<Any>(language, scopeMode, revision),
        )
    }

    private fun languageStateRow(language: String): Pair<String, Long> =
        database.openHelper.readableDatabase.query(
            "SELECT scopeMode, dictionaryRevision FROM vocabulary_language_state WHERE language = ?",
            arrayOf(language),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getLong(1)
        }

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

    private suspend fun resolve(
        lexemeId: Long,
        language: String,
        uuid: String,
    ): ResolvedLexemeFields {
        val lexeme = lexemeDao.findByExternalUuid(uuid)!!
        val imported = importedLexemeFields(
            lexemeDao.observeImportedSenseRows(language, lexeme.normalizedForm).first(),
        )
        return resolveLexemeFields(
            language = language,
            builtInMeaning = lexeme.baseMeaning,
            builtInIpa = lexeme.ipa,
            builtInReading = lexeme.reading,
            builtInPartOfSpeech = lexeme.partOfSpeech,
            meaningOverride = userContentRepository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            ipaOverride = userContentRepository.observeOverride(lexemeId, UserOverrideField.IPA).first(),
            readingOverride = userContentRepository.observeOverride(lexemeId, UserOverrideField.READING).first(),
            imported = imported,
        )
    }

    private suspend fun membershipForms(language: String, groupKey: String): List<String> =
        database.vocabularyMembershipDao()
            .membershipForms(language, groupKey)
            .sorted()

    private fun preservedTableCounts(): Map<String, Long> = listOf(
        "vocabulary_groups",
        "vocabulary_memberships",
        "lexemes",
        "occurrences",
        "lyric_lines",
        "lyric_versions",
        "track_lyric_state",
        "practice_clips",
        "user_lexeme_content",
        "user_overrides",
        "tags",
        "lexeme_tags",
        "review_states",
        "review_events",
        "lexeme_study_preferences",
        "pending_lexeme_extractions",
    ).associateWith { table -> count(table) }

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
        uuid: String,
        baseMeaning: String?,
        ipa: String? = null,
        reading: String? = null,
        partOfSpeech: String? = "noun",
    ): Long {
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = uuid,
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = partOfSpeech,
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
        const val EN_UUID = "77777777-aaaa-bbbb-cccc-444444444444"
        const val JA_UUID = "77777777-dddd-eeee-ffff-444444444444"
        const val LINGER_UUID = "77777777-1111-2222-3333-444444444444"
        const val RAIN_UUID = "77777777-2222-3333-4444-444444444444"
        const val HAPPY_UUID = "77777777-3333-4444-5555-444444444444"
        const val SHINZO_UUID = "77777777-4444-5555-6666-444444444444"
        const val ASU_UUID = "77777777-5555-6666-7777-444444444444"
    }
}
