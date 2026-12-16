package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.arrayOrNull
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Grammar Pack request is a versioned file contract, so it is verified as a
 * pure format: the manifest, the per-line identity, batching for long songs, a
 * fingerprint that ignores timestamps, and a prompt that states the rules the
 * import later enforces. Nothing here touches the network — the export only
 * writes a file the learner may take elsewhere.
 */
class GrammarPackRequestTest {
    @Test
    fun `request carries format version fingerprints language and stable line keys`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines(3),
            generatedAt = 1_700_000_000_000L,
        )

        val json = encode(request)
        val document = Json.parse(json) as JsonValue.Obj

        assertEquals(GRAMMAR_PACK_REQUEST_FORMAT, document.stringOrNull("format"))
        // Generator metadata: the file says which app and which document
        // version produced it, so an importer can record it.
        val generator = document.entries["generator"] as JsonValue.Obj
        assertEquals("LyricAutopsy", generator.stringOrNull("name"))
        assertTrue(generator.stringOrNull("version").orEmpty().isNotEmpty())
        assertEquals(
            GRAMMAR_PACK_REQUEST_SCHEMA_VERSION.toLong(),
            document.longOrNull("schemaVersion"),
        )
        assertEquals(GRAMMAR_PACK_PROMPT_VERSION, document.stringOrNull("promptVersion"))
        assertEquals(GRAMMAR_PACK_EXPLANATION_LANGUAGE, document.stringOrNull("explanationLanguage"))
        assertEquals("en", document.stringOrNull("primaryLanguage"))
        assertEquals(TRACK_UUID, document.stringOrNull("trackExternalUuid"))
        assertEquals(TRACK_FINGERPRINT, document.stringOrNull("trackFingerprint"))
        assertEquals(request.lyricsFingerprint, document.stringOrNull("lyricsFingerprint"))
        assertEquals(1_700_000_000_000L, document.longOrNull("generatedAt"))
        assertEquals(GRAMMAR_PACK_BATCH_SIZE.toLong(), document.longOrNull("batchSize"))
        assertTrue(request.prompt.contains("lineKey"))

        val firstLine = firstLine(document)
        // Stable keys, derived from the line itself, never from a row id.
        assertEquals("en|Line 1|1", firstLine.stringOrNull("lineKey"))
        assertEquals("en|Line 2|1", secondLine(document).stringOrNull("lineKey"))
        assertFalse(json.contains("\"lyricLineId\""))
    }

    @Test
    fun `every line states text text hash and the language it is treated as`() {
        val document = Json.parse(encode(requestFor(lines(2)))) as JsonValue.Obj

        listOf("Line 1" to 1, "Line 2" to 2).forEach { (text, number) ->
            val line = lineInFirstBatch(document, number - 1)
            assertEquals(text, line.stringOrNull("text"))
            assertEquals(textHash(text), line.stringOrNull("textHash"))
            assertEquals("en", line.stringOrNull("language"))
        }
    }

    @Test
    fun `a line without its own language exports an empty language matching its key`() {
        val anonymous = lyricLine(order = 1, text = "No language", language = null)
            // The key is the one the database writes: a null language is an
            // empty language segment.
            .copy(lineKey = LineKey.of(null, "No language", 1))

        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "ja",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = listOf(anonymous),
            generatedAt = 1L,
        )

        // The exported language is the key's own segment, never the track
        // fallback: the import matches by key first, so the two must agree.
        assertEquals("", request.batches.single().lines.single().language)
        val document = Json.parse(encode(request)) as JsonValue.Obj
        val line = firstLine(document)
        assertEquals("", line.stringOrNull("language"))
        assertTrue(line.stringOrNull("lineKey").orEmpty().startsWith("|"))
        // The fallback is still visible at document level for the import.
        assertEquals("ja", document.stringOrNull("primaryLanguage"))
        // The prompt follows the track language, not the untagged line.
        assertTrue(request.prompt.contains("助詞"))
    }

    @Test
    fun `a batch size below one is clamped and still covers every line`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines(3),
            generatedAt = 1L,
            batchSize = 0,
        )

        assertEquals(1, request.batchSize)
        assertEquals(3, request.batches.size)
        assertEquals(listOf(1, 2, 3), request.batches.map { it.index })
        assertEquals(
            listOf("Line 1", "Line 2", "Line 3"),
            request.batches.flatMap { batch -> batch.lines.map { it.text } },
        )
    }

    @Test
    fun `the prompt explains in the declared explanation language`() {
        val english = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines(2),
            generatedAt = 1L,
            explanationLanguage = "en",
        )

        assertEquals("en", english.explanationLanguage)
        assertTrue(english.prompt.contains("plain text in English"))
        assertFalse(english.prompt.contains("Chinese"))
        // The default stays Chinese, so the two cannot be confused.
        assertTrue(requestFor(lines(2)).prompt.contains("plain text in Chinese"))
    }

    @Test
    fun `a long song is exported in batches of twenty with index and total`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Long song",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines(25),
            generatedAt = 1L,
        )

        assertEquals(2, request.batches.size)
        assertEquals(20, request.batches[0].lines.size)
        assertEquals(5, request.batches[1].lines.size)
        assertEquals(listOf(1, 2), request.batches.map { it.index })
        assertEquals(listOf(2, 2), request.batches.map { it.total })

        val document = Json.parse(encode(request)) as JsonValue.Obj
        val batches = document.arrayOrNull("batches").orEmpty()
        assertEquals(2, batches.size)
        val first = batches[0] as JsonValue.Obj
        val second = batches[1] as JsonValue.Obj
        assertEquals(1L, first.longOrNull("index"))
        assertEquals(2L, first.longOrNull("total"))
        assertEquals(2L, second.longOrNull("index"))
        assertEquals(20, first.arrayOrNull("lines")?.size)
        assertEquals(5, second.arrayOrNull("lines")?.size)
        // Every line of the song appears exactly once, in line order.
        val exported = batches.flatMap { batch ->
            (batch as JsonValue.Obj).arrayOrNull("lines").orEmpty().map {
                (it as JsonValue.Obj).stringOrNull("text")
            }
        }
        assertEquals((1..25).map { "Line $it" }, exported)
    }

    @Test
    fun `lines are exported in line order whatever order they arrive in`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Out of order",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = listOf(
                lyricLine(order = 3, text = "Third"),
                lyricLine(order = 1, text = "First"),
                lyricLine(order = 2, text = "Second"),
            ),
            generatedAt = 1L,
        )

        assertEquals(
            listOf("First", "Second", "Third"),
            request.batches.single().lines.map { it.text },
        )
    }

    @Test
    fun `lyrics fingerprint ignores timestamps but follows the text`() {
        val base = lines(3)
        val original = requestFor(base, generatedAt = 1_000L)
        // Same lyrics, re-imported with different LRC timestamps and a later
        // export time: nothing about the text/order/language changed.
        val retimed = requestFor(
            lines = base.mapIndexed { index, line ->
                line.copy(
                    startTimeMs = line.startTimeMs + 500L,
                    endTimeMs = line.endTimeMs + 500L,
                    rawStartTimeMs = line.rawStartTimeMs + 500L,
                )
            },
            generatedAt = 9_000_000L,
        )
        assertEquals(original.lyricsFingerprint, retimed.lyricsFingerprint)

        // One edited word changes it, which is what makes a pack stale later.
        val edited = requestFor(
            lines = base.map { line ->
                if (line.lineOrder == 2) line.copy(normalizedText = "Line 2 edited") else line
            },
        )
        assertNotEquals(original.lyricsFingerprint, edited.lyricsFingerprint)
        // Moving a line changes it too, so order matters to the contract.
        val reordered = requestFor(
            lines = base.map { line ->
                when (line.lineOrder) {
                    1 -> line.copy(lineOrder = 2)
                    2 -> line.copy(lineOrder = 1)
                    else -> line
                }
            },
        )
        assertNotEquals(original.lyricsFingerprint, reordered.lyricsFingerprint)
    }

    @Test
    fun `text hash is stable sha-256 hex of the utf-8 text`() {
        // Known vector keeps the hash implementation honest across refactors.
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            textHash("abc"),
        )
        assertEquals(64, textHash("君の声が聞こえる").length)
        assertEquals(textHash("君の声が聞こえる"), textHash("君の声が聞こえる"))
        assertNotEquals(textHash("君の声が聞こえる"), textHash("君の声が聞こえた"))
    }

    @Test
    fun `English and Japanese prompts state the same rules in different words`() {
        val english = promptFor("en")
        val japanese = promptFor("ja")
        val generic = promptFor("ko")

        listOf(english, japanese).forEach { prompt ->
            assertTrue(prompt.contains("JSON only"))
            assertTrue(prompt.contains("lineKey"))
            assertTrue(prompt.contains("at most 3 grammar points per line"))
            assertTrue(prompt.contains("exact contiguous substring"))
            assertTrue(prompt.contains("plain text"))
            assertTrue(prompt.contains("HTML"))
            assertTrue(prompt.contains("\"lines\""))
            assertTrue(prompt.contains("\"points\""))
            // The points shape the importer validates.
            listOf("type", "quote", "explanation", "order").forEach {
                assertTrue(prompt.contains("\"$it\""))
            }
        }
        assertNotEquals(english, japanese)
        assertTrue(japanese.contains("助詞"))
        assertTrue(japanese.contains("活用"))
        // An unknown language and an untagged track both get the generic
        // wording, and that wording says it is generic.
        assertNotEquals(english, generic)
        assertNotEquals(japanese, generic)
        assertTrue(generic.contains("generic", ignoreCase = true))
        val untagged = promptFor(null)
        assertNotEquals(english, untagged)
        assertTrue(untagged.contains("generic", ignoreCase = true))
    }

    @Test
    fun `each prompt enumerates the grammar types the validator accepts`() {
        val english = promptFor("en")
        val japanese = promptFor("ja")
        val generic = promptFor("ko")

        // Same source as the whitelist: the prompt spells out the very tokens
        // T14.4 accepts, so a model following it cannot answer "articles" or
        // "tense and aspect" and be rejected as UNSUPPORTED_TYPE.
        assertTrue(english.contains("article"))
        assertTrue(english.contains("word-order"))
        assertTrue(japanese.contains("particle"))
        assertTrue(japanese.contains("conjugation"))
        assertTrue(english.contains("other"))
        assertTrue(japanese.contains("other"))
        // The whole enumeration is the constant, in its declared order, so the
        // prompt and the whitelist can never drift apart.
        assertTrue(english.contains(ENGLISH_GRAMMAR_TYPES.joinToString(", ")))
        assertTrue(japanese.contains(JAPANESE_GRAMMAR_TYPES.joinToString(", ")))
        // A Japanese prompt must not offer English categories, and the generic
        // prompt reuses the English set, as the validator falls back to.
        assertFalse(japanese.contains("word-order"))
        assertTrue(generic.contains(ENGLISH_GRAMMAR_TYPES.joinToString(", ")))
        // The per-line cap is still stated.
        assertTrue(english.contains("at most 3 grammar points per line"))
    }

    @Test
    fun `the prompt states the pack header the parser requires`() {
        // T13 exported only `lines`, but T14.1's parser demands the pack header;
        // a prompt that omits it makes every real answer a rejection.
        val prompt = promptFor("en")

        listOf("format", "schemaVersion", "manifest", "trackFingerprint", "lyricsFingerprint", "batchIndex")
            .forEach { field ->
                assertTrue("prompt should name $field, got:\n$prompt", prompt.contains("\"$field\""))
            }
        assertTrue("prompt should state the pack format literal", prompt.contains(GRAMMAR_PACK_FORMAT))
        assertFalse(prompt.contains(GRAMMAR_PACK_REQUEST_FORMAT))
    }

    @Test
    fun `a request survives a JSON round trip field by field`() {
        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = lines(21),
            generatedAt = 1_700_000_000_000L,
        )

        val document = Json.parse(encode(request)) as JsonValue.Obj

        assertEquals(request.batchSize.toLong(), document.longOrNull("batchSize"))
        assertEquals(request.prompt, document.stringOrNull("prompt"))
        assertEquals(2, document.arrayOrNull("batches")?.size)
        val flattened = document.arrayOrNull("batches").orEmpty().flatMap { batch ->
            (batch as JsonValue.Obj).arrayOrNull("lines").orEmpty()
        }
        val expected = request.batches.flatMap { it.lines }
        assertEquals(expected.size, flattened.size)
        expected.forEachIndexed { index, line ->
            val parsed = flattened[index] as JsonValue.Obj
            assertEquals(line.lineKey, parsed.stringOrNull("lineKey"))
            assertEquals(line.text, parsed.stringOrNull("text"))
            assertEquals(line.textHash, parsed.stringOrNull("textHash"))
            assertEquals(line.language, parsed.stringOrNull("language"))
        }
        // Stable output: the same request encodes byte for byte the same file.
        assertEquals(encode(request), encode(request))
    }

    @Test
    fun `the request contains no network or upload marker`() {
        val json = encode(requestFor(lines(2)))

        listOf("http://", "https://", "upload", "apiKey", "openai", "endpoint").forEach { marker ->
            assertFalse("导出文件不应包含 $marker", json.contains(marker))
        }
    }

    @Test
    fun `a truncated request is a parse error rather than a silent success`() {
        val json = encode(requestFor(lines(2)))

        try {
            Json.parse(json.dropLast(1))
            throw AssertionError("截断的请求文件必须被拒绝")
        } catch (expected: JsonException) {
            assertTrue(expected.message?.isNotEmpty() == true)
        }
    }

    private fun requestFor(
        lines: List<LyricLineEntity>,
        generatedAt: Long = 1L,
    ): GrammarPackRequest = buildRequest(
        trackExternalUuid = TRACK_UUID,
        versionUuid = VERSION,
        trackTitle = "Midnight Static",
        primaryLanguage = "en",
        trackFingerprint = TRACK_FINGERPRINT,
        lines = lines,
        generatedAt = generatedAt,
    )

    private fun firstLine(document: JsonValue.Obj): JsonValue.Obj = lineInFirstBatch(document, 0)

    private fun secondLine(document: JsonValue.Obj): JsonValue.Obj = lineInFirstBatch(document, 1)

    private fun lineInFirstBatch(document: JsonValue.Obj, index: Int): JsonValue.Obj {
        val batch = document.arrayOrNull("batches")?.firstOrNull() as JsonValue.Obj
        return batch.arrayOrNull("lines")?.get(index) as JsonValue.Obj
    }

    private fun lines(count: Int): List<LyricLineEntity> = (1..count).map { index ->
        lyricLine(
            order = index,
            text = "Line $index",
            start = index * 1_000L,
            end = (index + 1) * 1_000L,
        )
    }

    @Suppress("LongParameterList")
    private fun lyricLine(
        order: Int,
        text: String,
        start: Long = 0L,
        end: Long = 0L,
        language: String? = "en",
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private companion object {
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val VERSION = "12345678-1111-1111-1111-111111111111"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
