package com.lyricautopsy.app.vocabulary

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.study.seedAfterTheRainFixture
import com.lyricautopsy.app.study.seedAfterTheRainSong
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23/24 · cross-scene links that per-screen suites do not cover in one
 * pass: combined import → search (T05), and dictionary removal → pronunciation
 * fallback (T07). Marker-independent prompts (T11) are covered by
 * ExternalAnnotationStudyTargetsDeviceTest on the same device run.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyReleaseCrossFlowDeviceTest {
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        databaseName = "ticket23-crossflow-${UUID.randomUUID()}.db"
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun combinedCommuteImportThenSearchShowsHarmonyWithoutNewCards() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        database.seedAfterTheRainSong(ids)
        val lexemesBefore = database.lexemeDao().lexemes().size
        val statesBefore = database.reviewStateDao().states().size
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = ids.happy,
                field = "MEANING",
                value = "高兴的",
                updatedAt = 10L,
            ),
        )

        val preview = previewVocabularyImport(
            commuteCsv,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = true),
                mapping = VocabularyColumnMapping(
                    headword = 0,
                    language = 1,
                    partOfSpeech = 2,
                    meaning = 3,
                    ipa = 4,
                ),
                defaultLanguage = SupportedLanguage.ENGLISH,
                destinationGroup = "通勤词汇",
            ),
        )
        assertTrue("unexpected blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertEquals(4, preview.validRowCount)
        assertEquals(1, preview.rejectedRowCount)

        val repository = RoomVocabularyCombinedImportRepository(database)
        val outcome = repository.apply(repository.plan(preview.validRows))
        assertTrue("combined import failed: $outcome", outcome is VocabularyCombinedApplyOutcome.Applied)

        // T05: the imported head becomes searchable, quieter than lyric hits.
        val results = SearchRepositoryImpl(database.searchDao()).search("ha").first()
        val vocabulary = results.filter { it.kind == SearchResultKind.LEXEME }
        val harmony = vocabulary.single { it.normalizedForm == "harmony" }
        assertTrue(harmony.isDictionaryOnly)
        assertEquals(0, harmony.songCount)
        assertTrue(!harmony.hasActiveLyricContext)
        val contextual = vocabulary.filter { it.hasActiveLyricContext }
        assertTrue("contextual hits must precede dictionary-only rows", vocabulary.indexOfFirst {
            it.normalizedForm == "harmony"
        } > vocabulary.indexOf(contextual.last()))

        // Membership and dictionary data both landed; learner records did not move.
        val members = database.openHelper.readableDatabase.query(
            "SELECT normalizedForm FROM vocabulary_memberships WHERE language='en' " +
                "AND groupKey='通勤词汇' ORDER BY normalizedForm",
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        assertEquals(listOf("habit", "happy", "harmony", "rain"), members)
        assertEquals(lexemesBefore, database.lexemeDao().lexemes().size)
        assertEquals(statesBefore, database.reviewStateDao().states().size)
        assertEquals("高兴的", overrideValue(ids.happy, "MEANING"))
        val importedHappy = database.openHelper.readableDatabase.query(
            "SELECT meaning FROM vocabulary_senses WHERE language='en' AND normalizedForm='happy'",
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        assertEquals("快乐", importedHappy)
    }

    @Test
    fun removalKeepsTheLearnersPronunciationAndResetShowsTheFallback() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(VocabularyEntryEntity("en", "happy", "happy", "happy"))
        dictionary.insertSenses(
            listOf(VocabularySenseEntity("en", "happy", 0, null, "快乐", "/ˈhæpi/", null)),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = ids.happy,
                field = "IPA",
                value = "/ˈhæpiː/",
                updatedAt = 10L,
            ),
        )
        val imported = database.openHelper.readableDatabase.query(
            "SELECT meaning, ipa FROM vocabulary_senses WHERE language='en' AND normalizedForm='happy'",
        ).use {
            check(it.moveToFirst())
            it.getString(0) to it.getString(1)
        }
        val lexeme = requireNotNull(database.lexemeDao().findLexeme("en", "happy"))
        val corrected = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexeme.baseMeaning,
            builtInIpa = lexeme.ipa,
            builtInReading = lexeme.reading,
            builtInPartOfSpeech = lexeme.partOfSpeech,
            meaningOverride = null,
            ipaOverride = "/ˈhæpiː/",
            readingOverride = null,
            imported = com.lyricautopsy.app.usercontent.ImportedLexemeFields(
                meaning = imported.first,
                ipa = imported.second,
                reading = null,
            ),
        )
        assertEquals("/ˈhæpiː/", corrected.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.pronunciation.origin)

        val removed = RoomVocabularyDictionaryImportRepository(database).remove("en")
        assertTrue("removal failed: $removed", removed is VocabularyDictionaryRemoveOutcome.Removed)
        assertEquals(0, database.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM vocabulary_entries WHERE language='en'",
        ).use { check(it.moveToFirst()); it.getInt(0) })
        assertEquals("/ˈhæpiː/", overrideValue(ids.happy, "IPA"))

        // Reset only the correction; the imported pronunciation is gone with
        // the dictionary and the built-in columns were never overwritten.
        database.userContentDao().deleteOverride(ids.happy, "IPA")
        assertNull(overrideValue(ids.happy, "IPA"))
        val fallback = resolveLexemeFields(
            language = "en",
            builtInMeaning = lexeme.baseMeaning,
            builtInIpa = lexeme.ipa,
            builtInReading = lexeme.reading,
            builtInPartOfSpeech = lexeme.partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = null,
        )
        assertTrue(fallback.pronunciation.value.isNullOrBlank())
        assertEquals(lexeme.baseMeaning, fallback.meaning.value)
    }

    private fun overrideValue(lexemeId: Long, field: String): String? =
        database.openHelper.readableDatabase.query(
            "SELECT value FROM user_overrides WHERE lexemeId = ? AND field = ?",
            arrayOf(lexemeId.toString(), field),
        ).use { if (it.moveToFirst()) it.getString(0) else null }

    private companion object {
        const val commuteCsv = "headword,language,pos,meaning,ipa\n" +
            "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
            "happy,en,adjective,快乐,\n" +
            "habit,en,noun,旧习,\n" +
            "rain,en,noun,雨,\n" +
            ",en,noun,缺少,\n"
    }
}
