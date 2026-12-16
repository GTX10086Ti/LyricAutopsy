package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey

/**
 * Shared fixtures for T14.13's Grammar Pack contract suite (unit tests).
 *
 * Deliberately thin: it builds the documents and rows the contract is stated
 * over, and nothing else. It never asserts and never decides — every expectation
 * belongs to the test that states it — so a rule change shows up as a failing
 * test, not as a quietly adjusted fixture.
 *
 * The `document(...)` builder is a compact JSON writer instead of a copy of
 * `GrammarPackRequest.encode`: the contract is about *reading a returned pack*,
 * so the fixture must be able to emit documents that are deliberately broken
 * (missing `format`, unsupported `schemaVersion`, absent required manifest
 * fields), which a request encoder can never produce.
 *
 * The androidTest source set cannot see this file, so
 * `androidTest/.../GrammarPackContractFixtures.kt` repeats the small amount of
 * shape it needs — see the ticket note on the deliberate duplication.
 */
object GrammarPackContractFixtures {
    const val TRACK_ID = 7L
    const val TRACK_UUID = "11111111-2222-3333-4444-555555555555"
    const val TRACK_VERSION = "aaaaaaaa-2222-3333-4444-555555555555"
    const val OTHER_VERSION = "bbbbbbbb-2222-3333-4444-555555555555"
    const val OTHER_TRACK_UUID = "99999999-8888-7777-6666-555555555555"
    const val TRACK_FINGERPRINT = "fingerprint-of-contract-track"

    const val NOW = 1_700_000_000_000L
    const val OLD_IMPORTED_AT = 1_700_000_100_000L
    const val FIXED_AT = 1_700_000_900_000L
    const val NEW_IMPORTED_AT = 1_700_000_200_000L

    /** 64 lowercase hex characters; only its shape matters to the format check. */
    const val HEX_A = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    /** A second, different 64-hex value: a stale revision rather than a malformed one. */
    const val HEX_B = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

    /**
     * One persisted lyric line. Timestamps are parameters because the stale
     * contract distinguishes a text edit from a re-time: only the former may
     * change the lyrics fingerprint.
     */
    fun lyricLine(
        order: Int,
        text: String,
        trackId: Long = TRACK_ID,
        language: String? = "en",
        startTimeMs: Long = order * 1_000L,
        endTimeMs: Long = (order + 1) * 1_000L,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = startTimeMs,
        endTimeMs = endTimeMs,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of(language, text, 1),
    )

    /** The three lines every cross-module case is stated over. */
    fun threeLines(): List<LyricLineEntity> = listOf(
        lyricLine(1, "Hello world"),
        lyricLine(2, "Sing it again"),
        lyricLine(3, "Fade to black"),
    )

    fun expectation(
        lines: List<LyricLineEntity> = threeLines(),
        trackExternalUuid: String = TRACK_UUID,
        versionUuid: String = TRACK_VERSION,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = lyricsFingerprintOf(lines),
        primaryLanguage: String? = "en",
        targetIsActive: Boolean = true,
        matchingVersionUuids: Set<String> = setOf(versionUuid),
    ) = GrammarPackExpectation(
        trackExternalUuid = trackExternalUuid,
        versionUuid = versionUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint,
        primaryLanguage = primaryLanguage,
        targetIsActive = targetIsActive,
        matchingVersionUuids = matchingVersionUuids,
    )

    fun manifest(
        lines: List<LyricLineEntity> = threeLines(),
        trackExternalUuid: String = TRACK_UUID,
        versionUuid: String? = TRACK_VERSION,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = lyricsFingerprintOf(lines),
        primaryLanguage: String? = "en",
        promptVersion: String? = "prompt-contract-v1",
        model: String? = "contract-model",
        explanationLanguage: String? = "zh",
        generatedAt: Long? = NOW,
        batchIndex: Int? = 1,
        batchTotal: Int? = 1,
    ) = GrammarPackManifest(
        trackExternalUuid = trackExternalUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint,
        versionUuid = versionUuid,
        primaryLanguage = primaryLanguage,
        promptVersion = promptVersion,
        model = model,
        explanationLanguage = explanationLanguage,
        generatedAt = generatedAt,
        batchIndex = batchIndex,
        batchTotal = batchTotal,
    )

