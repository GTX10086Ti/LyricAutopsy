package com.lyricautopsy.app.grammar

/**
 * Marker written into every Grammar Pack the app imports.
 *
 * The format name is deliberate and independent of the application version:
 * a returned pack must be recognisable years later, and a file that only looks
 * like JSON is not accepted as a pack (spec: validate the format and the schema
 * version before anything else).
 */
const val GRAMMAR_PACK_FORMAT = "lyricautopsy-grammar-pack"

/**
 * Version of the pack document shape (ticket 13: every pack is bound to one
 * lyric version through `manifest.versionUuid`). Unknown versions are rejected
 * outright; the app never guesses at a newer layout, because a misread pack
 * would attach wrong hints to real lyrics.
 *
 * Deliberately independent from `GRAMMAR_PACK_REQUEST_SCHEMA_VERSION`: the
 * request (input) and the pack (output) are separate contracts that may evolve
 * on their own. Changing one requires assessing whether the parser in
 * [GrammarPackParser] must move with it. Keeping the pack schema, the legacy
 * pack schema ([GRAMMAR_PACK_LEGACY_SCHEMA_VERSION]) and the request schema as
 * three separate constants (rather than sharing one) is what stops a
 * request-side bump from silently reinterpreting every stored pack.
 */
const val GRAMMAR_PACK_SCHEMA_VERSION = 2

/**
 * Legacy v1 pack documents (no `manifest.versionUuid`) stay readable so stored
 * legacy packs keep their actual schema value and an old answer is not lost.
 * A legacy pack is only accepted for one unambiguous, active, confirmed target
 * version (see [matchManifest]); otherwise a fresh request is required.
 */
const val GRAMMAR_PACK_LEGACY_SCHEMA_VERSION = 1

/**
 * One grammar hint inside a lyric line.
 *
 * [quote] is an exact, contiguous substring of the line's text: the prompt
 * forbids character offsets, so the location of a point is the quote itself
 * (the import locates it, a later ticket). [order] is the author-assigned
 * 1-based position, kept so the learner sees the points as the model meant
 * them, not as the JSON happened to be laid out.
 */
data class GrammarPoint(
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
)

/**
 * One lyric line of the pack, addressed by its stable [lineKey].
 *
 * [text], [textHash] and [language] echo the request and are optional here: a
 * model is asked to copy them, but their absence is not fatal at parse time.
 * They exist so a later validation step can cross-check the pack against the
 * requested lines without a second document.
 */
data class GrammarLine(
    val lineKey: String,
    val text: String?,
    val textHash: String?,
    val language: String?,
    val points: List<GrammarPoint>,
)

/**
 * Everything a pack claims about the song it was produced for.
 *
 * [trackExternalUuid], [trackFingerprint] and [lyricsFingerprint] are required:
 * a pack without them cannot be matched to a song at all. The remaining fields
 * are metadata the import displays or records (source, model, prompt version,
 * import batch), so they may be absent.
 */
data class GrammarPackManifest(
    val trackExternalUuid: String,
    val trackFingerprint: String,
    val lyricsFingerprint: String,
    /**
     * The lyric version this pack was produced for. Required and non-blank in
     * a v2 pack; `null` only for a legacy stored/returned v1 pack.
     */
    val versionUuid: String?,
    val primaryLanguage: String?,
    val promptVersion: String?,
    val model: String?,
    val explanationLanguage: String?,
    val generatedAt: Long?,
    val batchIndex: Int?,
    val batchTotal: Int?,
)

/** A parsed, structurally valid Grammar Pack; nothing in it is matched yet. */
data class GrammarPack(
    val schemaVersion: Int,
    val manifest: GrammarPackManifest,
    val lines: List<GrammarLine>,
)

/**
 * Outcome of reading a pack document.
 *
 * There is no third "partially parsed" state on purpose: a document that fails
 * any *structural* rule is [Rejected] as a whole, so a caller can never render a
 * half-read pack. Content legality is a separate, later judgement: a blank
 * `lineKey` or an invalid point is carried through as data (T14.3–T14.5 mark or
 * skip it), so one bad point never blocks the rest of a song's lines.
 */
sealed interface GrammarPackParse {
    data class Parsed(val pack: GrammarPack) : GrammarPackParse

    data class Rejected(val reason: String) : GrammarPackParse
}
