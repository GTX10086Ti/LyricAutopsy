package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.Familiarity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The user-content export is a stable, versioned contract, so it is verified as a
 * pure format: round trip, escaping, stable external UUIDs, and a hard refusal
 * of unknown versions/formats (a rejected file must never reach the database).
 */
class UserContentExportTest {
    private val document = UserContentExportDocument(
        exportedAt = 1_700_000_000_000L,
        lexemes = listOf(
            ExportedLexemeContent(
                externalUuid = "11111111-1111-1111-1111-111111111111",
                note = "在副歌里出现，注意连读",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = true,
                tags = listOf("副歌", "连读"),
                meaningOverride = "（此处）久久不散",
            ),
            ExportedLexemeContent(
                externalUuid = "22222222-2222-2222-2222-222222222222",
                tags = listOf("noun"),
            ),
        ),
        hiddenGrammarPoints = listOf(
            ExportedHiddenGrammarPoint(
                trackExternalUuid = "33333333-3333-3333-3333-333333333333",
                lineKey = "en|Every memory seems to linger|1",
                pointKey = "present-participle-clause",
            ),
        ),
    )

    @Test
    fun `round trip preserves every user field and the stable uuids`() {
        val json = encodeUserContent(document)

        val decoded = decodeUserContent(json)

        assertTrue(decoded is UserContentDecode.Valid)
        val restored = (decoded as UserContentDecode.Valid).document
        assertEquals(document.exportedAt, restored.exportedAt)
        assertEquals(USER_CONTENT_EXPORT_FORMAT, restored.format)
        assertEquals(USER_CONTENT_EXPORT_VERSION, restored.version)
        assertEquals(document.lexemes, restored.lexemes)
        assertEquals(document.hiddenGrammarPoints, restored.hiddenGrammarPoints)
    }

    @Test
    fun `the file is versioned and names lexemes by external uuid only`() {
        val json = encodeUserContent(document)

        assertTrue(json.contains("\"format\":\"$USER_CONTENT_EXPORT_FORMAT\""))
        assertTrue(json.contains("\"version\":$USER_CONTENT_EXPORT_VERSION"))
        assertTrue(json.contains("\"externalUuid\":\"11111111-1111-1111-1111-111111111111\""))
        // A local row id would be meaningless on another installation.
        assertFalse(json.contains("\"lexemeId\""))
        // Generated/source data must never be in a user-content file.
        assertFalse(json.contains("baseMeaning"))
        assertFalse(json.contains("contextualMeaning"))
    }

    @Test
    fun `unsupported version is rejected`() {
        val rejected = decodeUserContent(
            """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":2,"exportedAt":1,"lexemes":[]}""",
        )

        assertTrue(rejected is UserContentDecode.Rejected)
        assertTrue((rejected as UserContentDecode.Rejected).reason.contains("版本"))
    }

    @Test
    fun `a foreign format is rejected`() {
        val rejected = decodeUserContent(
            """{"format":"some-other-backup","version":1,"exportedAt":1,"lexemes":[]}""",
        )

        assertTrue(rejected is UserContentDecode.Rejected)
        assertTrue((rejected as UserContentDecode.Rejected).reason.contains("LyricAutopsy"))
    }

    @Test
    fun `malformed json is rejected instead of half-understood`() {
        val rejected = decodeUserContent("""{"format":"$USER_CONTENT_EXPORT_FORMAT","version":1""")

        assertTrue(rejected is UserContentDecode.Rejected)
    }

    @Test
    fun `a lexeme entry without an external uuid rejects the whole file`() {
        val rejected = decodeUserContent(
            """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":1,"exportedAt":1,
               "lexemes":[{"note":"没有 UUID"}]}""",
        )

        assertTrue(rejected is UserContentDecode.Rejected)
        assertTrue((rejected as UserContentDecode.Rejected).reason.contains("externalUuid"))
    }

    @Test
    fun `quotes newlines and unicode survive a round trip`() {
        val tricky = UserContentExportDocument(
            exportedAt = 1L,
            lexemes = listOf(
                ExportedLexemeContent(
                    externalUuid = "uuid-1",
                    note = "引号 \" 与换行 \n 以及制表 \t 和 emoji 🎧",
                    tags = listOf("带\"引号\""),
                ),
            ),
        )

        val decoded = decodeUserContent(encodeUserContent(tricky)) as UserContentDecode.Valid

        assertEquals(tricky.lexemes, decoded.document.lexemes)
    }

    @Test
    fun `unknown familiarity is read back as UNKNOWN`() {
        val decoded = decodeUserContent(
            """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":1,"exportedAt":1,
               "lexemes":[{"externalUuid":"u","familiarity":"GURU"}]}""",
        ) as UserContentDecode.Valid

        assertEquals(
            Familiarity.UNKNOWN.storageKey,
            decoded.document.lexemes.single().familiarity,
        )
    }

    @Test
    fun `an empty user layer exports an empty but valid document`() {
        val json = encodeUserContent(UserContentExportDocument(exportedAt = 7L))

        val decoded = decodeUserContent(json) as UserContentDecode.Valid

        assertTrue(decoded.document.lexemes.isEmpty())
        assertTrue(decoded.document.hiddenGrammarPoints.isEmpty())
        assertEquals(7L, decoded.document.exportedAt)
    }
}
