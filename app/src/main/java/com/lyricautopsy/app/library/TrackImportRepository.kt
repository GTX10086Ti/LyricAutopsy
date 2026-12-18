package com.lyricautopsy.app.library

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.trackbundle.TrackBundle
import kotlinx.coroutines.flow.Flow

enum class DuplicateReason {
    EXTERNAL_UUID,
    SOURCE_FINGERPRINT,
}

/** Visible duplicate-detection basis; the fingerprint already covers media URI + lyrics. */
fun DuplicateReason.displayLabel(): String = when (this) {
    DuplicateReason.EXTERNAL_UUID -> "外部 UUID 相同"
    DuplicateReason.SOURCE_FINGERPRINT -> "来源指纹相同（媒体 URI + 歌词）"
}

sealed interface TrackImportResult {
    data class Saved(
        val trackId: Long,
        val externalUuid: String,
    ) : TrackImportResult

    data class Duplicate(
        val trackId: Long,
        val externalUuid: String,
        val reason: DuplicateReason,
    ) : TrackImportResult
}

enum class ReviewedImportChoice { OPEN_EXISTING, ADD_VERSION, SAVE_INDEPENDENT, CANCEL }
data class ReviewedImportCandidate(val trackId: Long, val externalUuid: String, val title: String?, val exactLyrics: Boolean)
data class ReviewedImportRequest(
    val token: String,
    val externalUuid: String,
    val sourceFingerprint: String,
    val expectedCandidates: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>,
    val candidates: List<ReviewedImportCandidate>,
    val evidenceUncertain: Boolean,
    val selectedAudio: AudioContentDigest? = null,
    val retryCount: Int = 0,
)
sealed interface ReviewedImportOutcome {
    data class NeedsDecision(val request: ReviewedImportRequest) : ReviewedImportOutcome
    data class Opened(val trackId: Long, val externalUuid: String) : ReviewedImportOutcome
    data class Saved(val trackId: Long, val externalUuid: String) : ReviewedImportOutcome
    data object Cancelled : ReviewedImportOutcome
    data class Rejected(val message: String) : ReviewedImportOutcome
}

data class MediaHealthSnapshot(
    val trackId: Long,
    val mediaSourceId: Long?,
    val locator: String?,
    val healthState: MediaHealthState,
    val detail: String?,
)

data class TrackRelinkPreview(
    val trackId: Long,
    val expectedPrimary: com.lyricautopsy.app.data.MediaSourceEntity?,
    val oldDurationMs: Long?,
    val proposedDurationMs: Long?,
    val proposedLocator: String,
    val impact: RelinkImpact,
)

sealed interface TrackRelinkResult {
    data class Success(
        val trackId: Long,
        val healthState: MediaHealthState,
    ) : TrackRelinkResult

    data class Rejected(
        val trackId: Long,
        val healthState: MediaHealthState,
        val reason: String,
    ) : TrackRelinkResult

    data object TrackNotFound : TrackRelinkResult
}

/** Persistence boundary for importing a Track Bundle into the local library. */
interface TrackImportRepository {
    val library: Flow<List<LibraryTrack>>

    /**
     * Persists one track plus its media source. [externalUuid] is optional for
     * normal SAF imports and is supplied when re-importing stable exported data.
     *
     * Language parameters are optional so existing callers keep the previous
     * UNKNOWN behavior. [primaryLanguage] is the user-confirmed song language
     * ("en"/"ja"); [isMixedLanguage] marks a mixed-language song;
     * [lineLanguages] is the per-line language list, which stays independent of
     * [primaryLanguage] and may contain nulls for undecidable lines.
     */
    suspend fun persist(
        bundle: TrackBundle,
        externalUuid: String? = null,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
        lineLanguages: List<String?>? = null,
    ): TrackImportResult

    /**
     * Saves one immutable [ReviewedLyrics] result as the Song's first version:
     * Song, recording, fresh non-LEGACY version with the `lyrics-v1` digest,
     * exact source, ordered lines and one active state row are written in one
     * transaction. The default delegates to [persist] for test doubles.
     */
    suspend fun persistReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
    ): TrackImportResult = persist(
        bundle = bundle,
        primaryLanguage = reviewed.primaryLanguage,
        isMixedLanguage = reviewed.isMixedLanguage,
        lineLanguages = reviewed.lineLanguages,
    )

    suspend fun decideReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
        request: ReviewedImportRequest? = null,
        choice: ReviewedImportChoice? = null,
        targetTrackId: Long? = null,
    ): ReviewedImportOutcome = ReviewedImportOutcome.Rejected("重复检查暂不可用")

    fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?>

    /** Rechecks persisted URI grants and writes the resulting health state. */
    suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot?

    suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot>

    /**
     * Replaces only the MediaSource locator/permission fields. Track identity,
     * fingerprints, metadata and lyric lines are intentionally out of scope.
     */
    suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft): TrackRelinkResult
    suspend fun previewRelink(trackId: Long, draft: AudioImportDraft): TrackRelinkPreview? = null
    suspend fun confirmRelink(preview: TrackRelinkPreview, draft: AudioImportDraft): TrackRelinkResult =
        relinkMedia(preview.trackId, draft)
}
