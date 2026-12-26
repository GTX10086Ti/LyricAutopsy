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
                versionUuid = "66666666-6666-6666-6666-666666666666",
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
            """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":99,"exportedAt":1,"lexemes":[]}""",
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
    // ------------------------------------------------------------------
    // Ticket 13: user-content v2 carries a nonblank versionUuid per hidden
    // marker; v1 is read as the deterministic legacy scope.
    // ------------------------------------------------------------------

    @Test
    fun `v2 round trip keeps each hidden marker bound to its own version`() {
        val track = "33333333-3333-3333-3333-333333333333"
        val versionA = "aaaaaaaa-3333-3333-3333-333333333333"
        val versionB = "bbbbbbbb-3333-3333-3333-333333333333"
        val scoped = UserContentExportDocument(
            exportedAt = 99L,
            hiddenGrammarPoints = listOf(
                ExportedHiddenGrammarPoint(track, "en|Same line|1", "tense#Hello#1", versionA),
                ExportedHiddenGrammarPoint(track, "en|Same line|1", "tense#Hello#1", versionB),
                ExportedHiddenGrammarPoint(track, "en|Same line|1", "tense#Hello#1", track),
            ),
        )

        val json = encodeUserContent(scoped)
        val decoded = decodeUserContent(json) as UserContentDecode.Valid

        assertEquals(USER_CONTENT_EXPORT_VERSION, decoded.document.version)
        assertEquals(2, USER_CONTENT_EXPORT_VERSION)
        assertEquals(scoped.hiddenGrammarPoints, decoded.document.hiddenGrammarPoints)
        // Every marker is exported with a non-empty versionUuid.
        assertTrue(json.contains("\"versionUuid\":\"$versionA\""))
        assertTrue(json.contains("\"versionUuid\":\"$versionB\""))
        assertTrue(json.contains("\"versionUuid\":\"$track\""))
    }

    @Test
    fun `v1 markers are read as the deterministic legacy scope and decode as v2`() {
        val track = "44444444-4444-4444-4444-444444444444"
        val v1 = """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":1,"exportedAt":5,
            "lexemes":[],
            "hiddenGrammarPoints":[{"trackExternalUuid":"$track","lineKey":"en|line|1",
            "pointKey":"p1","versionUuid":"ignored-in-v1"}]}"""

        val decoded = decodeUserContent(v1) as UserContentDecode.Valid

        assertEquals(USER_CONTENT_EXPORT_VERSION, decoded.document.version)
        assertEquals(
            listOf(ExportedHiddenGrammarPoint(track, "en|line|1", "p1", track)),
            decoded.document.hiddenGrammarPoints,
        )
    }

    @Test
    fun `v2 rejects a hidden marker with a missing or blank version uuid`() {
        listOf(
            """{"trackExternalUuid":"t","lineKey":"l","pointKey":"p"}""",
            """{"trackExternalUuid":"t","lineKey":"l","pointKey":"p","versionUuid":""}""",
            """{"trackExternalUuid":"t","lineKey":"l","pointKey":"p","versionUuid":"   "}""",
        ).forEach { marker ->
            val rejected = decodeUserContent(
                """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":2,"exportedAt":1,
                   "lexemes":[],"hiddenGrammarPoints":[$marker]}""",
            )
            assertTrue("marker should be rejected: $marker -> $rejected", rejected is UserContentDecode.Rejected)
            assertTrue((rejected as UserContentDecode.Rejected).reason.contains("versionUuid"))
        }
    }

    @Test
    fun `v2 encode writes the markers version uuid verbatim without a fallback`() {
        val track = "55555555-5555-5555-5555-555555555555"
        val version = "77777777-7777-7777-7777-777777777777"
        val document = UserContentExportDocument(
            exportedAt = 1L,
            hiddenGrammarPoints = listOf(
                ExportedHiddenGrammarPoint(track, "en|line|1", "p1", version),
            ),
        )

        val json = encodeUserContent(document)

        assertTrue(json.contains("\"versionUuid\":\"$version\""))
        assertFalse(json.contains("\"versionUuid\":\"$track\""))
        val decoded = decodeUserContent(json) as UserContentDecode.Valid
        assertEquals(version, decoded.document.hiddenGrammarPoints.single().versionUuid)
    }

    @Test
    fun `meaning-only format carries no pronunciation field and keeps its version`() {
        val json = encodeUserContent(
            UserContentExportDocument(
                exportedAt = 1L,
                lexemes = listOf(
                    ExportedLexemeContent(
                        externalUuid = "uuid-meaning-only",
                        meaningOverride = "久久不散",
                    ),
                ),
            ),
        )

        assertEquals(2, USER_CONTENT_EXPORT_VERSION)
        assertTrue(json.contains("\"meaningOverride\":\"久久不散\""))
        listOf("\"ipaOverride\"", "\"readingOverride\"", "\"IPA\"", "\"READING\"")
            .forEach { token -> assertFalse("meaning-only transfer leaked $token", json.contains(token)) }
    }
}
