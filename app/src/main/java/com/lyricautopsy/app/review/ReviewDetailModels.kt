package com.lyricautopsy.app.review

import androidx.room.ColumnInfo
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.MediaAccess
import com.lyricautopsy.app.library.evaluateMediaHealth
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.resolveLexemeField
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/**
 * One flat occurrence row for the global review detail, joined with its track.
 *
 * Unlike the single-song projection this one is deliberately **cross-song**:
 * one Lexeme can have occurrences in several tracks, and the review detail must
 * show every context of the selected language. The stable ordering is decided
 * by [orderReviewContexts], never by the database's auto-increment id alone.
 *
 * The two meaning fields stay separate: [baseMeaning] is the dictionary gloss
 * of the head form while [contextualMeaning] is only a real per-line sense when
 * [provenance] is `GENERATED` (T06 copies the base gloss onto occurrences and
 * labels it `DICTIONARY`).
 */
data class ReviewLexemeContext(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "language") val languageTag: String,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "partOfSpeech") val partOfSpeech: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "baseMeaning") val baseMeaning: String?,
    @ColumnInfo(name = "meaningSource") val meaningSource: String?,
    @ColumnInfo(name = "contextualMeaning") val contextualMeaning: String?,
    @ColumnInfo(name = "provenance") val provenance: String?,
    @ColumnInfo(name = "lineText") val lineText: String = "",
    @ColumnInfo(name = "lineStartMs") val lineStartMs: Long = 0L,
    @ColumnInfo(name = "lineEndMs") val lineEndMs: Long = 0L,
    /**
     * Ticket 29: the original lyric's raw evidence travels with the review
     * context so a revealed answer recovers the same timed words as song detail
     * without a second query. Blank/default values keep legacy strings editable.
     */
    @ColumnInfo(name = "lineRawText") val lineRawText: String? = null,
    @ColumnInfo(name = "lineRawStartMs") val lineRawStartMs: Long? = null,
    @ColumnInfo(name = "lineRawEndMs") val lineRawEndMs: Long? = null,
    @ColumnInfo(name = "lineInlineTimingMs") val lineInlineTimingMs: String? = null,
    @ColumnInfo(name = "lineTimingSource") val lineTimingSource: String? = null,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "trackTitle") val trackTitle: String?,
    /**
     * Ticket 11: the version this active context came from. Active-only reads
     * filter by the Song's state before ordering/counting; the tag lets
     * consumers reject a mixed transition. Blank for legacy fake rows.
     */
    @ColumnInfo(name = "versionUuid") val versionUuid: String = "",
    /** Ticket 14: stable key of the live line, used by version-safe clip checks. */
    @ColumnInfo(name = "lineKey") val lineKey: String = "",
)

/**
 * Language partition + stable cross-song order for the detail's context list.
 *
 * The SQL query already filters and orders, but keeping the same rule here as a
 * pure function makes the review contract testable without Room and protects
 * the UI against a re-emitted list that briefly contains another language.
 */
fun orderReviewContexts(
    rows: List<ReviewLexemeContext>,
    languageTag: String,
): List<ReviewLexemeContext> = rows
    .filter { it.languageTag == languageTag }
    .sortedWith(
        compareBy<ReviewLexemeContext> { it.trackId }
            .thenBy { it.lineOrder }
            .thenBy { it.utf16Start }
            .thenBy { it.occurrenceId },
    )

/** A genuine per-line sense; a `DICTIONARY` occurrence value is the base gloss. */
fun ReviewLexemeContext.contextualSense(): String? =
    contextualMeaning
        ?.takeIf { provenance == LexemeProvenance.GENERATED.storageKey }
        ?.takeIf { it.isNotBlank() }

/** Dictionary gloss from the head form, or T06's explicitly labelled copy. */
fun ReviewLexemeContext.dictionaryGloss(): String? =
    baseMeaning?.takeIf { it.isNotBlank() }
        ?: contextualMeaning?.takeIf {
            provenance == LexemeProvenance.DICTIONARY.storageKey && it.isNotBlank()
        }

/** The answer's explicit "Surface ... → Lexeme ..." line. */
fun surfaceToLexemeLabel(context: ReviewLexemeContext): String =
    "Surface：${context.surface} → 词条（Lexeme）：${context.normalizedForm}"

/**
 * The same mapping line when the selected language has no occurrence left.
 *
 * The surface side is unknown, not invented, so it is drawn as an explicit dash
 * while the lexeme side keeps the word the judgement was made against. This is
 * what makes the mapping survive an empty context list: the answer loses its
 * contexts, never its identity.
 */
fun surfaceFallbackLabel(headForm: String): String =
    "Surface：— → 词条（Lexeme）：$headForm"

/** IPA for English, kana reading for Japanese; an explicit dash when neither. */
fun reviewPronunciationLabel(context: ReviewLexemeContext): String {
    val reading = context.reading?.takeIf { it.isNotBlank() }
    if (reading != null) return "读音（假名）：$reading"
    val ipa = context.ipa?.takeIf { it.isNotBlank() }
    return if (ipa != null) "IPA：$ipa" else "发音：—"
}

