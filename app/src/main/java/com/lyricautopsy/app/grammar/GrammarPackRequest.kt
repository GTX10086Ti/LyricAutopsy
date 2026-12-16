package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.common.Sha256
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Marker written into every Grammar Pack request file. The format name is
 * independent of the application version, so an import can recognise a request
 * file even years later (prototype: the request and the returned pack share one
 * versioned contract).
 */
const val GRAMMAR_PACK_REQUEST_FORMAT = "lyricautopsy-grammar-pack-request"

/**
 * Bumped only when the request/response document shape changes incompatibly.
 * Ticket 13: v2 adds `versionUuid` so a request — and the answer produced from
 * it — is bound to one lyric version. Independent of
 * [GRAMMAR_PACK_SCHEMA_VERSION]: the input and the output are separate
 * contracts.
 */
const val GRAMMAR_PACK_REQUEST_SCHEMA_VERSION = 2

/**
 * Version of the prewritten prompt. It is written into the request so an
 * imported pack can record which instruction produced it (spec: show the prompt
 * version), and so two prompt revisions never look alike.
 *
 * v2 added the closed type-token list (the same constants T14.4 validates
 * against) and the pack header the parser requires, so a pack written by a v1
 * prompt is not interchangeable with one written by v2. v3 (ticket 13) asks for
 * a v2 pack whose manifest copies `versionUuid` verbatim and whose schema
 * version is [GRAMMAR_PACK_SCHEMA_VERSION].
 */
const val GRAMMAR_PACK_PROMPT_VERSION = "grammar-request-v3"

/**
 * Lines per batch. Long songs are exported in pieces of about this size so one
 * external model answer stays within a sane output length; the import merges
 * the returned packs by line key.
 */
const val GRAMMAR_PACK_BATCH_SIZE = 20

/** First-release explanation language: the learner reads Chinese explanations. */
const val GRAMMAR_PACK_EXPLANATION_LANGUAGE = "zh"

/** MIME type of the exported request file (plain JSON, like the user content). */
const val GRAMMAR_PACK_REQUEST_MIME_TYPE = "application/json"

/** Default file name offered by the SAF Create Document picker. */
const val GRAMMAR_PACK_REQUEST_FILE_NAME = "lyricautopsy-grammar-request.json"

/**
 * Who produced the request file (spec: the request records its generator
 * metadata). The name is the app, and the version is bumped whenever the
 * generated document changes in a way an importer may need to know about.
 * Deliberately a constant, not `BuildConfig`: the module does not generate it,
 * and a stable value keeps a request reproducible across builds.
 */
const val GRAMMAR_PACK_GENERATOR_NAME = "LyricAutopsy"

/** Version of the code that generated the request document. */
const val GRAMMAR_PACK_GENERATOR_VERSION = "1"

/** Upper bound on the grammar points the prompt asks for per line. */
const val GRAMMAR_PACK_MAX_POINTS_PER_LINE = 3

/** Language code used by the generic (non-English, non-Japanese) prompt. */
private const val LANGUAGE_ENGLISH = "en"

/** Language code prefix of the Japanese prompt. */
private const val LANGUAGE_JAPANESE_PREFIX = "ja"

/**
 * One lyric line inside a request batch.
 *
 * The line is addressed by its stable [lineKey] (language + normalized text +
 * duplicate ordinal), never by a local row id, so a returned pack still matches
 * after a re-import or a timestamp edit. [textHash] lets the import detect that
 * the same key now carries different text.
 */
data class GrammarRequestLine(
    val lineKey: String,
    val text: String,
    val textHash: String,
    val language: String,
)

/** One exported slice of a long song; [index] is 1-based, [total] is the count. */
data class GrammarRequestBatch(
    val index: Int,
    val total: Int,
    val lines: List<GrammarRequestLine>,
)

/**
 * The versioned Grammar Pack request: everything an external model needs, and
 * everything the import needs to reject an answer for the wrong song or the
 * wrong lyrics revision.
 *
 * Fingerprints carry the matching contract: [trackFingerprint] covers the
 * song's normalized metadata and [lyricsFingerprint] the ordered lyric text, so
 * a metadata-only difference can be surfaced while a lyrics mismatch rejects
 * the whole package. [generatedAt] is metadata only and never enters a
 * fingerprint.
 */
data class GrammarPackRequest(
    val trackExternalUuid: String,
    /** The lyric version this request was built for; never blank. */
    val versionUuid: String,
    val trackTitle: String?,
    val primaryLanguage: String?,
    val trackFingerprint: String,
    val lyricsFingerprint: String,
    val generatedAt: Long,
    val promptVersion: String,
    val explanationLanguage: String,
    val schemaVersion: Int,
    val batchSize: Int,
    val batches: List<GrammarRequestBatch>,
    val prompt: String,
)