    fun point(
        type: String = "tense",
        quote: String = "Hello",
        explanation: String = "A hint about \"$quote\".",
        order: Int = 1,
    ) = GrammarPoint(type = type, quote = quote, explanation = explanation, order = order)

    /** One pack line echoing a real row, with a valid default point. */
    fun packLine(
        line: LyricLineEntity,
        points: List<GrammarPoint> = listOf(point(quote = line.normalizedText.substringBefore(' '))),
    ) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = points,
    )

    fun pack(
        packLines: List<GrammarLine>,
        lines: List<LyricLineEntity> = threeLines(),
        trackExternalUuid: String = TRACK_UUID,
        versionUuid: String = TRACK_VERSION,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = lyricsFingerprintOf(lines),
        batchIndex: Int? = 1,
        batchTotal: Int? = 1,
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = manifest(
            lines = lines,
            trackExternalUuid = trackExternalUuid,
            versionUuid = versionUuid,
            trackFingerprint = trackFingerprint,
            lyricsFingerprint = lyricsFingerprint,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        ),
        lines = packLines,
    )

    /** Plans one pack against the same rows it describes, unconfirmed metadata. */
    fun plan(
        packLines: List<GrammarLine>,
        lines: List<LyricLineEntity> = threeLines(),
    ): GrammarPackImportPlan =
        planGrammarPackImport(pack(packLines, lines), expectation(lines), lines, false)

    /** The plan of a single pack line carrying [points], matched to [line]. */
    fun planForPoints(
        line: LyricLineEntity,
        points: List<GrammarPoint>,
    ): GrammarPackImportPlan = plan(listOf(packLine(line, points)), listOf(line))

    /**
     * A returned pack document as JSON.
     *
     * Every header and required manifest field is nullable so a test can leave
     * exactly one of them out; optional manifest fields are omitted when null,
     * which the parser is documented to accept. The output is compact JSON
     * because the contract under test is the reader, not the formatting.
     */
    @Suppress("LongParameterList")
    fun document(
        lines: List<LyricLineEntity> = threeLines(),
        packLines: List<GrammarLine> = emptyList(),
        format: String? = GRAMMAR_PACK_FORMAT,
        schemaVersion: Int? = GRAMMAR_PACK_SCHEMA_VERSION,
        trackExternalUuid: String? = TRACK_UUID,
        trackFingerprint: String? = TRACK_FINGERPRINT,
        lyricsFingerprint: String? = lyricsFingerprintOf(lines),
        versionUuid: String? = TRACK_VERSION,
        primaryLanguage: String? = "en",
        promptVersion: String? = "prompt-contract-v1",
        model: String? = "contract-model",
        batchIndex: Int? = 1,
        batchTotal: Int? = 1,
    ): String {
        val manifest = listOfNotNull(
            field("trackExternalUuid", trackExternalUuid),
            field("trackFingerprint", trackFingerprint),
            field("lyricsFingerprint", lyricsFingerprint),
            field("versionUuid", versionUuid),
            field("primaryLanguage", primaryLanguage),
            field("promptVersion", promptVersion),
            field("model", model),
            number("batchIndex", batchIndex),
            number("batchTotal", batchTotal),
        ).joinToString(", ")
        val lineArray = packLines.joinToString(", ") { line ->
            val points = line.points.joinToString(", ") { point ->
                "{" + listOfNotNull(
                    field("type", point.type),
                    field("quote", point.quote),
                    field("explanation", point.explanation),
                    number("order", point.order),
                ).joinToString(", ") + "}"
            }
            "{" + listOfNotNull(
                field("lineKey", line.lineKey),
                field("text", line.text),
                field("textHash", line.textHash),
                field("language", line.language),
            ).joinToString(", ") + ", \"points\": [$points]}"
        }
        return listOfNotNull(
            field("format", format),
            number("schemaVersion", schemaVersion),
            "\"manifest\": {$manifest}",
            "\"lines\": [$lineArray]",
        ).joinToString(", ", prefix = "{", postfix = "}")
    }

    fun packEntity(
        lyricsFingerprint: String = lyricsFingerprintOf(threeLines()),
        importedAt: Long = NOW,
    ) = GrammarPackEntity(
        trackExternalUuid = TRACK_UUID,
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
        model = "contract-model",
        promptVersion = "prompt-contract-v1",
        explanationLanguage = "zh",
        lyricsFingerprint = lyricsFingerprint,
        trackFingerprint = TRACK_FINGERPRINT,
        primaryLanguage = "en",
        batchIndex = 1,
        batchTotal = 1,
        packGeneratedAt = NOW,
        importedAt = importedAt,
        versionUuid = TRACK_VERSION,
    )

    private fun field(name: String, value: String?): String? =
        value?.let { "\"$name\": ${jsonString(it)}" }

    private fun number(name: String, value: Int?): String? =
        value?.let { "\"$name\": $it" }
}