/**
 * Ticket 10 · 06: effective pronunciation with field provenance. A correction
 * or imported fallback is appended with its source beside the value; a missing
 * value is explicit. Order: correction → built-in → imported → missing.
 */
fun resolvedPronunciationLabel(
    language: String,
    builtInIpa: String?,
    builtInReading: String?,
    override: String?,
    imported: ImportedLexemeFields? = null,
    learnerCreated: Boolean = false,
): String {
    val japanese = language == "ja"
    val savedOrigin = if (learnerCreated) FieldOrigin.LEARNER_CREATED else FieldOrigin.BUILT_IN
    val fallback = if (learnerCreated) null else imported
    val resolved = if (japanese) {
        resolveLexemeField(
            correction = override,
            builtIn = builtInReading,
            imported = fallback?.reading,
            savedOrigin = savedOrigin,
        )
    } else {
        resolveLexemeField(
            correction = override,
            builtIn = builtInIpa,
            imported = fallback?.ipa,
            savedOrigin = savedOrigin,
        )
    }
    val prefix = if (japanese) "读音（假名）：" else "IPA："
    return when (resolved.origin) {
        FieldOrigin.MISSING -> "暂无读音"
        FieldOrigin.USER_CORRECTION ->
            "$prefix${resolved.value} · ${resolved.origin.label}"
        FieldOrigin.IMPORTED ->
            "$prefix${resolved.value} · ${resolved.origin.label}"
        else -> "$prefix${resolved.value}"
    }
}

/** Explicit playback state: a missing URI or a broken source is never silent. */
sealed interface ReviewTrackAudio {
    /** [durationMs] is the chosen recording's own length, never a parked song's. */
    data class Available(
        val uri: String,
        val durationMs: Long? = null,
        /** Non-null for readable temporary access; playback stays available. */
        val warning: String? = null,
    ) : ReviewTrackAudio

    data class Unavailable(val reason: String) : ReviewTrackAudio
}

/** Uses the one shared media-health decision; only a usable locator may play. */
fun reviewTrackAudio(source: MediaSourceEntity?): ReviewTrackAudio {
    if (source == null) return ReviewTrackAudio.Unavailable("未关联音频")
    val uri = source.locator.takeIf { it.isNotBlank() }
        ?: return ReviewTrackAudio.Unavailable("音频地址缺失")
    val decision = evaluateMediaHealth(
        locator = source.locator,
        healthState = source.healthState,
        permissionState = source.permissionState,
        permissionDetail = source.permissionDetail,
    )
    return when (decision.access) {
        MediaAccess.PLAYABLE -> ReviewTrackAudio.Available(uri)
        MediaAccess.TEMPORARY -> ReviewTrackAudio.Available(
            uri = uri,
            warning = decision.warning,
        )
        MediaAccess.UNAVAILABLE -> ReviewTrackAudio.Unavailable(decision.unavailableReason)
    }
}

/**
 * One Flow of audio states for every track named by the context list.
 *
 * The composable only collects this Flow; it never queries Room while
 * recomposing, and a context list that gains a song re-subscribes automatically.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun observeReviewTrackAudio(
    contexts: Flow<List<ReviewLexemeContext>>,
    mediaSources: TrackMediaSourceDataSource?,
    /** Ticket 32: persisted library durations, keyed by the context's trackId. */
    trackDurations: Flow<Map<Long, Long>> = flowOf(emptyMap()),
): Flow<Map<Long, ReviewTrackAudio>> = contexts.flatMapLatest { rows ->
    val trackIds = rows.map { it.trackId }.distinct().sorted()
    when {
        trackIds.isEmpty() -> flowOf(emptyMap())
        mediaSources == null -> flowOf(
            trackIds.associateWith { ReviewTrackAudio.Unavailable("音频数据层不可用") },
        )
        else -> combine(
            combine(trackIds.map(mediaSources::observeMediaSource)) { sources -> sources },
            trackDurations,
        ) { sources, durations ->
            trackIds.zip(sources).associate { (trackId, source) ->
                val audio = reviewTrackAudio(source)
                trackId to when (audio) {
                    is ReviewTrackAudio.Available -> audio.copy(
                        durationMs = durations[trackId]?.takeIf { it > 0L },
                    )
                    else -> audio
                }
            }
        }
    }
}

/**
 * The learner's layer for one detail card, with tags and the meaning override.
 *
 * Kept here with the rest of the data assembly so the composable only collects
 * Flows: a missing repository is an explicit `null` emission, not a crash and
 * not an empty-looking card the user would have to guess about.
 */
fun observeReviewUserContent(
    repository: UserContentRepository?,
    lexemeId: Long,
): Flow<LexemeUserContent?> {
    if (repository == null) return flowOf(null)
    return combine(
        repository.observeContent(lexemeId),
        repository.observeTags(lexemeId),
        repository.observeOverride(lexemeId, UserOverrideField.MEANING),
        repository.observeOverride(lexemeId, UserOverrideField.IPA),
        repository.observeOverride(lexemeId, UserOverrideField.READING),
    ) { content, tags, meaning, ipa, reading ->
        (content ?: LexemeUserContent(lexemeId)).copy(
            tags = tags.sorted(),
            meaningOverride = meaning,
            ipaOverride = ipa,
            readingOverride = reading,
        )
    }
}
