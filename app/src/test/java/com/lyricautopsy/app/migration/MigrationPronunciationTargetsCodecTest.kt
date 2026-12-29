package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.JsonException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 24: portable codec and pre-write validation for pronunciationTargets. */
class MigrationPronunciationTargetsCodecTest {
    private val lexemeRow = ExportedPronunciationTarget(
        lexemeExternalUuid = "lexeme-uuid-a",
        dictionarySource = null,
        language = "ja",
        normalizedForm = "生",
        displayForm = "生",
        flagged = true,
        readingNote = "nama",
    )
    private val dictRow = ExportedPronunciationTarget(
        lexemeExternalUuid = null,
        dictionarySource = "BUILTIN",
        language = "ja",
        normalizedForm = "残る",
        displayForm = "残る",
        flagged = false,
        readingNote = "nokoru 也可",
    )

    @Test
    fun roundTripPreservesOwnersFlagsAndNotes() {
        val text = MigrationPronunciationTargets.encodeSection(listOf(lexemeRow, dictRow))
        val decoded = MigrationPronunciationTargets.decodeSection(text)
        assertEquals(listOf(lexemeRow, dictRow), decoded)
        assertTrue(text.contains("\"flagged\":1"))
        assertTrue(text.contains("\"flagged\":0"))
    }

    @Test
    fun rejectsInvalidFlagValuesAndWrongFieldTypes() {
        for (badFlag in listOf("2", "-1", "\"1\"", "true")) {
            val text = """[{"lexemeExternalUuid":"u","dictionarySource":null,"language":"ja","normalizedForm":"生","displayForm":"生","flagged":$badFlag,"readingNote":null}]"""
            val error = assertThrows(JsonException::class.java) {
                MigrationPronunciationTargets.decodeSection(text)
            }
            assertTrue(error.message.orEmpty().contains("pronunciationTargets"))
        }
        assertThrows(JsonException::class.java) {
            MigrationPronunciationTargets.decodeSection("""[{"lexemeExternalUuid":5,"language":"ja","normalizedForm":"生","displayForm":"生","flagged":1,"readingNote":null}]""")
        }
    }

    @Test
    fun rejectsAmbiguousMissingAndDuplicateOwnerIdentities() {
        val bothOwners = """{"lexemeExternalUuid":"u","dictionarySource":"BUILTIN","language":"ja","normalizedForm":"生","displayForm":"生","flagged":1,"readingNote":null}"""
        assertThrows(JsonException::class.java) {
            MigrationPronunciationTargets.decodeSection("[$bothOwners]")
        }
        val noOwner = bothOwners.replace("\"u\"", "null").replace("\"BUILTIN\"", "null")
        assertThrows(JsonException::class.java) {
            MigrationPronunciationTargets.decodeSection("[$noOwner]")
        }
        val duplicateLexeme = MigrationPronunciationTargets.encodeSection(listOf(lexemeRow, lexemeRow))
        assertThrows(JsonException::class.java) {
            MigrationPronunciationTargets.decodeSection(duplicateLexeme)
        }
        val duplicateDict = MigrationPronunciationTargets.encodeSection(listOf(dictRow, dictRow))
        assertThrows(JsonException::class.java) {
            MigrationPronunciationTargets.decodeSection(duplicateDict)
        }
    }

    @Test
    fun referenceValidationRejectsBrokenLexemeUuidButAllowsLocalOrPackageLexeme() {
        assertNull(
            MigrationPronunciationTargets.rejectionReason(
                listOf(lexemeRow, dictRow),
                allowedLexemeUuids = setOf("lexeme-uuid-a"),
            ),
        )
        val broken = lexemeRow.copy(lexemeExternalUuid = "missing-uuid")
        val reason = MigrationPronunciationTargets.rejectionReason(
            listOf(broken),
            allowedLexemeUuids = setOf("lexeme-uuid-a"),
        )
        assertNotNull(reason)
        assertTrue(reason!!.contains("pronunciationTargets"))
        assertTrue(reason.contains("missing-uuid"))
    }
}