/** SHA-256 of [text] encoded as UTF-8, lowercase hex. Stable across platforms. */
fun textHash(text: String): String = Sha256.hexOf(text)

/**
 * SHA-256 over `lineKey\0text\0language` of every line, in the order given.
 *
 * Callers pass the lines **already sorted by `lineOrder`** — both call sites go
 * through [toRequestLines], the only such mapping — so the fingerprint depends
 * on text, order and language only: editing LRC timestamps — which never
 * changes line order or text — leaves it identical, while changing a word,
 * moving a line or re-tagging its language always changes it. No field of the
 * surrounding request (title, time, model) is included, so only the lyrics
 * decide it.
 */
fun lyricsFingerprint(lines: List<GrammarRequestLine>): String {
    val builder = StringBuilder()
    lines.forEach { line ->
        builder.append(line.lineKey).append('\u0000')
        builder.append(line.text).append('\u0000')
        builder.append(line.language).append('\u0000')
    }
    return textHash(builder.toString())
}

/**
 * The one mapping from persisted rows to request lines: sorted by `lineOrder`,
 * `text` the normalized text, `language` the raw per-line language (empty when
 * untagged, matching the language segment of the key).
 *
 * [buildRequest] and [lyricsFingerprintOf] both go through this, so the
 * fingerprint an import checks against the database can never disagree with
 * the fingerprint of the same lines as they were exported. It is therefore the
 * unique mapping shared by export and verification — never re-implement the
 * ordering or the language fallback anywhere else.
 */
internal fun List<LyricLineEntity>.toRequestLines(): List<GrammarRequestLine> =
    sortedBy { it.lineOrder }
        .map { line ->
            GrammarRequestLine(
                lineKey = line.lineKey,
                text = line.normalizedText,
                textHash = textHash(line.normalizedText),
                // Must match the language segment of lineKey (see LineKey):
                // the raw language, empty when the line is not tagged.
                language = line.language ?: "",
            )
        }

/**
 * Fingerprint of these persisted lines, using exactly the export mapping
 * ([toRequestLines]). This is the "current lyrics" side of the manifest match:
 * a pack whose manifest fingerprint differs from this value was produced for
 * another revision of the lyrics and is rejected as a whole.
 */
fun lyricsFingerprintOf(lines: List<LyricLineEntity>): String =
    lyricsFingerprint(lines.toRequestLines())

/**
 * Builds the request for one track.
 *
 * Every line is exported in `lineOrder` order — invalid or unmatched lines are
 * not filtered here, because the import (a later ticket) is where a pack's
 * line-level failures are decided; dropping them at export would make the
 * lyrics fingerprint disagree with the pack produced for the same song.
 *
 * The exported per-line `language` is exactly the language segment of that
 * line's [LyricLineEntity.lineKey] — both are the raw line language, so a line
 * without its own language exports `""` (meaning "this line is not tagged on
 * its own") and its key starts with `"|"`. The document-level
 * [primaryLanguage] is the fallback for readers: the import adopts the primary
 * language when the line's field is empty. Exporting the fallback here instead
 * would let one line claim `language: "ja"` while its key says nothing, and a
 * key-matched check in the import would then reject a correct pack.
 *
 * [batchSize] is clamped to at least 1 so a bad caller cannot produce zero
 * lines per batch and an endless batch list.
 */
@Suppress("LongParameterList")
fun buildRequest(
    trackExternalUuid: String,
    versionUuid: String,
    trackTitle: String?,
    primaryLanguage: String?,
    trackFingerprint: String,
    lines: List<LyricLineEntity>,
    generatedAt: Long,
    batchSize: Int = GRAMMAR_PACK_BATCH_SIZE,
    explanationLanguage: String = GRAMMAR_PACK_EXPLANATION_LANGUAGE,
): GrammarPackRequest {
    require(versionUuid.isNotBlank()) { "Grammar request version UUID must not be blank" }
    val effectiveBatchSize = batchSize.coerceAtLeast(1)
    val requestLines = lines.toRequestLines()
    val chunks = if (requestLines.isEmpty()) {
        emptyList()
    } else {
        requestLines.chunked(effectiveBatchSize)
    }
    return GrammarPackRequest(
        trackExternalUuid = trackExternalUuid,
        versionUuid = versionUuid,
        trackTitle = trackTitle,
        primaryLanguage = primaryLanguage,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint(requestLines),
        generatedAt = generatedAt,
        promptVersion = GRAMMAR_PACK_PROMPT_VERSION,
        explanationLanguage = explanationLanguage,
        schemaVersion = GRAMMAR_PACK_REQUEST_SCHEMA_VERSION,
        batchSize = effectiveBatchSize,
        batches = chunks.mapIndexed { index, chunk ->
            GrammarRequestBatch(index = index + 1, total = chunks.size, lines = chunk)
        },
        prompt = promptFor(primaryLanguage, explanationLanguage),
    )
}

