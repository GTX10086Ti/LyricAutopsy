package com.lyricautopsy.app.grammar

/**
 * What the current library says a pack must match: the song identity and the
 * two fingerprints, plus the song-level language the request was exported with.
 *
 * [trackFingerprint] is the **source** fingerprint the library stores for the
 * track (audio URI plus the raw lyric lines, timestamps included), not a hash
 * of normalized metadata. It is compared as an opaque string: the import layer
 * owns its format, and only a difference matters here.
 *
 * [lyricsFingerprint] is the export's ordered lyric fingerprint
 * ([lyricsFingerprintOf]), so both sides of that comparison are produced by the
 * same code path and can never be computed two different ways.
 */
data class GrammarPackExpectation(
    val trackExternalUuid: String,
    /**
     * The confirmed lyric version this import targets. Captured before preview
     * starts; blank means no confirmed target, so nothing may be applied.
     */
    val versionUuid: String,
    val trackFingerprint: String,
    val lyricsFingerprint: String,
    val primaryLanguage: String?,
    /**
     * Whether [versionUuid] was the Song's active version when the target was
     * captured. Required — there is no default, so every caller states the
     * active state it observed. A stale target rejects every pack at match
     * time, and the writer re-checks the live state inside the write
     * transaction at apply time.
     */
    val targetIsActive: Boolean,
    /**
     * Every version of this Song whose original-lyrics fingerprint (computed
     * with [lyricsFingerprintOf] over that version's own lines) equals
     * [lyricsFingerprint] — see [matchingVersionsFor]. Required: callers must
     * compute the full candidate set from all of the Song's versions rather
     * than assuming the confirmed target is the only one.
     *
     * A standalone legacy v1 response carries no version UUID, so it is
     * accepted only when this set is exactly the confirmed, active target;
     * several matching versions require a fresh request.
     */
    val matchingVersionUuids: Set<String>,
)

/**
 * The versions of one Song whose original lyrics share [lyricsFingerprint].
 *
 * [versionFingerprints] maps each version UUID owned by the Song to the
 * lyrics fingerprint of that version's original lines (the same
 * [lyricsFingerprintOf] the request and pack use). The result is the candidate
 * set a [GrammarPackExpectation.matchingVersionUuids] must carry: a legacy v1
 * pack names no version, so it may be accepted only when the Song has exactly
 * one matching version and that version is the confirmed, active target. A
 * blank fingerprint matches nothing.
 */
fun matchingVersionsFor(
    lyricsFingerprint: String,
    versionFingerprints: Map<String, String>,
): Set<String> {
    if (lyricsFingerprint.isBlank()) return emptySet()
    return versionFingerprints.filterValues { it == lyricsFingerprint }.keys
}

/**
 * Why a pack is refused outright.
 *
 * A typed cause lets the import (T14.5) tell its three very different outcomes
 * apart without inspecting text: the learner opened the wrong song's pack, the
 * lyrics moved on after the pack was requested, or the document itself carries
 * a nonsense fingerprint (a model that rewrote the hex, a hand edit, a
 * different hash algorithm). The last case is not a lyrics change and must not
 * be reported as one.
 */
enum class GrammarPackRejection {
    /** The pack names another song, so no line of it is trustworthy here. */
    TRACK_UUID_MISMATCH,

    /** Same song, but the lyrics fingerprint differs: a stale revision. */
    LYRICS_FINGERPRINT_MISMATCH,

    /** Either side's lyrics fingerprint is not 64 lowercase hex characters. */
    MALFORMED_FINGERPRINT,

    /** A v2 pack names another lyric version than the confirmed target. */
    VERSION_UUID_MISMATCH,

    /** The captured target is blank, unconfirmed or no longer the active version. */
    STALE_TARGET,

    /**
     * A legacy v1 response cannot be tied to one unambiguous matching version
     * (several versions match, or the candidate set is unknown).
     */
    LEGACY_VERSION_AMBIGUOUS,
}

/**
 * Acceptable metadata differences: the pack still belongs to this song and
 * these lyrics, so the import may proceed after an explicit warning.
 */
enum class GrammarPackMetadataMismatch {
    /** The source fingerprint differs (another audio file or other raw lines). */
    TRACK_FINGERPRINT_DIFFERS,

    /** Both sides declare a primary language and the two disagree. */
    PRIMARY_LANGUAGE_DIFFERS,

    /** The pack declares no primary language while the library declares one. */
    PRIMARY_LANGUAGE_UNDECLARED,
}

/**
 * The learner-facing sentence for one acceptable metadata difference, without the
 * two sides' values.
 *
 * It lives next to the enum, the single place that decides the reason, so a
 * warning's [GrammarPackManifestMatch.Warning.detail] can be built from it
 * instead of repeating the wording. Values that only matter for logs are
 * appended by the caller.
 */
