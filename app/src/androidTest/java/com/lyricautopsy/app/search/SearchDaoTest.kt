package com.lyricautopsy.app.search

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
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * AC1/AC2/AC4 at the read-only Room seam: inflected surfaces, Japanese scripts,
 * learner notes/tags, LIKE escaping and override-only display all come from
 * the existing v7 tables with no schema or write statement added.
 */
@RunWith(AndroidJUnit4::class)
class SearchDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var searchDao: SearchDao
    private lateinit var trackDao: com.lyricautopsy.app.data.TrackDao
    private lateinit var lexemeDao: com.lyricautopsy.app.data.LexemeDao
    private lateinit var userContentDao: com.lyricautopsy.app.data.UserContentDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        searchDao = database.searchDao()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        userContentDao = database.userContentDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun englishLemmaAndInflectedSurfaceFindTheSameLexeme() = runBlocking {
        val line = seedLine("The last echoes lingered.")
        val lexemeId = seedLexeme(
            normalizedForm = "linger",
            reading = null,
            meaning = "逗留；萦绕不去",
        )
        seedOccurrence(lexemeId, line.lyricLineId, "lingered")

        val lemmaHits = searchDao.observeLexemeHits(pattern("linger"), folded("linger")).first()
        val surfaceHits = searchDao.observeLexemeHits(pattern("LINGERED"), folded("LINGERED")).first()

        val lemma = lemmaHits.single { it.lexemeId == lexemeId }
        val surface = surfaceHits.single { it.lexemeId == lexemeId }
        assertEquals("linger", lemma.lemma)
        assertEquals("lingered", surface.surface)
        assertEquals(line.trackId, surface.trackId)
        assertEquals(line.lyricLineId, surface.lyricLineId)
    }

    @Test
    fun japaneseKanjiKanaAndSurfaceAllFindTheSameLexeme() = runBlocking {
        val line = seedLine("夕暮れに残って", language = "ja")
        val lexemeId = seedLexeme(
            normalizedForm = "残る",
            reading = "のこる",
            meaning = "残留",
            language = "ja",
        )
        seedOccurrence(lexemeId, line.lyricLineId, "残って", language = "ja")

        val kanji = searchDao.observeLexemeHits(pattern("残る"), folded("残る")).first()
        val kana = searchDao.observeLexemeHits(pattern("のこる"), folded("のこる")).first()
        val katakana = searchDao.observeLexemeHits(pattern("ノコル"), folded("ノコル")).first()
        val surface = searchDao.observeLexemeHits(pattern("残って"), folded("残って")).first()

        listOf(kanji, kana, katakana, surface).forEach { hits ->
            val hit = hits.single { it.lexemeId == lexemeId }
            assertEquals("残る", hit.lemma)
            assertEquals("のこる", hit.reading)
            assertEquals("残って", hit.surface)
            assertEquals(line.trackId, hit.trackId)
            assertEquals(line.lyricLineId, hit.lyricLineId)
        }
    }

    @Test
    fun notesAndTagsAreSearchableAndPointBackToTheLexeme() = runBlocking {
        val line = seedLine("Every memory seems to linger")
        val lexemeId = seedLexeme("linger", null, "逗留")
        seedOccurrence(lexemeId, line.lyricLineId, "linger")
        userContentDao.upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = "副歌里出现",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = 1_700_000_000_000L,
            ),
        )
        userContentDao.attachTag(lexemeId, "副歌", 1_700_000_000_000L)

        val hits = searchDao.observeUserContentHits(pattern("副歌")).first()

        assertEquals(2, hits.size)
        assertEquals(setOf(0, 1), hits.map { it.isTag }.toSet())
        assertTrue(hits.all { it.lexemeId == lexemeId })
        assertTrue(hits.all { it.trackId == line.trackId })
        assertTrue(hits.all { it.lyricLineId == line.lyricLineId })
        assertEquals(
            setOf("副歌里出现", "副歌"),
            hits.map { it.content }.toSet(),
        )
    }

    @Test
    fun multipleMatchingTagsOnOneLexemeYieldDistinctTagIds() = runBlocking {
        val line = seedLine("Every memory seems to linger")
        val lexemeId = seedLexeme("linger", null, "逗留")
        seedOccurrence(lexemeId, line.lyricLineId, "linger")
        userContentDao.attachTag(lexemeId, "副歌", 1_700_000_000_000L)
        userContentDao.attachTag(lexemeId, "副歌练习", 1_700_000_000_001L)

        val hits = searchDao.observeUserContentHits(pattern("副歌")).first()

        assertEquals(2, hits.size)
        assertTrue(hits.all { it.isTag == 1 && it.lexemeId == lexemeId })
        assertEquals(setOf("副歌", "副歌练习"), hits.map { it.content }.toSet())
        assertEquals(2, hits.map { it.tagId }.toSet().size)
        assertTrue(hits.all { it.tagId != null })
    }

    @Test
    fun percentUnderscoreAndBackslashStayLiteral() = runBlocking {
        val line = seedLine("percent test")
        val literalId = seedLexeme("literal", null, "字面", suffix = "literal")
        seedOccurrence(literalId, line.lyricLineId, "literal")
        val plainId = seedLexeme("plain", null, "普通", suffix = "plain")
        seedOccurrence(plainId, line.lyricLineId, "plain")
        userContentDao.upsertContent(note(literalId, "100%_done a\\b"))
        userContentDao.upsertContent(note(plainId, "100XXdone ab"))

        val percentHits = searchDao.observeUserContentHits(pattern("100%_")).first()
        val backslashHits = searchDao.observeUserContentHits(pattern("a\\b")).first()

        assertEquals(listOf("100%_done a\\b"), percentHits.map { it.content })
        assertEquals(listOf("100%_done a\\b"), backslashHits.map { it.content })
    }

    @Test
    fun overrideChangesOnlyTheDisplayedMeaningNotTheStoredLexeme() = runBlocking {
        val line = seedLine("linger here")
        val lexemeId = seedLexeme("linger", null, "逗留")
        seedOccurrence(lexemeId, line.lyricLineId, "linger")

        val before = searchDao.observeLexemeHits(pattern("linger"), folded("linger"))
            .first().single { it.lexemeId == lexemeId }
        assertEquals("逗留", before.meaning)

        userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = UserOverrideField.MEANING.storageKey,
                value = "我记住的释义",
                updatedAt = 1_700_000_000_000L,
            ),
        )

        val after = searchDao.observeLexemeHits(pattern("linger"), folded("linger"))
            .first().single { it.lexemeId == lexemeId }
        assertEquals("我记住的释义", after.meaning)
        assertTrue(
            searchDao.observeLexemeHits(pattern("我记住的释义"), folded("我记住的释义"))
                .first().any { hit ->
                    hit.lexemeId == lexemeId && hit.meaning == "我记住的释义"
                },
        )
        // The dictionary gloss stays searchable and byte-for-byte unchanged.
        assertTrue(
            searchDao.observeLexemeHits(pattern("逗留"), folded("逗留"))
                .first().any { hit -> hit.lexemeId == lexemeId },
        )
        assertEquals("逗留", lexemeDao.lexemes().single().baseMeaning)
    }

    private fun note(lexemeId: Long, text: String) = UserLexemeContentEntity(
        lexemeId = lexemeId,
        note = text,
        familiarity = Familiarity.UNKNOWN.storageKey,
        hidden = false,
        updatedAt = 1_700_000_000_000L,
    )

    private fun pattern(query: String) = likePattern(normalizeSearchQuery(query))

    private fun folded(query: String) =
        likePattern(foldKatakanaToHiragana(normalizeSearchQuery(query)))

    private suspend fun seedLine(
        text: String,
        language: String = "en",
    ): LyricLineEntity {
        val suffix = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "search-track-$suffix",
                title = "Search Song",
                artist = null,
                durationMs = null,
                primaryLanguage = language,
                sourceFingerprint = "search-fingerprint-$suffix",
                createdAt = 1_700_000_000_000L,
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
        normalizedForm: String,
        reading: String?,
        meaning: String?,
        language: String = "en",
        suffix: String = System.nanoTime().toString(),
    ): Long = lexemeDao.insertLexeme(
        LexemeEntity(
            externalUuid = "search-lexeme-$suffix",
            language = language,
            normalizedForm = normalizedForm,
            displayForm = normalizedForm,
            partOfSpeech = "verb",
            ipa = null,
            reading = reading,
            baseMeaning = meaning,
            meaningSource = if (meaning != null) LexemeProvenance.DICTIONARY.storageKey else null,
            createdAt = 1_700_000_000_000L,
        ),
    )

    private suspend fun seedOccurrence(
        lexemeId: Long,
        lineId: Long,
        surface: String,
        language: String = "en",
    ) {
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = language,
                    surface = surface,
                    utf16Start = 0,
                    utf16End = surface.length,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_000_000L,
                ),
            ),
        )
    }
}
