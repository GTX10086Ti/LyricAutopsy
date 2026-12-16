package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first

/**
 * Shared fixtures for T14.13's Grammar Pack contract suite (instrumented tests).
 *
 * The unit-test twin of this file lives in `src/test/...`; the two source sets
 * cannot share code, so the small amount of shape-building is repeated here on
 * purpose (ticket note: "两份允许少量重复"). It stays thin — rows, packs,
 * documents and a three-table snapshot — and asserts nothing, because every
 * expectation belongs to the test that states it.
 *
 * [snapshot] and [count] exist because the contract is about *not writing*: a
 * failed or rejected import must leave all three pack tables byte-for-byte as
 * they were, which can only be shown by comparing full rows.
 */
object GrammarPackContractFixtures {
    const val TRACK_UUID = "aaaaaaaa-1111-2222-3333-444444444444"
    const val OTHER_TRACK_UUID = "bbbbbbbb-1111-2222-3333-444444444444"
    const val TRACK_FINGERPRINT = "fingerprint-of-contract-instrumented-track"
    const val CREATED_AT = 1_699_999_900_000L
    const val NOW = 1_700_000_000_000L
    const val OLD_IMPORTED_AT = 1_700_000_100_000L
    const val FIXED_AT = 1_700_000_900_000L
    const val NEW_IMPORTED_AT = 1_700_000_200_000L

    /** 64 lowercase hex: a stale revision, not a malformed fingerprint. */
    const val STALE_FINGERPRINT =
        "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

    fun track() = TrackEntity(
        externalUuid = TRACK_UUID,
        title = "Midnight Static",
        artist = "The Static",
        durationMs = null,
        primaryLanguage = "en",
        sourceFingerprint = TRACK_FINGERPRINT,
        createdAt = CREATED_AT,
    )

    fun lyricLine(
        trackId: Long,
        order: Int,
        text: String,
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
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of("en", text, 1),
    )

    fun threeLines(trackId: Long): List<LyricLineEntity> = listOf(
        lyricLine(trackId, 1, "Hello world"),
        lyricLine(trackId, 2, "Sing it again"),
        lyricLine(trackId, 3, "Fade to black"),
    )

    fun expectation(
        lines: List<LyricLineEntity>,
        trackExternalUuid: String = TRACK_UUID,
        versionUuid: String = TRACK_UUID,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = lyricsFingerprintOf(lines),
        targetIsActive: Boolean = true,
        matchingVersionUuids: Set<String> = setOf(versionUuid),
    ) = GrammarPackExpectation(
        trackExternalUuid = trackExternalUuid,
        versionUuid = versionUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint,
        primaryLanguage = "en",
        targetIsActive = targetIsActive,
        matchingVersionUuids = matchingVersionUuids,
    )

    fun point(
        type: String = "tense",
        quote: String,
        explanation: String = "A hint about \"$quote\".",
        order: Int = 1,
    ) = GrammarPoint(type = type, quote = quote, explanation = explanation, order = order)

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
        lines: List<LyricLineEntity>,
        packLines: List<GrammarLine>,
        lyricsFingerprint: String = lyricsFingerprintOf(lines),
        model: String = "contract-model",
        promptVersion: String = "prompt-contract-v1",
        versionUuid: String? = TRACK_UUID,
        batchIndex: Int? = 1,
        batchTotal: Int? = 1,
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = TRACK_UUID,
            trackFingerprint = TRACK_FINGERPRINT,
            lyricsFingerprint = lyricsFingerprint,
            versionUuid = versionUuid,
            primaryLanguage = "en",
            promptVersion = promptVersion,
            model = model,
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        ),
        lines = packLines,
    )

    /** Compact JSON for a returned pack; [lyricsFingerprint] is overridable for stale cases. */
    fun document(
        pack: GrammarPack,
        lyricsFingerprint: String = pack.manifest.lyricsFingerprint,
    ): String {
        val manifest = pack.manifest
        val lines = pack.lines.joinToString(", ") { line ->
            "{" + listOfNotNull(
                field("lineKey", line.lineKey),
                field("text", line.text),
                field("textHash", line.textHash),
                field("language", line.language),
            ).joinToString(", ") + ", \"points\": [" + line.points.joinToString(", ") { point ->
                "{" + listOfNotNull(
                    field("type", point.type),
                    field("quote", point.quote),
                    field("explanation", point.explanation),
                    "\"order\": ${point.order}",
                ).joinToString(", ") + "}"
            } + "]}"
        }
        return "{" + listOfNotNull(
            field("format", GRAMMAR_PACK_FORMAT),
            "\"schemaVersion\": ${pack.schemaVersion}",
            "\"manifest\": {" + listOfNotNull(
                field("trackExternalUuid", manifest.trackExternalUuid),
                field("trackFingerprint", manifest.trackFingerprint),
                field("lyricsFingerprint", lyricsFingerprint),
                field("versionUuid", manifest.versionUuid),
                field("primaryLanguage", manifest.primaryLanguage),
                field("promptVersion", manifest.promptVersion),
                field("model", manifest.model),
                field("explanationLanguage", manifest.explanationLanguage),
                manifest.batchIndex?.let { "\"batchIndex\": $it" },
                manifest.batchTotal?.let { "\"batchTotal\": $it" },
            ).joinToString(", ") + "}",
            "\"lines\": [$lines]",
        ).joinToString(", ") + "}"
    }

    /** Every row of the three pack tables, for before/after comparison. */
    suspend fun snapshot(dao: GrammarPackDao): GrammarPackSnapshot {
        val pack = dao.observePack(TRACK_UUID).first()
        val storedLines = if (pack == null) emptyList() else dao.observeLines(pack.id).first()
        return GrammarPackSnapshot(
            packs = listOfNotNull(pack),
            lines = storedLines,
            points = storedLines.flatMap { line -> dao.observePoints(line.id).first() },
        )
    }

    fun count(database: LyricAutopsyDatabase, table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM `$table`", emptyArray())
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun field(name: String, value: String?): String? =
        value?.let { "\"$name\": ${jsonString(it)}" }
}

/** All rows of the three pack tables; equality is the "nothing was written" proof. */
data class GrammarPackSnapshot(
    val packs: List<GrammarPackEntity>,
    val lines: List<GrammarPackLineEntity>,
    val points: List<GrammarPackPointEntity>,
)

/** JSON string literal; lyric/explanation fixtures are plain text but quoting is cheap. */
private fun jsonString(value: String): String {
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
