package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.trackbundle.TrackBundle
import kotlinx.coroutines.flow.Flow

enum class DuplicateReason {
    EXTERNAL_UUID,
    SOURCE_FINGERPRINT,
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

/** Persistence boundary for importing a Track Bundle into the local library. */
interface TrackImportRepository {
    val library: Flow<List<LibraryTrack>>

    /**
     * Persists one track plus its media source. [externalUuid] is optional for
     * normal SAF imports and is supplied when re-importing stable exported data.
     */
    suspend fun persist(
        bundle: TrackBundle,
        externalUuid: String? = null,
    ): TrackImportResult
}
