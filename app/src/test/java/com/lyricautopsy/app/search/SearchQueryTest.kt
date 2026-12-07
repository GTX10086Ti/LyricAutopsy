package com.lyricautopsy.app.search

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure normalization/LIKE contract shared by every local search query. */
class SearchQueryTest {
    @Test
    fun normalizesCaseWhitespaceAndFullWidthCharacters() {
        val raw = "  ＬＩＮＧＥＲ　  ＩＮ　ＴＨＥ　ＮＩＧＨＴ  "

        assertEquals("linger in the night", normalizeSearchQuery(raw))
    }

    @Test
    fun foldsKatakanaReadingsToHiragana() {
        assertEquals("のこる", foldKatakanaToHiragana("ノコル"))
        assertEquals("かたかな", foldKatakanaToHiragana("カタカナ"))
        // The prolonged sound mark is shared by both scripts.
        assertEquals("のーる", foldKatakanaToHiragana("ノール"))
    }

    @Test
    fun escapesAllThreeLikeMetacharacters() {
        assertEquals("a\\\\b\\_c\\%d", escapeLikePattern("a\\b_c%d"))
    }

    @Test
    fun likePatternWrapsEscapedTextForContainsMatching() {
        assertEquals("%100\\%\\_x%", likePattern(normalizeSearchQuery("100%_X")))
    }
}