fun GrammarPackMetadataMismatch.message(): String = when (this) {
    GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS ->
        "音源或原始歌词文件可能已变化（不影响歌词内容匹配）。"
    GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_DIFFERS ->
        "包声明的主语言与本机不一致，仍按本机主语言导入。"
    GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_UNDECLARED ->
        "包未声明主语言，将按本机主语言处理。"
}

/**
 * The learner-facing sentence for one package-level refusal.
 *
 * Same reason as the metadata message: it sits next to the enum so
 * [GrammarPackManifestMatch.message] and the `detail` of
 * [GrammarPackManifestMatch.Rejected] share exactly one wording per cause.
 */
fun GrammarPackRejection.message(): String = when (this) {
    GrammarPackRejection.TRACK_UUID_MISMATCH -> "该 Grammar Pack 属于另一首歌，整包拒绝。"
    GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH -> "歌词已变化，整包拒绝（请重新导出请求）。"
    GrammarPackRejection.MALFORMED_FINGERPRINT -> "指纹格式无效（应为 64 位小写十六进制），整包拒绝。"
    GrammarPackRejection.VERSION_UUID_MISMATCH -> "该 Grammar Pack 属于另一个歌词版本，整包拒绝。"
    GrammarPackRejection.STALE_TARGET -> "目标歌词版本已切换或未确认，整包拒绝（请重新导出请求）。"
    GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS ->
        "旧版 Grammar Pack 无法唯一确定歌词版本，整包拒绝（请重新导出请求）。"
}

/**
 * Result of matching a pack's manifest to the current song.
 *
 * [Match] means every compared field agrees. [Warning] means the pack belongs
 * to this song and these lyrics but some metadata differs — the spec allows a
 * metadata-only difference after an explicit warning. [Rejected] means the pack
 * cannot be attached at all: it names a different song, a different revision of
 * the lyrics, or carries an unusable fingerprint.
 *
 * Both failure states keep machine-readable [Warning.reasons] / [Rejected.cause]
 * for decision logic and a pre-rendered [detail] (both sides' values) for logs
 * and debugging. Learner-facing wording lives in [message], never in the
 * comparison.
 */
sealed interface GrammarPackManifestMatch {
    data object Match : GrammarPackManifestMatch

    data class Warning(
        val reasons: List<GrammarPackMetadataMismatch>,
        val detail: String,
    ) : GrammarPackManifestMatch

    data class Rejected(
        val cause: GrammarPackRejection,
        val detail: String,
    ) : GrammarPackManifestMatch
}

/**
 * The learner-facing text for this outcome (used by the preview in
 * T14.5/T14.6). Pure formatting: it decides nothing, so translating or
 * rewording it can never change how an import behaves.
 *
 * A [GrammarPackManifestMatch.Warning] renders one line per reason, in the order
 * the reasons are listed.
 */
fun GrammarPackManifestMatch.message(): String = when (this) {
    GrammarPackManifestMatch.Match -> "Grammar Pack 与本机歌曲和歌词一致。"
    is GrammarPackManifestMatch.Warning -> detail
    is GrammarPackManifestMatch.Rejected -> cause.message()
}

/** The shape both sides' `lyricsFingerprint` must have to be comparable at all. */
private val LYRICS_FINGERPRINT_PATTERN = Regex("^[0-9a-f]{64}$")

/**
 * Compares [manifest] with [expected] and decides how the import may use it.
 *
 * The lyrics fingerprint is authoritative: a mismatch is a **package-level
 * rejection** (spec: "Reject a lyrics mismatch at package level"), decided
 * before any line or point is looked at. A track-metadata difference is only a
 * **warning** (spec: "Allow metadata-only differences after an explicit
 * warning"), collected so the preview can show every reason at once.
 *
 * **The fingerprint format is validated first**, before either comparison: a
 * value that is not 64 lowercase hex characters cannot be a fingerprint of
 * anything, so a pack carrying one is malformed rather than stale. Reporting a
 * rewritten hex as "the lyrics changed" would send the learner to re-export a
 * request they do not need to re-export.
 *
 * A pack for another track (`trackExternalUuid` differs) is rejected: it was
 * generated for a different song, so none of its lines can be trusted here even
 * if the lyrics fingerprint coincidentally matched.
 *
 * [GrammarPackExpectation.trackFingerprint] is the source fingerprint (audio
 * URI plus raw lines with timestamps), so re-importing the same text with new
 * timestamps raises [GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS]
 * while the lyrics fingerprint stays identical — which is exactly why that
 * difference is a warning and not a rejection.
 *
 * Fields that do not describe the song or its lyrics — `promptVersion`,
 * `model`, `generatedAt`, `batchIndex`, `batchTotal` — never affect the match,
 * so a newer prompt or a different answering model is not a warning.
 *
 * Pure function: it never reads or writes the database, so a rejection can
 * never leave a half-imported pack behind.
 */
