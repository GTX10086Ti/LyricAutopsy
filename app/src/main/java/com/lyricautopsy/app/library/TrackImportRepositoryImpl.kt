package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteConstraintException
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.trackbundle.TrackBundle
import kotlinx.coroutines.flow.Flow
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackImportRepositoryImpl @Inject constructor(
    private val dataSource: TrackLibraryDataSource,
) : TrackImportRepository {
    override val library: Flow<List<LibraryTrack>> = dataSource.observeLibrary()

    override suspend fun persist(
        bundle: TrackBundle,
        externalUuid: String?,
    ): TrackImportResult {
        val suppliedUuid = externalUuid?.trim()?.takeIf { it.isNotEmpty() }
        val stableUuid = suppliedUuid ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val track = TrackEntity(
            externalUuid = stableUuid,
            title = bundle.metadata.title,
            artist = bundle.metadata.artist,
            durationMs = bundle.metadata.durationMs,
            primaryLanguage = null,
            sourceFingerprint = bundle.sourceFingerprint,
            createdAt = now,
        )
        val permission = bundle.mediaLocator.permissionState
        val mediaSource = MediaSourceEntity(
            trackId = 0L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = bundle.mediaLocator.uriString,
            healthState = permission.toHealthState().storageKey,
            permissionState = permission.toStorageKey(),
            permissionDetail = (permission as? AudioUriPermissionState.Error)?.message,
            createdAt = now,
        )

        val lyricLines = LyricLineImportMapper.from(bundle)
        val outcome = try {
            dataSource.persistIfAbsent(track, mediaSource, lyricLines)
        } catch (constraint: SQLiteConstraintException) {
            duplicateAfterConstraint(track) ?: throw constraint
        }
        return when (outcome) {
            is TrackPersistOutcome.Saved -> TrackImportResult.Saved(
                trackId = outcome.trackId,
                externalUuid = outcome.externalUuid,
            )
            is TrackPersistOutcome.Duplicate -> TrackImportResult.Duplicate(
                trackId = outcome.trackId,
                externalUuid = outcome.externalUuid,
                reason = outcome.reason.toDuplicateReason(),
            )
        }
    }

    /** Last-resort lookup after a unique-index race; keeps UI free of DB errors. */
    private suspend fun duplicateAfterConstraint(track: TrackEntity): TrackPersistOutcome.Duplicate? {
        // Preserve external UUID priority over the content fingerprint.
        dataSource.findByExternalUuid(track.externalUuid)?.let { existing ->
            return TrackPersistOutcome.Duplicate(
                trackId = existing.trackId,
                externalUuid = existing.externalUuid,
                reason = TrackPersistDuplicateReason.EXTERNAL_UUID,
            )
        }
        dataSource.findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
            return TrackPersistOutcome.Duplicate(
                trackId = existing.trackId,
                externalUuid = existing.externalUuid,
                reason = TrackPersistDuplicateReason.SOURCE_FINGERPRINT,
            )
        }
        return null
    }
}

private fun TrackPersistDuplicateReason.toDuplicateReason() = when (this) {
    TrackPersistDuplicateReason.EXTERNAL_UUID -> DuplicateReason.EXTERNAL_UUID
    TrackPersistDuplicateReason.SOURCE_FINGERPRINT -> DuplicateReason.SOURCE_FINGERPRINT
}

private fun AudioUriPermissionState.toHealthState(): MediaHealthState = when (this) {
    AudioUriPermissionState.Persisted -> MediaHealthState.HEALTHY
    AudioUriPermissionState.NotPersistable -> MediaHealthState.NOT_PERSISTABLE
    is AudioUriPermissionState.Error -> MediaHealthState.ERROR
}

private fun AudioUriPermissionState.toStorageKey(): String = when (this) {
    AudioUriPermissionState.Persisted -> "PERSISTED"
    AudioUriPermissionState.NotPersistable -> "NOT_PERSISTABLE"
    is AudioUriPermissionState.Error -> "ERROR"
}
