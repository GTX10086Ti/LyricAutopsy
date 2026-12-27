package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.LexemeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 08 pure contract: half-open UTF-16 surface verification including
 * supplementary characters, same-language/same-headword peer eligibility and
 * expected-default validation for the separate future-recognition control.
 */
class OccurrenceReassignmentPolicyTest {
    @Test
    fun `half open utf16 range verifies surfaces after supplementary characters`() {
        // 😀 and 𠮷 are each two UTF-16 code units; a code-point offset would be wrong.
        val line = "😀生の音に、𠮷生を感じる"
        val first = line.indexOf("生")
        val second = line.indexOf("生", first + 1)
        assertEquals(2, first)
        assertEquals(9, second)
        assertEquals("生", OccurrenceReassignmentPolicy.surfaceAt(line, first, first + 1))
        assertEquals("生", OccurrenceReassignmentPolicy.surfaceAt(line, second, second + 1))
        assertEquals("😀", OccurrenceReassignmentPolicy.surfaceAt(line, 0, 2))
        assertTrue(OccurrenceReassignmentPolicy.verifySurface(line, first, first + 1, "生"))
        assertTrue(OccurrenceReassignmentPolicy.verifySurface(line, second, second + 1, "生"))

        // A code-point-based offset lands on a surrogate or the wrong character.
        assertFalse(OccurrenceReassignmentPolicy.verifySurface(line, 1, 2, "生"))
        assertFalse(OccurrenceReassignmentPolicy.verifySurface(line, 8, 9, "生"))
        assertFalse(OccurrenceReassignmentPolicy.verifySurface(line, first, first + 1, "の"))

        // Half-open bounds: start inclusive, end exclusive; invalid ranges are null.
        assertNull(OccurrenceReassignmentPolicy.surfaceAt(line, first, first))
        assertNull(OccurrenceReassignmentPolicy.surfaceAt(line, first + 1, first))
        assertNull(OccurrenceReassignmentPolicy.surfaceAt(line, -1, 1))
        assertNull(OccurrenceReassignmentPolicy.surfaceAt(line, 0, line.length + 1))
        assertEquals("る", OccurrenceReassignmentPolicy.surfaceAt(line, line.length - 1, line.length))
        // "生の" spans three code units and keeps the following character out.
        assertEquals("生の", OccurrenceReassignmentPolicy.surfaceAt(line, first, first + 2))
    }

    @Test
    fun `eligible peers keep only same language and headword excluding current in stable order`() {
        val current = lexeme(id = 10, reading = "なま", uuid = "uuid-current")
        val peers = listOf(
            lexeme(id = 40, form = "残る", reading = "のこる", uuid = "uuid-other-head"),
            lexeme(id = 30, reading = "せい", uuid = "uuid-sei"),
            lexeme(id = 50, form = "生", language = "en", reading = null, ipa = "/sei/", uuid = "uuid-en"),
            lexeme(id = 20, reading = "しょう", uuid = "uuid-sho"),
            current,
        )

        val eligible = OccurrenceReassignmentPolicy.eligiblePeers(peers, current)
        assertEquals(listOf(20L, 30L), eligible.map { it.lexemeId })
        // Input order never changes the displayed peer order.
        assertEquals(
            eligible.map { it.externalUuid },
            OccurrenceReassignmentPolicy.eligiblePeers(peers.reversed(), current).map { it.externalUuid },
        )
        assertTrue(eligible.none { it.lexemeId == current.lexemeId })
    }

    @Test
    fun `default transfer validates the intended peer and expected current uuid`() {
        val first = lexeme(id = 1, reading = "なま", uuid = "uuid-a", default = 1)
        val peer = lexeme(id = 2, reading = "せい", uuid = "uuid-b", default = null)
        val group = listOf(first, peer)

        assertEquals(
            OccurrenceReassignmentPolicy.DefaultTransferValidation.Valid,
            OccurrenceReassignmentPolicy.validateDefaultTransfer(group, "uuid-a", 2L),
        )
        assertInvalid(group, "uuid-stale", 2L)
        assertInvalid(group, "uuid-a", 99L)
        assertInvalid(group, "uuid-a", 1L)
        assertInvalid(emptyList(), "uuid-a", 2L)

        // A missing, duplicated or invalid marker fails before any write.
        assertInvalid(listOf(first.copy(recognitionDefault = null), peer), "uuid-a", 2L)
        assertInvalid(listOf(first, peer.copy(recognitionDefault = 1)), "uuid-a", 2L)
        assertInvalid(listOf(first.copy(recognitionDefault = 0), peer), "uuid-a", 2L)

        // Mixed groups are rejected; after a valid transfer the new default is expected.
        assertInvalid(
            listOf(first, peer.copy(language = "en")),
            "uuid-a",
            2L,
        )
        val transferred = listOf(first.copy(recognitionDefault = null), peer.copy(recognitionDefault = 1))
        assertEquals(
            OccurrenceReassignmentPolicy.DefaultTransferValidation.Valid,
            OccurrenceReassignmentPolicy.validateDefaultTransfer(transferred, "uuid-b", 1L),
        )
    }

    private fun assertInvalid(group: List<LexemeEntity>, expectedUuid: String, target: Long) {
        val result = OccurrenceReassignmentPolicy.validateDefaultTransfer(group, expectedUuid, target)
        assertTrue("expected Invalid but was $result", result is OccurrenceReassignmentPolicy.DefaultTransferValidation.Invalid)
    }

    private fun lexeme(
        id: Long,
        form: String = "生",
        language: String = "ja",
        reading: String? = null,
        ipa: String? = null,
        uuid: String = "uuid-$id",
        default: Int? = null,
    ) = LexemeEntity(
        lexemeId = id,
        externalUuid = uuid,
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = null,
        ipa = ipa,
        reading = reading,
        baseMeaning = null,
        meaningSource = null,
        createdAt = id,
        recognitionDefault = default,
    )
}
