package com.lyricautopsy.app.search

import com.lyricautopsy.app.search.SearchResultKind.LEXEME
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.NOTE
import com.lyricautopsy.app.search.SearchResultKind.TAG
import com.lyricautopsy.app.search.SearchResultKind.TRACK
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ranking and flow-joining contract, independent of Room and Android. */
class SearchRepositoryTest {
    @Test
    fun rankResultsPrefersExactThenPrefixThenContainsAndKindOrder() {
        val ranked = rankResults(
            listOf(
                hit(TRACK, "a longer", SearchMatchRank.CONTAINS, 1L),
                hit(TRACK, "a", SearchMatchRank.CONTAINS, 2L),
                hit(TRACK, "linger prefix", SearchMatchRank.PREFIX, 5L),
                hit(LEXEME, "exact", SearchMatchRank.EXACT, 3L),
                hit(LYRIC_LINE, "ex", SearchMatchRank.EXACT, 9L),
            ),
        )

        assertEquals(
            listOf("ex", "exact", "linger prefix", "a", "a longer"),
            ranked.map { it.title },
        )
    }

    @Test
    fun blankQueryReturnsEmptyWithoutTouchingTheDao() = runBlocking {
        val dao = FakeSearchDao(
            tracks = listOf(TrackHit(1L, "linger", "band")),
        )
        val repository = SearchRepositoryImpl(dao)

        assertTrue(repository.search("   ").first().isEmpty())
        assertEquals(0, dao.calls)
    }

    @Test
    fun repositoryKeepsAllFiveContentTypesAndTheirJumpTargets() = runBlocking {
        val dao = FakeSearchDao(
            tracks = listOf(TrackHit(10L, "Linger", "Band")),
            lines = listOf(
                LyricLineHit(20L, 10L, "Song", 1, "Lingered here"),
            ),
            lexemes = listOf(
                LexemeHit(30L, 10L, 20L, "linger", "linger", null, "lingered", "逗留"),
            ),
            userHits = listOf(
                UserContentHit(40L, 10L, 20L, "linger", "副歌里出现", 0),
                UserContentHit(50L, 10L, 20L, "linger", "副歌", 1, tagId = 6L),
            ),
        )

        val results = SearchRepositoryImpl(dao).search("linger").first()

        assertEquals(5, results.size)
        assertEquals(
            setOf(TRACK, LYRIC_LINE, LEXEME, NOTE, TAG),
            results.map { it.kind }.toSet(),
        )
        assertTrue(results.all { it.trackId == 10L })
        assertEquals(20L, results.single { it.kind == LYRIC_LINE }.lyricLineId)
        assertEquals(30L, results.single { it.kind == LEXEME }.lexemeId)
        assertEquals(40L, results.single { it.kind == NOTE }.lexemeId)
        val tag = results.single { it.kind == TAG }
        assertEquals(50L, tag.lexemeId)
        assertEquals(6L, tag.tagId)
        assertEquals(50L, tag.resultId)
        assertEquals(6L, tag.uniqueId)
        assertTrue(results.all { it.detail.isNotBlank() })
    }

    @Test
    fun tagsOnOneLexemeGetUniqueIdsFromTheirTagIds() = runBlocking {
        val dao = FakeSearchDao(
            userHits = listOf(
                UserContentHit(50L, 10L, 20L, "linger", "副歌", 1, tagId = 6L),
                UserContentHit(50L, 10L, 20L, "linger", "副歌练习", 1, tagId = 7L),
            ),
        )

        val tags = SearchRepositoryImpl(dao).search("副歌").first()

        assertEquals(2, tags.size)
        assertEquals(setOf(6L, 7L), tags.map { it.uniqueId }.toSet())
        assertEquals(setOf(50L), tags.map { it.resultId }.toSet())
        assertEquals(setOf("副歌", "副歌练习"), tags.map { it.title }.toSet())
    }

    @Test
    fun globalHitsWithoutCurrentOccurrenceKeepIdentityAndNeverOpenSongZero() = runBlocking {
        val dao = FakeSearchDao(
            lexemes = listOf(
                LexemeHit(60L, 0L, 0L, "linger", "linger", null, "", "逗留"),
            ),
            userHits = listOf(
                UserContentHit(60L, 0L, 0L, "linger", "副歌里出现", 0),
                UserContentHit(70L, 0L, 0L, "linger", "副歌", 1, tagId = 8L),
            ),
        )

        val results = SearchRepositoryImpl(dao).search("linger").first()

        assertEquals(setOf(LEXEME, NOTE, TAG), results.map { it.kind }.toSet())
        val lexeme = results.single { it.kind == LEXEME }
        assertEquals(60L, lexeme.lexemeId)
        assertEquals(0L, lexeme.trackId)
        assertEquals(null, lexeme.lyricLineId)
        assertEquals("逗留", lexeme.detail)
        val note = results.single { it.kind == NOTE }
        assertEquals(0L, note.trackId)
        assertEquals(null, note.lyricLineId)
        assertEquals(60L, note.lexemeId)
        val tag = results.single { it.kind == TAG }
        assertEquals(0L, tag.trackId)
        assertEquals(null, tag.lyricLineId)
        assertEquals(8L, tag.tagId)

        assertEquals(SearchOpenTarget.NoCurrentContext, searchOpenTarget(lexeme))
        assertEquals(SearchOpenTarget.NoCurrentContext, searchOpenTarget(note))
        assertEquals(SearchOpenTarget.NoCurrentContext, searchOpenTarget(tag))
    }

