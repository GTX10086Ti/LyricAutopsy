package com.lyricautopsy.app.search

import com.lyricautopsy.app.search.SearchResultKind.LEXEME
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.NOTE
import com.lyricautopsy.app.search.SearchResultKind.TAG
import com.lyricautopsy.app.search.SearchResultKind.TRACK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Ticket 12: search navigation never jumps to Song 0 or to a line owned by an inactive version. */
class SearchOpenTargetTest {
    @Test
    fun `a hit with a current Song context opens that exact Song line or lexeme`() {
        assertEquals(
            SearchOpenTarget.TrackContext(
                trackId = 7L,
                title = "Midnight Static",
                initialLineId = null,
                initialLexemeId = null,
            ),
            searchOpenTarget(SearchResult(TRACK, "Midnight Static", "band", 7L)),
        )
        assertEquals(
            SearchOpenTarget.TrackContext(
                trackId = 7L,
                title = null,
                initialLineId = 12L,
                initialLexemeId = null,
            ),
            searchOpenTarget(SearchResult(LYRIC_LINE, "line", "Song · 歌词", 7L, lyricLineId = 12L)),
        )
        assertEquals(
            SearchOpenTarget.TrackContext(
                trackId = 7L,
                title = null,
                initialLineId = 12L,
                initialLexemeId = 30L,
            ),
            searchOpenTarget(
                SearchResult(LEXEME, "linger", "lingered · 逗留", 7L, lyricLineId = 12L, lexemeId = 30L),
            ),
        )
    }

    @Test
    fun `global hits without an active occurrence stay on search with an explanation`() {
        val lexeme = SearchResult(LEXEME, "linger", "逗留", 0L, lyricLineId = 0L, lexemeId = 30L)
        val note = SearchResult(NOTE, "副歌里出现", "linger · 笔记", 0L, lyricLineId = 0L, lexemeId = 30L)
        val tag = SearchResult(TAG, "副歌", "linger · 标签", 0L, lyricLineId = 0L, lexemeId = 30L, tagId = 5L)

        val zeroLexeme = SearchResult(LEXEME, "linger", "逗留", 0L, lyricLineId = 0L, lexemeId = 0L)
        val negativeLexeme = SearchResult(LEXEME, "linger", "逗留", 0L, lyricLineId = 0L, lexemeId = -3L)

        listOf(lexeme, note, tag, zeroLexeme, negativeLexeme).forEach { result ->
            assertSame(SearchOpenTarget.NoCurrentContext, searchOpenTarget(result))
        }
    }

    @Test
    fun `dictionary-only vocabulary hit opens read-only detail keyed by K`() {
        val dictionaryOnly = SearchResult(
            kind = LEXEME,
            title = "habit",
            detail = "习惯",
            trackId = 0L,
            lexemeId = null,
            language = "en",
            normalizedForm = "habit",
            displayForm = "habit",
            songCount = 0,
        )
        assertEquals(
            SearchOpenTarget.DictionaryEntry("en", "habit", "habit"),
            searchOpenTarget(dictionaryOnly),
        )
        // A lexeme-backed head with no active context keeps its learning-record
        // route (still opens LexemeLookup, never the read-only dictionary view).
        val recordWithoutContext = SearchResult(
            kind = LEXEME,
            title = "habit",
            detail = "习惯",
            trackId = 0L,
            lexemeId = 42L,
            language = "en",
            normalizedForm = "habit",
            displayForm = "habit",
            songCount = 0,
        )
        assertSame(SearchOpenTarget.NoCurrentContext, searchOpenTarget(recordWithoutContext))
    }

    @Test
    fun `a zero line sentinel next to a real track is not passed as a real line`() {
        val target = searchOpenTarget(
            SearchResult(LEXEME, "linger", "逗留", 7L, lyricLineId = 0L, lexemeId = 30L),
        ) as SearchOpenTarget.TrackContext

        assertEquals(7L, target.trackId)
        assertNull(target.initialLineId)
        assertEquals(30L, target.initialLexemeId)
    }
}