/** JSON string literal with the control characters a lyric fixture may carry. */
internal fun jsonString(value: String): String {
    val builder = StringBuilder(value.length + 2)
    builder.append('"')
    for (character in value) {
        when (character) {
            '"' -> builder.append("\\\"")
            '\\' -> builder.append("\\\\")
            '\n' -> builder.append("\\n")
            '\r' -> builder.append("\\r")
            '\t' -> builder.append("\\t")
            else -> builder.append(character)
        }
    }
    builder.append('"')
    return builder.toString()
}

/**
 * A writer that models one Room transaction: it stages every accepted line,
 * throws at a chosen line if asked, and only then commits.
 *
 * That order is the point of the AC4 test: a failure must leave the previously
 * committed snapshot untouched, and the only way a fake can prove it is by
 * never mutating its committed state before the throw.
 */
internal class FakeAtomicWriter : GrammarPackAtomicWriter {
    private val committed = LinkedHashMap<String, List<GrammarPointPersistence>>()

    /** Every accepted batch passed to [write], in call order, for call-count assertions. */
    val calls = ArrayList<List<GrammarLinePersistence>>()

    /** 0-based index of the accepted line that should fail, or `null` for success. */
    var failAtLineIndex: Int? = null

    override suspend fun write(
        trackId: Long,
        pack: GrammarPack,
        lines: List<GrammarLinePersistence>,
    ): Long {
        calls += lines.map { it.copy(points = it.points.toList()) }
        failAtLineIndex?.let { index ->
            if (index < lines.size) throw IllegalStateException("injected write failure at line $index")
        }
        lines.forEach { line -> committed[line.lineKey] = line.points.toList() }
        return PACK_ID
    }

    fun pointCount(): Int = committed.values.sumOf { it.size }

    fun snapshot(): Map<String, List<GrammarPointPersistence>> =
        committed.mapValues { (_, points) -> points.toList() }

    companion object {
        const val PACK_ID = 99L
    }
}

/** A real sink that keeps its points in memory, so "cancel" is observable. */
internal class RecordingSink(seed: Map<String, List<StoredGrammarPoint>> = emptyMap()) :
    GrammarPackSink {
    private val stored = LinkedHashMap<String, MutableList<StoredGrammarPoint>>()

    /** Every whole-line replacement, in call order; empty means no write happened. */
    val replacements = ArrayList<Pair<String, List<StoredGrammarPoint>>>()

    init {
        seed.forEach { (key, points) -> stored[key] = points.toMutableList() }
    }

    override suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>> =
        stored.mapValues { (_, points) -> points.toList() }

    override suspend fun replaceLinePoints(
        trackId: Long,
        lineKey: String,
        points: List<StoredGrammarPoint>,
    ) {
        replacements += lineKey to points.toList()
        stored[lineKey] = points.toMutableList()
    }

    fun snapshot(): Map<String, List<StoredGrammarPoint>> =
        stored.mapValues { (_, points) -> points.toList() }
}
