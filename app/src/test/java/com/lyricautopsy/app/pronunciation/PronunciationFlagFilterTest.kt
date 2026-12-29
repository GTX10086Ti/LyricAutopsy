package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.search.toFlaggedSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 24: pure flag/note rules for the 发音存疑 search filter. */
class PronunciationFlagFilterTest {
    private val peerA = FlaggedPronunciationEntry(
        targetId = 11L,
        lexemeId = 101L,
        dictionarySource = null,
        language = "ja",
        normalizedForm = "生",
        displayForm = "生",
        reading = "なま",
        meaning = "生的，鲜活的",
        flagged = true,
        readingNote = "nama 不要读成 sei",
    )
    private val peerB = FlaggedPronunciationEntry(
        targetId = 12L,
        lexemeId = 102L,
        dictionarySource = null,
        language = "ja",
        normalizedForm = "生",
        displayForm = "生",
        reading = "せい",
        meaning = "学生、生命",
        flagged = false,
        readingNote = "sei 保留备注但不标记",
    )
    private val dictHead = FlaggedPronunciationEntry(
        targetId = 13L,
        lexemeId = null,
        dictionarySource = "BUILTIN",
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        reading = "のこる",
        meaning = "留下，残留",
        flagged = true,
        readingNote = null,
    )

    @Test
    fun emptyQueryReturnsEveryFlaggedOwnerAndExcludesClearedFlagWithRetainedNote() {
        val result = filterFlaggedPronunciations(
            listOf(peerB, dictHead, peerA, peerA),
            query = "",
        )
        assertEquals(listOf("残る", "生"), result.map { it.normalizedForm })
        assertEquals(2, result.size)
        assertTrue(result.none { it.lexemeId == 102L })
        assertEquals("sei 保留备注但不标记", peerB.readingNote)
        assertEquals(setOf(13L, 11L), result.map { it.targetId }.toSet())
    }

    @Test
    fun queryNarrowsByHeadwordReadingMeaningOrRomajiNoteCaseInsensitively() {
        val entries = listOf(peerA, peerB.copy(flagged = true), dictHead)
        assertEquals(listOf(11L), filterFlaggedPronunciations(entries, "なま").map { it.targetId })
        assertEquals(listOf(12L), filterFlaggedPronunciations(entries, "学生").map { it.targetId })
        assertEquals(listOf(13L), filterFlaggedPronunciations(entries, "のこる").map { it.targetId })
        assertEquals(listOf(11L), filterFlaggedPronunciations(entries, "NAMA").map { it.targetId })
        assertTrue(filterFlaggedPronunciations(entries, "不存在的关键词").isEmpty())
    }

    @Test
    fun dictionaryOwnerIdentityUsesSourceLanguageAndCanonicalFormNotTargetId() {
        val duplicateRow = dictHead.copy(targetId = 99L)
        val result = filterFlaggedPronunciations(listOf(dictHead, duplicateRow), "")
        assertEquals(1, result.size)
    }

    @Test
    fun mappingToSearchResultKeepsExactLexemeOrDictionaryOnlyIdentity() {
        val learned = peerA.toFlaggedSearchResult()
        assertEquals(101L, learned.lexemeId)
        assertFalse(learned.isDictionaryOnly)
        assertEquals("生", learned.title)
        assertTrue(learned.detail.contains("なま"))
        assertTrue(learned.detail.contains("nama 不要读成 sei"))

        val dictionary = dictHead.toFlaggedSearchResult()
        assertNull(dictionary.lexemeId)
        assertTrue(dictionary.isDictionaryOnly)
        assertEquals("ja", dictionary.language)
        assertEquals("残る", dictionary.normalizedForm)
        assertTrue(dictionary.detail.contains("尚未填写备注"))
    }

    @Test
    fun noteNormalizationKeepsTextAndTurnsBlankIntoNull() {
        assertEquals("nama", normalizeReadingNote("nama"))
        assertEquals(" nama  ", normalizeReadingNote(" nama  "))
        assertNull(normalizeReadingNote(""))
        assertNull(normalizeReadingNote("   \n"))
    }
}