    @Test
    fun daoFailureIsSurfacedToTheCallerInsteadOfLookingLikeNoResults() = runBlocking {
        val repository = SearchRepositoryImpl(FakeSearchDao(fail = true))

        val failure = runCatching { repository.search("linger").first() }.exceptionOrNull()

        assertEquals("local database unavailable", failure?.message)
    }

    @Test
    fun vocabularyContextPartitionsFirstAndKeepsOtherKindsOrderAndDefaultRank() {
        val ranked = rankResults(
            listOf(
                SearchHit(SearchResult(TRACK, "ha", "", 1L), SearchMatchRank.PREFIX),
                SearchHit(
                    SearchResult(LYRIC_LINE, "ha line", "", 2L, lyricLineId = 22L),
                    SearchMatchRank.PREFIX,
                ),
                SearchHit(
                    SearchResult(
                        kind = LEXEME,
                        title = "ha",
                        detail = "",
                        trackId = 0L,
                        lexemeId = 20L,
                        language = "en",
                        normalizedForm = "ha",
                    ),
                    SearchMatchRank.EXACT,
                ),
                SearchHit(
                    SearchResult(
                        kind = LEXEME,
                        title = "harbor",
                        detail = "",
                        trackId = 5L,
                        lexemeId = 21L,
                        language = "en",
                        normalizedForm = "harbor",
                        songCount = 2,
                    ),
                    SearchMatchRank.CONTAINS,
                ),
                SearchHit(
                    SearchResult(
                        kind = LEXEME,
                        title = "half",
                        detail = "",
                        trackId = 0L,
                        lexemeId = 10L,
                        language = "en",
                        normalizedForm = "half",
                    ),
                    SearchMatchRank.PREFIX,
                ),
                SearchHit(
                    SearchResult(NOTE, "ha note", "", 3L, lexemeId = 30L),
                    SearchMatchRank.PREFIX,
                ),
                SearchHit(
                    SearchResult(
                        kind = LEXEME,
                        title = "happy",
                        detail = "",
                        trackId = 6L,
                        lexemeId = 11L,
                        language = "en",
                        normalizedForm = "happy",
                        songCount = 1,
                    ),
                    SearchMatchRank.PREFIX,
                ),
            ),
        )

        // Contextual vocabulary slots come first (happy, harbor preserve their
        // default order; ha, half keep theirs); non-vocabulary kinds keep
        // their relative order and slots.
        assertEquals(
            listOf(
                "happy" to LEXEME,
                "ha" to TRACK,
                "ha line" to LYRIC_LINE,
                "harbor" to LEXEME,
                "ha" to LEXEME,
                "ha note" to NOTE,
                "half" to LEXEME,
            ),
            ranked.map { it.title to it.kind },
        )
    }

    @Test
    fun mergeLexemeAndDictionaryHitsByLanguageAndHeadword() = runBlocking {
        val dao = FakeSearchDao(
            lexemes = listOf(
                LexemeHit(
                    lexemeId = 30L,
                    trackId = 10L,
                    lyricLineId = 20L,
                    lemma = "happy",
                    displayForm = "happy",
                    reading = null,
                    surface = "happier",
                    meaning = "高兴",
                    language = "en",
                    songCount = 1,
                ),
            ),
            dictionary = listOf(
                DictionaryHit(
                    language = "en",
                    normalizedForm = "happy",
                    displayForm = "happy",
                    lexemeId = 30L,
                    trackId = 10L,
                    lyricLineId = 20L,
                    surface = "happier",
                    reading = null,
                    meaning = "高兴",
                    songCount = 1,
                ),
                DictionaryHit(
                    language = "en",
                    normalizedForm = "habit",
                    displayForm = "habit",
                    lexemeId = null,
                    trackId = 0L,
                    lyricLineId = 0L,
                    surface = "",
                    reading = null,
                    meaning = "习惯",
                    songCount = 0,
                ),
            ),
        )

        val results = SearchRepositoryImpl(dao).search("ha").first()

        assertEquals(2, results.size)
        val happy = results.single { it.normalizedForm == "happy" }
        assertEquals(LEXEME, happy.kind)
        assertEquals(30L, happy.lexemeId)
        assertEquals(10L, happy.trackId)
        assertEquals(1, happy.songCount)
        assertEquals(1, happy.activeSongCount)
        val habit = results.single { it.normalizedForm == "habit" }
        assertEquals(LEXEME, habit.kind)
        assertEquals(null, habit.lexemeId)
        assertEquals(0L, habit.trackId)
        assertEquals("habit", habit.displayForm)
        assertEquals(0, habit.songCount)
        assertTrue(habit.isDictionaryOnly)
        assertEquals(SearchOpenTarget.DictionaryEntry("en", "habit", "habit"), searchOpenTarget(habit))
        assertEquals(
            listOf("happy", "habit"),
            results.filter { it.kind == LEXEME }.map { it.normalizedForm },
        )
    }

