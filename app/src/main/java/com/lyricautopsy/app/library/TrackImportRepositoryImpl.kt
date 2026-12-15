package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteConstraintException
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.DEFAULT_LYRIC_VERSION_DISPLAY_NAME
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.trackbundle.TrackBundle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TrackImportRepositoryImpl @Inject constructor(
    private val dataSource: TrackLibraryDataSource,
    private val audioImportEnvironment: AudioImportEnvironment,
    /**
     * Ticket 22 / P20: the waveform revision counter. A relink keeps the same
     * URI and duration often enough that the locator alone cannot tell the new
     * bytes from the old ones, so every successful relink moves this forward.
     */
    private val waveformRevisions: WaveformRevisionStore = InMemoryWaveformRevisionStore(),
) : TrackImportRepository {
    override val library: Flow<List<LibraryTrack>> = dataSource.observeLibrary()
        .map { tracks ->
            tracks.map { track ->
                if (!track.title.isNullOrBlank()) track else {
                    val fileName = track.audioLocator?.let { locator ->
                        try {
                            SongDisplayName.audioFileNameOrNull(audioImportEnvironment.resolveDisplayName(locator))
                        } catch (_: RuntimeException) {
                            null
                        }
                    }
                    track.copy(title = SongDisplayName.titleOrNull(track.title, audioFileName = fileName))
                }
            }
        }
        .flowOn(Dispatchers.IO)

    override suspend fun persist(
        bundle: TrackBundle,
        externalUuid: String?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
        lineLanguages: List<String?>?,
    ): TrackImportResult {
        val suppliedUuid = externalUuid?.trim()?.takeIf { it.isNotEmpty() }
        val stableUuid = suppliedUuid ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val track = TrackEntity(
            externalUuid = stableUuid,
            title = bundle.metadata.title,
            artist = bundle.metadata.artist,
            durationMs = bundle.metadata.durationMs,
            primaryLanguage = primaryLanguage?.trim()?.takeIf { it.isNotEmpty() },
            isMixedLanguage = isMixedLanguage,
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

        val versionUuid = UUID.randomUUID().toString()
        val fileName = bundle.lyrics.fileName?.takeIf { it.isNotBlank() }
        val version = LyricVersionEntity(
            versionUuid = versionUuid,
            trackId = 0L,
            displayName = fileName?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_LYRIC_VERSION_DISPLAY_NAME,
            fileName = fileName,
            primaryLanguage = track.primaryLanguage,
            isMixedLanguage = track.isMixedLanguage,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            separator = null,
            contentFingerprint = null,
            createdAt = now,
        )
        val lyricLines = LyricLineImportMapper.from(
            bundle,
            lineLanguages = lineLanguages,
            versionUuid = versionUuid,
        )
        val outcome = try {
            dataSource.persistIfAbsent(track, mediaSource, lyricLines, version)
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

    /**
     * Saves exactly the immutable reviewed result: TrackBundleFingerprint stays
     * the Song's source fingerprint, the version gets its own fresh UUID, the
     * `lyrics-v1` digest, the exact decoded source and the ordered reviewed
     * lines, all inside the single new-Song transaction.
     */
    override suspend fun persistReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
    ): TrackImportResult {
        val stableUuid = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val primaryLanguage = reviewed.primaryLanguage?.trim()?.takeIf { it.isNotEmpty() }
        val track = TrackEntity(
            externalUuid = stableUuid,
            title = bundle.metadata.title,
            artist = bundle.metadata.artist,
            durationMs = bundle.metadata.durationMs,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = reviewed.isMixedLanguage,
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

        var versionUuid = UUID.randomUUID().toString()
        while (versionUuid == track.externalUuid) {
            versionUuid = UUID.randomUUID().toString()
        }
        val rawFileName = bundle.lyrics.fileName?.takeIf { it.isNotBlank() }
        val version = LyricVersionEntity(
            versionUuid = versionUuid,
            trackId = 0L,
            displayName = rawFileName?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_LYRIC_VERSION_DISPLAY_NAME,
            fileName = rawFileName,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = reviewed.isMixedLanguage,
            splitRule = reviewed.splitRule,
            separator = if (reviewed.splitRule == LYRIC_SPLIT_RULE_CUSTOM) {
                reviewed.separator?.takeIf { it.isNotEmpty() }
            } else {
                null
            },
            contentFingerprint = reviewed.contentFingerprint,
            createdAt = now,
        )
        val lyricLines = LyricLineImportMapper.from(
            reviewed = reviewed,
            durationMs = bundle.durationMs,
            versionUuid = versionUuid,
        )
        val outcome = try {
            dataSource.persistIfAbsentWithSource(
                track = track,
                mediaSource = mediaSource,
                lyricLines = lyricLines,
                version = version,
                sourceText = reviewed.sourceText,
            )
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

    override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> =
        dataSource.observeMediaSource(trackId).map { source -> source?.toSnapshot() }

    override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? {
        val source = dataSource.mediaSourcesForTrack(trackId).firstOrNull() ?: return null
        val (healthState, detail) = source.evaluateHealth()
        val refreshed = source.copy(
            healthState = healthState.storageKey,
            permissionDetail = detail,
        )
        if (refreshed.healthState != source.healthState ||
            refreshed.permissionDetail != source.permissionDetail
        ) {
            dataSource.updateMediaSource(refreshed)
        }
        return refreshed.toSnapshot()
    }

    override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> =
        library.first().mapNotNull { track -> refreshMediaHealth(track.trackId) }

    override suspend fun relinkMedia(
        trackId: Long,
        draft: AudioImportDraft,
    ): TrackRelinkResult {
        val source = dataSource.mediaSourcesForTrack(trackId).firstOrNull()
            ?: return TrackRelinkResult.TrackNotFound
        val permission = draft.permissionState
        val healthState = permission.toHealthState()
        when (permission) {
            AudioUriPermissionState.Persisted -> {
                val relinked = source.copy(
                    locator = draft.uriString,
                    healthState = healthState.storageKey,
                    permissionState = permission.toStorageKey(),
                    permissionDetail = null,
                )
                dataSource.updateMediaSource(relinked)
                // Ticket 22: bumped on every success, including a relink that
                // keeps the same locator and duration.
                waveformRevisions.bump(draft.uriString)
                return TrackRelinkResult.Success(trackId = trackId, healthState = healthState)
            }
            AudioUriPermissionState.NotPersistable -> {
                return TrackRelinkResult.Rejected(
                    trackId = trackId,
                    healthState = healthState,
                    reason = "所选音频无法持久保存读取权限，仅本次会话可读。",
                )
            }
            is AudioUriPermissionState.Error -> {
                return TrackRelinkResult.Rejected(
                    trackId = trackId,
                    healthState = healthState,
                    reason = permission.message.trim().takeIf { it.isNotEmpty() }
                        ?: "读取权限状态异常，请重新选择音频。",
                )
            }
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

    private fun MediaSourceEntity.evaluateHealth(): Pair<MediaHealthState, String?> =
        when (permissionState) {
            "PERSISTED" -> try {
                if (audioImportEnvironment.hasPersistedReadPermission(locator)) {
                    MediaHealthState.HEALTHY to null
                } else {
                    MediaHealthState.STALE_PERMISSION to "保存的读取权限已失效，请重新关联音频。"
                }
            } catch (exception: RuntimeException) {
                MediaHealthState.ERROR to
                    "读取权限检查失败：${exception.message ?: "未知错误"}"
            }
            "NOT_PERSISTABLE" -> MediaHealthState.NOT_PERSISTABLE to permissionDetail
            "ERROR" -> MediaHealthState.ERROR to
                (permissionDetail ?: "本地音频读取权限为错误状态，请重新关联音频。")
            else -> MediaHealthState.ERROR to "未知的读取权限状态：$permissionState"
        }

    private fun MediaSourceEntity.toSnapshot() = MediaHealthSnapshot(
        trackId = trackId,
        mediaSourceId = mediaSourceId,
        locator = locator,
        healthState = healthState.asMediaHealthState(),
        detail = permissionDetail,
    )

    private fun String.asMediaHealthState(): MediaHealthState =
        MediaHealthState.entries.firstOrNull { it.storageKey == this }
            ?: MediaHealthState.ERROR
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