fun matchManifest(
    manifest: GrammarPackManifest,
    expected: GrammarPackExpectation,
): GrammarPackManifestMatch {
    val malformed = buildList {
        if (!LYRICS_FINGERPRINT_PATTERN.matches(manifest.lyricsFingerprint)) {
            add("包=${manifest.lyricsFingerprint}")
        }
        if (!LYRICS_FINGERPRINT_PATTERN.matches(expected.lyricsFingerprint)) {
            add("本机=${expected.lyricsFingerprint}")
        }
    }
    if (malformed.isNotEmpty()) {
        return GrammarPackManifestMatch.Rejected(
            cause = GrammarPackRejection.MALFORMED_FINGERPRINT,
            detail = "${GrammarPackRejection.MALFORMED_FINGERPRINT.message()}" +
                "（${malformed.joinToString("，")}）",
        )
    }

    if (manifest.trackExternalUuid != expected.trackExternalUuid) {
        return GrammarPackManifestMatch.Rejected(
            cause = GrammarPackRejection.TRACK_UUID_MISMATCH,
            detail = "${GrammarPackRejection.TRACK_UUID_MISMATCH.message()}" +
                "（包=${manifest.trackExternalUuid}，本机=${expected.trackExternalUuid}）",
        )
    }

    if (manifest.lyricsFingerprint != expected.lyricsFingerprint) {
        // Package-level rejection: no line is matched, nothing is written.
        return GrammarPackManifestMatch.Rejected(
            cause = GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH,
            detail = "${GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH.message()}" +
                "（包=${manifest.lyricsFingerprint}，本机=${expected.lyricsFingerprint}）",
        )
    }

    // Ticket 13: the package must target the confirmed, still-active lyric
    // version. The fingerprints alone cannot separate two versions with
    // identical originals, so the version checks come after them.
    if (expected.versionUuid.isBlank() || !expected.targetIsActive) {
        return GrammarPackManifestMatch.Rejected(
            cause = GrammarPackRejection.STALE_TARGET,
            detail = "${GrammarPackRejection.STALE_TARGET.message()}" +
                "（目标=${expected.versionUuid.ifBlank { "未确认" }}，" +
                "激活=${if (expected.targetIsActive) "是" else "否"}）",
        )
    }
    val packVersion = manifest.versionUuid
    if (packVersion != null) {
        // v2 pack: its manifest names exactly one version, which must be the
        // confirmed target. A stale answer never silently follows a switch.
        if (packVersion != expected.versionUuid) {
            return GrammarPackManifestMatch.Rejected(
                cause = GrammarPackRejection.VERSION_UUID_MISMATCH,
                detail = "${GrammarPackRejection.VERSION_UUID_MISMATCH.message()}" +
                    "（包=$packVersion，目标=${expected.versionUuid}）",
            )
        }
    } else {
        // Standalone legacy v1 response: no versionUuid to trust, so accept it
        // only when there is one unambiguous matching version and it is the
        // confirmed, active target. Otherwise the learner needs a fresh request.
        val candidates = expected.matchingVersionUuids
        if (candidates != setOf(expected.versionUuid)) {
            return GrammarPackManifestMatch.Rejected(
                cause = GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS,
                detail = "${GrammarPackRejection.LEGACY_VERSION_AMBIGUOUS.message()}" +
                    "（候选=${candidates.sorted().joinToString("、").ifEmpty { "未知" }}，" +
                    "目标=${expected.versionUuid}）",
            )
        }
    }

    val reasons = buildMetadataReasons(manifest, expected)
    return if (reasons.isEmpty()) {
        GrammarPackManifestMatch.Match
    } else {
        GrammarPackManifestMatch.Warning(
            reasons = reasons,
            detail = reasons.joinToString("\n") { reason ->
                // One wording per reason; the two language values are appended
                // only where they exist, because the learner-facing sentence
                // above must stay value-free for a preview row.
                if (reason == GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_DIFFERS) {
                    "${reason.message()}（包=${manifest.primaryLanguage}，" +
                        "本机=${expected.primaryLanguage}）"
                } else {
                    reason.message()
                }
            },
        )
    }
}

/**
 * Metadata differences that are acceptable after a warning. Language is only
 * compared when both sides declare one: a pack without a `primaryLanguage`
 * cannot contradict the library, and a library without one has nothing to
 * contradict — except that a pack silently dropping a known language is worth
 * flagging, because line-level language fallback then differs.
 *
 * The asymmetry is deliberate: the fallback direction is the same as on
 * export, where an untagged line inherits the track language, so a pack
 * declaring a language the library does not know about still resolves the same
 * way. Only one side can be checked against, hence only one direction warns.
 */
private fun buildMetadataReasons(
    manifest: GrammarPackManifest,
    expected: GrammarPackExpectation,
): List<GrammarPackMetadataMismatch> = buildList {
    if (manifest.trackFingerprint != expected.trackFingerprint) {
        add(GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS)
    }
    if (manifest.primaryLanguage != null &&
        expected.primaryLanguage != null &&
        manifest.primaryLanguage != expected.primaryLanguage
    ) {
        add(GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_DIFFERS)
    }
    if (manifest.primaryLanguage == null && expected.primaryLanguage != null) {
        add(GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_UNDECLARED)
    }
}