    @Test
    fun dictionaryHitMatchedByImportedMeaningBecomesLexemeBackedWhenARecordExists() = runBlocking {
        val dao = FakeSearchDao(
            dictionary = listOf(
                DictionaryHit(
                    language = "en",
                    normalizedForm = "habit",
                    displayForm = "habit",
                    lexemeId = 77L,
                    trackId = 9L,
                    lyricLineId = 91L,
                    surface = "habits",
                    reading = null,
                    meaning = "习惯",
                    songCount = 2,
                ),
            ),
        )

        val result = SearchRepositoryImpl(dao).search("习惯").first().single()

        assertEquals(LEXEME, result.kind)
        assertEquals(77L, result.lexemeId)
        assertEquals(9L, result.trackId)
        assertEquals(91L, result.lyricLineId)
        assertEquals(2, result.songCount)
        assertEquals(2, result.activeSongCount)
        assertEquals("habits · 习惯", result.detail)
        assertTrue(!result.isDictionaryOnly)
    }

    @Test
    fun exclusivePrefixUpperBoundUsesExclusiveUnicodeSuccessor() {
        assertEquals("hb", exclusivePrefixUpperBound("ha"))
        assertEquals("ac", exclusivePrefixUpperBound("ab"))
        assertEquals("b", exclusivePrefixUpperBound("a"))
        assertEquals(String(Character.toChars('明'.code + 1)), exclusivePrefixUpperBound("明"))
        assertEquals(null, exclusivePrefixUpperBound(""))
        assertEquals(
            String(Character.toChars(0x10000)),
            exclusivePrefixUpperBound("\uFFFF"),
        )
        assertEquals(
            null,
            exclusivePrefixUpperBound(String(Character.toChars(Character.MAX_CODE_POINT))),
        )
        val supplementary = String(Character.toChars(0x1F600))
        val successor = exclusivePrefixUpperBound(supplementary)
        assertEquals(String(Character.toChars(0x1F601)), successor)
    }

    private fun hit(
        kind: SearchResultKind,
        title: String,
        match: SearchMatchRank,
        id: Long,
    ) = SearchHit(
        result = SearchResult(
            kind = kind,
            title = title,
            detail = "detail",
            trackId = id,
            lyricLineId = if (kind == LYRIC_LINE) id else null,
            lexemeId = if (kind == LEXEME || kind == NOTE || kind == TAG) id else null,
        ),
        match = match,
    )

    private class FakeSearchDao(
        private val tracks: List<TrackHit> = emptyList(),
        private val lines: List<LyricLineHit> = emptyList(),
        private val lexemes: List<LexemeHit> = emptyList(),
        private val dictionary: List<DictionaryHit> = emptyList(),
        private val userHits: List<UserContentHit> = emptyList(),
        private val fail: Boolean = false,
    ) : SearchDao {
        var calls: Int = 0
            private set

        override fun observeTrackHits(pattern: String): Flow<List<TrackHit>> {
            calls++
            return rows(tracks)
        }

        override fun observeLyricLineHits(pattern: String): Flow<List<LyricLineHit>> {
            calls++
            return rows(lines)
        }

        override fun observeLexemeHits(
            pattern: String,
            foldedPattern: String,
        ): Flow<List<LexemeHit>> {
            calls++
            return rows(lexemes)
        }

        override fun observeDictionaryHits(
            enPrefix: String,
            enUpper: String?,
            jaPrefix: String,
            jaUpper: String?,
            pattern: String,
            foldedPattern: String,
        ): Flow<List<DictionaryHit>> {
            calls++
            return rows(dictionary)
        }

        override fun observeUserContentHits(pattern: String): Flow<List<UserContentHit>> {
            calls++
            return rows(userHits)
        }

        private fun <T> rows(items: List<T>): Flow<List<T>> =
            if (fail) flow { error("local database unavailable") } else flowOf(items)
    }
}