/**
 * The prewritten prompt for [language], keyed on the track's primary language.
 *
 * Every variant states the same hard rules — JSON only, keep the line key and
 * the original text, at most [GRAMMAR_PACK_MAX_POINTS_PER_LINE] points per
 * line, omit what is uncertain, quote only exact substrings, explain in plain
 * text, never emit HTML/scripts — and differs only in the language-specific
 * guidance: the Japanese prompt adds particles and conjugation, the English
 * prompt covers articles, tense and word order, and anything else (including an
 * untagged track) gets the generic wording with an explicit note that it may
 * not fit the song.
 *
 * [explanationLanguage] is the language the points are explained in; it also
 * shapes the rules block, so the prompt can never ask for Chinese explanations
 * while the request declares another language.
 *
 * The `type` enumeration in the rules block is the **same constant** the
 * validator checks against ([ENGLISH_GRAMMAR_TYPES] / [JAPANESE_GRAMMAR_TYPES]),
 * so a model that follows the prompt cannot produce a type the import then
 * rejects as [GrammarPointIssue.UNSUPPORTED_TYPE]. Generic (non-Japanese)
 * tracks get the English set, matching the validator's fallback.
 */
fun promptFor(
    language: String?,
    explanationLanguage: String = GRAMMAR_PACK_EXPLANATION_LANGUAGE,
): String {
    val code = language?.trim()?.lowercase().orEmpty()
    val japanese = code.startsWith(LANGUAGE_JAPANESE_PREFIX)
    val intro = when {
        japanese -> JAPANESE_INTRO
        code.startsWith(LANGUAGE_ENGLISH) -> ENGLISH_INTRO
        // No primary language, or an unknown one: the generic wording, which
        // states that the categories may not fit rather than silently claiming
        // the song is English.
        else -> GENERIC_INTRO
    }
    // Joined as whole blocks: interpolating a multi-line string inside another
    // `trimIndent` raw string would keep the outer indentation.
    return listOf(intro, rulesFor(explanationLanguage, grammarTypesFor(japanese)), OUTPUT_TITLE, OUTPUT_SHAPE)
        .joinToString("\n\n")
}

/**
 * The `type` vocabulary the prompt offers for this prompt variant. It is read
 * from the validator's constants, never copied: the prompt and the whitelist
 * are one contract, so a type added to (or removed from) the whitelist changes
 * both in the same edit. Everything that is not Japanese gets the English set,
 * exactly as [validateGrammarPoints] falls back.
 */
private fun grammarTypesFor(japanese: Boolean): Set<String> =
    if (japanese) JAPANESE_GRAMMAR_TYPES else ENGLISH_GRAMMAR_TYPES

/** Human name of an explanation language code, used inside the rules block. */
private fun explanationLanguageName(code: String): String = when (code.trim().lowercase()) {
    "zh" -> "Chinese"
    "en" -> "English"
    else -> code
}

/**
 * The hard rules shared by every prompt variant. [explanationLanguage] names
 * the language the explanations must be written in, so the instruction and the
 * `explanationLanguage` field of the request always agree. [grammarTypes] is
 * the closed `type` vocabulary of this variant, rendered verbatim into rule 11
 * so the model is told the exact tokens the validator accepts.
 */
private fun rulesFor(explanationLanguage: String, grammarTypes: Set<String>): String = """
Hard rules:
1. Output JSON only. No prose, no Markdown fences, no comments before or after the JSON.
2. Copy every lineKey from the request exactly, and copy each lyric line's text exactly.
3. Give at most $GRAMMAR_PACK_MAX_POINTS_PER_LINE grammar points per line, ordered by `order` starting at 1.
4. Omit a point when you are not sure; a missing point is better than a doubtful one.
5. `quote` must be an exact contiguous substring of that line's text. Do not return character offsets.
6. `explanation` must be plain text in ${explanationLanguageName(explanationLanguage)}. Never emit HTML, scripts, links or any markup.
7. Never change, translate or shorten the requested lines.
8. The answer must carry the pack header: `format` (the literal "$GRAMMAR_PACK_FORMAT"), `schemaVersion` (`$GRAMMAR_PACK_SCHEMA_VERSION`) and `manifest`.
9. `manifest` must copy `trackExternalUuid`, `versionUuid`, `trackFingerprint`, `lyricsFingerprint`, `primaryLanguage`, `promptVersion` and `explanationLanguage` verbatim from the request. Do not rewrite a fingerprint and never invent or substitute a version UUID.
10. Answer exactly one batch: copy that batch's index and total into `batchIndex` and `batchTotal`, and put your model name in `model`.
11. `type` must be exactly one of these tokens, copied verbatim in lowercase. Never invent a synonym or a phrase of your own (not "articles", not "tense and aspect"): ${grammarTypes.joinToString(", ")}.
""".trimIndent()

