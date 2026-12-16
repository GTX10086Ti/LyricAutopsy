package com.lyricautopsy.app.grammar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.1 pins the Grammar Pack *shape*: the document is either read structurally
 * or rejected with a reason. Content legality is deliberately not decided here
 * (a blank line key or a zero order is carried through as data for T14.3–T14.5),
 * so one bad point can never block a whole song. Everything here is pure Kotlin,
 * so the reader is verified off-device; whether a rejection leaves the database
 * alone is proved separately in `GrammarPackParseIsolationTest`.
 */
class GrammarPackParserTest {
    @Test
    fun `a complete pack parses manifest lines and points field by field`() {
        val result = GrammarPackParser.parse(pack())

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertEquals(GRAMMAR_PACK_SCHEMA_VERSION, pack.schemaVersion)

        val manifest = pack.manifest
        assertEquals("track-uuid-1", manifest.trackExternalUuid)
        assertEquals("track-version-1", manifest.versionUuid)
        assertEquals("track-fingerprint", manifest.trackFingerprint)
        assertEquals("lyrics-fingerprint", manifest.lyricsFingerprint)
        assertEquals("en", manifest.primaryLanguage)
        assertEquals("grammar-request-v1", manifest.promptVersion)
        assertEquals("gpt-test", manifest.model)
        assertEquals("zh", manifest.explanationLanguage)
        assertEquals(1_700_000_000_000L, manifest.generatedAt)
        assertEquals(1, manifest.batchIndex)
        assertEquals(2, manifest.batchTotal)

        assertEquals(2, pack.lines.size)
        val first = pack.lines[0]
        assertEquals("en|hello world|1", first.lineKey)
        assertEquals("Hello world", first.text)
        assertEquals("hash-1", first.textHash)
        assertEquals("en", first.language)
        assertEquals(2, first.points.size)
        val point = first.points[0]
        assertEquals("tense", point.type)
        assertEquals("Hello", point.quote)
        assertEquals("呼语", point.explanation)
        assertEquals(1, point.order)
        assertEquals(2, first.points[1].order)
        assertEquals("noun", first.points[1].type)

        val second = pack.lines[1]
        assertEquals("en|goodbye world|1", second.lineKey)
        assertEquals(1, second.points.size)
        assertEquals("preposition", second.points[0].type)
    }

    @Test
    fun `a line with an empty points array parses with no points`() {
        val json = pack(
            lines = """
                [{"lineKey": "en|silent line|1", "points": []}]
            """.trimIndent(),
        )

        val result = GrammarPackParser.parse(json)

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertEquals(1, pack.lines.size)
        assertEquals("en|silent line|1", pack.lines[0].lineKey)
        assertTrue(pack.lines[0].points.isEmpty())
        // An omitted echo of the request is not an error either.
        assertNull(pack.lines[0].text)
        assertNull(pack.lines[0].textHash)
        assertNull(pack.lines[0].language)
    }

    @Test
    fun `an unsupported schema version is rejected and names the version`() {
        val result = GrammarPackParser.parse(pack(schemaVersion = 3))

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        val reason = (result as GrammarPackParse.Rejected).reason
        assertTrue("reason should name the version: $reason", reason.contains("3"))
        assertTrue("reason should name the field: $reason", reason.contains("schemaVersion"))
    }

    @Test
    fun `a legacy v1 pack without a version uuid still parses and keeps its schema value`() {
        val legacy = """
            {
              "format": "$GRAMMAR_PACK_FORMAT",
              "schemaVersion": $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
              "manifest": {
                "trackExternalUuid": "track-uuid-1",
                "trackFingerprint": "track-fingerprint",
                "lyricsFingerprint": "lyrics-fingerprint"
              },
              "lines": []
            }
        """.trimIndent()

        val result = GrammarPackParser.parse(legacy)

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertEquals(GRAMMAR_PACK_LEGACY_SCHEMA_VERSION, pack.schemaVersion)
        assertNull(pack.manifest.versionUuid)
    }

    @Test
    fun `a legacy v1 pack carrying a non-null version uuid is rejected as a whole`() {
        listOf("\"track-version-1\"", "\"   \"", "123").forEach { raw ->
            val legacy = """
                {
                  "format": "$GRAMMAR_PACK_FORMAT",
                  "schemaVersion": $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
                  "manifest": {
                    "trackExternalUuid": "track-uuid-1",
                    "trackFingerprint": "track-fingerprint",
                    "lyricsFingerprint": "lyrics-fingerprint",
                    "versionUuid": $raw
                  },
                  "lines": []
                }
            """.trimIndent()

            val result = GrammarPackParser.parse(legacy)

            assertTrue(
                "expected rejection for legacy versionUuid=$raw, got $result",
                result is GrammarPackParse.Rejected,
            )
            val reason = (result as GrammarPackParse.Rejected).reason
            assertTrue("reason should name versionUuid: $reason", reason.contains("versionUuid"))
            assertTrue(
                "reason should name the legacy schema: $reason",
                reason.contains("schemaVersion $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION"),
            )
        }
    }