private val OUTPUT_TITLE = "Output structure:"

private val OUTPUT_SHAPE = """
{
  "format": "lyricautopsy-grammar-pack",
  "schemaVersion": ${GRAMMAR_PACK_SCHEMA_VERSION},
  "manifest": {
    "trackExternalUuid": "<copy verbatim from the request>",
    "versionUuid": "<copy verbatim from the request>",
    "trackFingerprint": "<copy verbatim from the request>",
    "lyricsFingerprint": "<copy verbatim from the request>",
    "primaryLanguage": "<copy from the request, or null>",
    "promptVersion": "<copy verbatim from the request>",
    "explanationLanguage": "<copy verbatim from the request>",
    "model": "<name of the model answering>",
    "batchIndex": 1,
    "batchTotal": 1
  },
  "lines": [
    {
      "lineKey": "<the lineKey copied from the request, unchanged>",
      "points": [
        {"type": "<a type token from rule 11>", "quote": "<exact substring of the line>",
         "explanation": "<plain text>", "order": 1}
      ]
    }
  ]
}
""".trimIndent()

private val ENGLISH_INTRO = """
You are a grammar tutor for English song lyrics. The request lists the lyric lines of one song, in order.
Find the grammar worth learning in each line, for example articles, tense and aspect, modal verbs,
prepositions, word order, ellipsis and fixed collocations.
""".trimIndent()

private val JAPANESE_INTRO = """
You are a grammar tutor for Japanese song lyrics. The request lists the lyric lines of one song, in order.
Find the grammar worth learning in each line, and pay special attention to 助詞 (particles such as は, が,
を, に, で, と) and 活用 (verb and adjective conjugation: tense, negation, passive, causative), as well as
sentence-final forms and omitted subjects.
""".trimIndent()

private val GENERIC_INTRO = """
You are a grammar tutor for song lyrics. The request lists the lyric lines of one song, in order.
The song's primary language is not known to be English or Japanese, so this is the generic English prompt:
the grammar categories may not fit the language, and lines with nothing to teach can be omitted.
""".trimIndent()

/**
 * Serializes [request] with a fixed field order, so two equal requests produce
 * byte-identical files and a diff only ever shows real changes.
 *
 * `lines` carries `lineKey`, `text`, `textHash` and `language` per line;
 * `batches` carries `index`/`total` so a merged multi-batch pack can be
 * reassembled. `generator` names the producing app and its document version, so
 * an imported pack can say what wrote the request. Nothing in the document
 * points at a local database id.
 */
fun encode(request: GrammarPackRequest): String = Json.write(
    JsonValue.Obj(
        linkedMapOf(
            "format" to JsonValue.Str(GRAMMAR_PACK_REQUEST_FORMAT),
            "generator" to JsonValue.Obj(
                linkedMapOf(
                    "name" to JsonValue.Str(GRAMMAR_PACK_GENERATOR_NAME),
                    "version" to JsonValue.Str(GRAMMAR_PACK_GENERATOR_VERSION),
                ),
            ),
            "schemaVersion" to JsonValue.Num(request.schemaVersion.toLong()),
            "promptVersion" to JsonValue.Str(request.promptVersion),
            "explanationLanguage" to JsonValue.Str(request.explanationLanguage),
            "primaryLanguage" to (request.primaryLanguage?.let(JsonValue::Str) ?: JsonValue.Null),
            "trackExternalUuid" to JsonValue.Str(request.trackExternalUuid),
            "versionUuid" to JsonValue.Str(request.versionUuid),
            "trackTitle" to (request.trackTitle?.let(JsonValue::Str) ?: JsonValue.Null),
            "trackFingerprint" to JsonValue.Str(request.trackFingerprint),
            "lyricsFingerprint" to JsonValue.Str(request.lyricsFingerprint),
            "generatedAt" to JsonValue.Num(request.generatedAt),
            "batchSize" to JsonValue.Num(request.batchSize.toLong()),
            "batches" to JsonValue.Arr(
                request.batches.map { batch ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "index" to JsonValue.Num(batch.index.toLong()),
                            "total" to JsonValue.Num(batch.total.toLong()),
                            "lines" to JsonValue.Arr(
                                batch.lines.map { line ->
                                    JsonValue.Obj(
                                        linkedMapOf(
                                            "lineKey" to JsonValue.Str(line.lineKey),
                                            "text" to JsonValue.Str(line.text),
                                            "textHash" to JsonValue.Str(line.textHash),
                                            "language" to JsonValue.Str(line.language),
                                        ),
                                    )
                                },
                            ),
                        ),
                    )
                },
            ),
            "prompt" to JsonValue.Str(request.prompt),
        ),
    ),
)