    @Test
    fun `a legacy v1 pack with an explicit JSON null version uuid parses as legacy`() {
        val legacy = """
            {
              "format": "$GRAMMAR_PACK_FORMAT",
              "schemaVersion": $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
              "manifest": {
                "trackExternalUuid": "track-uuid-1",
                "trackFingerprint": "track-fingerprint",
                "lyricsFingerprint": "lyrics-fingerprint",
                "versionUuid": null
              },
              "lines": []
            }
        """.trimIndent()

        val result = GrammarPackParser.parse(legacy)

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        assertNull((result as GrammarPackParse.Parsed).pack.manifest.versionUuid)
    }

    @Test
    fun `a v2 pack without a version uuid is rejected and names versionUuid`() {
        val result = GrammarPackParser.parse(pack(manifest = manifestJson(missingField = "versionUuid")))

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue((result as GrammarPackParse.Rejected).reason.contains("versionUuid"))
    }

    @Test
    fun `a v2 pack with a blank version uuid is rejected`() {
        val result = GrammarPackParser.parse(
            pack(manifest = manifestJson(overrides = mapOf("versionUuid" to "\"   \""))),
        )

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue((result as GrammarPackParse.Rejected).reason.contains("versionUuid"))
    }

    @Test
    fun `malformed JSON is rejected instead of throwing`() {
        val result = GrammarPackParser.parse("{not json")

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("无法解析 Grammar Pack"),
        )
    }

    @Test
    fun `a top-level array is rejected`() {
        val result = GrammarPackParser.parse("[]")

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue((result as GrammarPackParse.Rejected).reason.contains("JSON 对象"))
    }

    @Test
    fun `a missing format is rejected`() {
        val result = GrammarPackParser.parse(pack(format = null))

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains(GRAMMAR_PACK_FORMAT),
        )
    }

    @Test
    fun `a foreign format is rejected and the received value is shown`() {
        val result = GrammarPackParser.parse(pack(format = "lyricautopsy-grammar-pack-request"))

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        val reason = (result as GrammarPackParse.Rejected).reason
        assertTrue(reason.contains("lyricautopsy-grammar-pack-request"))
        assertTrue(reason.contains(GRAMMAR_PACK_FORMAT))
    }

    @Test
    fun `a manifest without trackExternalUuid is rejected`() {
        val result = GrammarPackParser.parse(
            pack(manifest = manifestJson(missingField = "trackExternalUuid")),
        )

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("trackExternalUuid"),
        )
    }

    @Test
    fun `an empty lyricsFingerprint is rejected`() {
        val result = GrammarPackParser.parse(
            pack(manifest = manifestJson(lyricsFingerprint = "")),
        )

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("lyricsFingerprint"),
        )
    }

    @Test
    fun `a blank line key parses and is kept verbatim for a later match step`() {
        val result = GrammarPackParser.parse(
            pack(lines = """[{"lineKey": "   ", "points": []}]"""),
        )

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertEquals("   ", pack.lines.single().lineKey)
    }

    @Test
    fun `a point without a quote parses with an empty quote for a later step to judge`() {
        val result = GrammarPackParser.parse(
            pack(
                lines = """
                    [{"lineKey": "en|a line|1", "points": [
                        {"type": "tense", "explanation": "说明", "order": 1}
                    ]}]
                """.trimIndent(),
            ),
        )

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val point = (result as GrammarPackParse.Parsed).pack.lines.single().points.single()
        assertEquals("", point.quote)
        assertEquals("tense", point.type)
        assertEquals(1, point.order)
    }

    @Test
    fun `a point whose order is zero parses with order zero as the invalid marker`() {
        val result = GrammarPackParser.parse(
            pack(
                lines = """
                    [{"lineKey": "en|a line|1", "points": [
                        {"type": "tense", "quote": "a", "explanation": "说明", "order": 0}
                    ]}]
                """.trimIndent(),
            ),
        )

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        assertEquals(0, (result as GrammarPackParse.Parsed).pack.lines.single().points.single().order)
    }

    @Test
    fun `a point without an order also carries the invalid marker instead of rejecting`() {
        val result = GrammarPackParser.parse(
            pack(
                lines = """
                    [{"lineKey": "en|a line|1", "points": [
                        {"type": "tense", "quote": "a", "explanation": "说明"}
                    ]}]
                """.trimIndent(),
            ),
        )

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        assertEquals(0, (result as GrammarPackParse.Parsed).pack.lines.single().points.single().order)
    }

    @Test
    fun `one Markdown fence around the JSON is tolerated`() {
        val result = GrammarPackParser.parse("```json\n${pack()}\n```")

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        assertEquals(2, (result as GrammarPackParse.Parsed).pack.lines.size)
    }

    @Test
    fun `a bare fence without a language tag is tolerated too`() {
        val result = GrammarPackParser.parse("```\n${pack()}\n```")

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
    }

    @Test
    fun `a second fence layer is not tolerated`() {
        val result = GrammarPackParser.parse("```json\n```json\n${pack()}\n```\n```")

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("无法解析 Grammar Pack"),
        )
    }

    @Test
    fun `a blank manifest fingerprint is rejected like a missing one`() {
        val result = GrammarPackParser.parse(
            pack(manifest = manifestJson(overrides = mapOf("trackFingerprint" to "\"   \""))),
        )

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("trackFingerprint"),
        )
    }

    @Test
    fun `unknown fields are ignored so a newer producer still parses`() {
        val json = """
            {
              "format": "$GRAMMAR_PACK_FORMAT",
              "schemaVersion": 1,
              "producer": {"tool": "some-llm", "revision": 4},
              "manifest": {
                "trackExternalUuid": "track-uuid-1",
                "trackFingerprint": "track-fingerprint",
                "lyricsFingerprint": "lyrics-fingerprint",
                "extraNote": "ignore me"
              },
              "lines": [
                {
                  "lineKey": "en|hello world|1",
                  "suggestedTags": ["greeting"],
                  "points": [
                    {"type": "tense", "quote": "Hello", "explanation": "呼语", "order": 1,
                     "confidence": 1}
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = GrammarPackParser.parse(json)

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertEquals(1, pack.lines.size)
        assertEquals(1, pack.lines[0].points.size)
        assertEquals("Hello", pack.lines[0].points[0].quote)
        // A lenient optional field: absent here, so null rather than a rejection.
        assertNull(pack.manifest.model)
    }

    @Test
    fun `a required manifest field of the wrong type is rejected`() {
        val result = GrammarPackParser.parse(
            pack(manifest = manifestJson(overrides = mapOf("trackExternalUuid" to "123"))),
        )

        assertTrue("expected a rejection, got $result", result is GrammarPackParse.Rejected)
        assertTrue(
            (result as GrammarPackParse.Rejected).reason.contains("trackExternalUuid"),
        )
    }

    @Test
    fun `an optional manifest field of the wrong type is treated as absent`() {
        val json = pack(
            manifest = manifestJson(overrides = mapOf("batchIndex" to "\"one\"", "model" to "7")),
        )

        val result = GrammarPackParser.parse(json)

        assertTrue("expected a parsed pack, got $result", result is GrammarPackParse.Parsed)
        val pack = (result as GrammarPackParse.Parsed).pack
        assertNull(pack.manifest.batchIndex)
        assertNull(pack.manifest.model)
        assertEquals("track-uuid-1", pack.manifest.trackExternalUuid)
    }

    private fun pack(
        format: String? = GRAMMAR_PACK_FORMAT,
        schemaVersion: Int = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest: String = manifestJson(),
        lines: String = DEFAULT_LINES,
    ): String {
        val formatLine = format?.let { "\"format\": \"$it\"," }.orEmpty()
        return """
            {
              $formatLine
              "schemaVersion": $schemaVersion,
              "manifest": $manifest,
              "lines": $lines
            }
        """.trimIndent()
    }

    /**
     * [overrides] replaces the JSON literal of an existing field, so a single
     * wrong-typed field is written directly (no duplicate keys, no last-one-
     * wins trick that could hide which value the parser actually read).
     */
    private fun manifestJson(
        missingField: String? = null,
        lyricsFingerprint: String = "lyrics-fingerprint",
        overrides: Map<String, String> = emptyMap(),
    ): String {
        val fields = linkedMapOf(
            "trackExternalUuid" to "\"track-uuid-1\"",
            "trackFingerprint" to "\"track-fingerprint\"",
            "lyricsFingerprint" to "\"$lyricsFingerprint\"",
            "versionUuid" to "\"track-version-1\"",
            "primaryLanguage" to "\"en\"",
            "promptVersion" to "\"grammar-request-v1\"",
            "model" to "\"gpt-test\"",
            "explanationLanguage" to "\"zh\"",
            "generatedAt" to "1700000000000",
            "batchIndex" to "1",
            "batchTotal" to "2",
        )
        if (missingField != null) fields.remove(missingField)
        fields.putAll(overrides)
        val body = fields.entries.joinToString(separator = ", ") { (key, value) ->
            "\"$key\": $value"
        }
        return "{$body}"
    }

    private companion object {
        val DEFAULT_LINES = """
            [
              {
                "lineKey": "en|hello world|1",
                "text": "Hello world",
                "textHash": "hash-1",
                "language": "en",
                "points": [
                  {"type": "tense", "quote": "Hello", "explanation": "呼语", "order": 1},
                  {"type": "noun", "quote": "world", "explanation": "名词", "order": 2}
                ]
              },
              {
                "lineKey": "en|goodbye world|1",
                "points": [
                  {"type": "preposition", "quote": "goodbye", "explanation": "介词", "order": 1}
                ]
              }
            ]
        """.trimIndent()
    }
}
