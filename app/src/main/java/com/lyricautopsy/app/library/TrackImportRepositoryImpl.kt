package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteConstraintException
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.DEFAULT_LYRIC_VERSION_DISPLAY_NAME
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.ImportCandidateSnapshotChangedException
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
import kotlinx.coroutines.withContext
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
    private val lyricVersions: LyricVersionManagementSource? = null,
) : TrackImportRepository {
    override suspend fun decideReviewed(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
        request: ReviewedImportRequest?,
        choice: ReviewedImportChoice?,
        targetTrackId: Long?,
    ): ReviewedImportOutcome {
        val stableUuid = request?.externalUuid ?: UUID.randomUUID().toString()
        var currentRequest = request?.copy(externalUuid = stableUuid)
        var currentChoice = choice
        val retries = request?.retryCount ?: 0
        repeat(3 - retries.coerceAtMost(2)) { attempt ->
            try {
                val outcome = decideReviewedAttempt(
                    bundle, reviewed, currentRequest, currentChoice, targetTrackId, stableUuid,
                )
                if (outcome is ReviewedImportOutcome.NeedsDecision) return outcome
                return outcome
            } catch (_: ImportCandidateSnapshotChangedException) {
                if (retries + attempt >= 2) return ReviewedImportOutcome.Rejected("歌曲库正在变化，请重新核对后再试")
                currentRequest = ReviewedImportRequest(
                    token = currentRequest?.token ?: UUID.randomUUID().toString(),
                    externalUuid = stableUuid,
                    sourceFingerprint = bundle.sourceFingerprint,
                    expectedCandidates = dataSource.importCandidateSnapshots(),
                    candidates = emptyList(), evidenceUncertain = true,
                    selectedAudio = null, retryCount = retries + attempt + 1,
                )
                currentChoice = null // stale approvals never survive a changed candidate set
            }
        }
        return ReviewedImportOutcome.Rejected("歌曲库正在变化，请重新核对后再试")
    }

    private suspend fun decideReviewedAttempt(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
        request: ReviewedImportRequest?,
        choice: ReviewedImportChoice?,
        targetTrackId: Long?,
        stableUuid: String,
    ): ReviewedImportOutcome {
        if (choice == ReviewedImportChoice.CANCEL) return ReviewedImportOutcome.Cancelled
        val snapshots = request?.expectedCandidates ?: dataSource.importCandidateSnapshots()
        // Revalidate evidence outside Room; a transaction below guards this exact snapshot.
        if (request != null && dataSource.importCandidateSnapshots() != request.expectedCandidates) {
            throw ImportCandidateSnapshotChangedException()
        }
        val selectedAudio = withContext(Dispatchers.IO) {
            readAudioEvidence(bundle.mediaLocator.uriString)
        }
        if (request?.selectedAudio != null && selectedAudio != request.selectedAudio) {
            return ReviewedImportOutcome.NeedsDecision(request.copy(
                candidates = emptyList(), selectedAudio = selectedAudio,
                evidenceUncertain = true,
            ))
        }
        val tracks = library.first().associateBy { it.trackId }
        var uncertain = false
        var verifiedDistinctFingerprint = false
        val candidates = mutableListOf<ReviewedImportCandidate>()
        for (snapshot in snapshots) {
            val track = tracks[snapshot.trackId] ?: continue
            val existingDuration = track.durationMs
            val incomingDuration = bundle.durationMs
            val sameSourceFingerprint = snapshot.sourceFingerprint == bundle.sourceFingerprint
            val plausible = when {
                sameSourceFingerprint -> true
                selectedAudio?.byteSize != null && snapshot.byteSize != null -> selectedAudio.byteSize == snapshot.byteSize
                selectedAudio == null && snapshot.byteSize != null -> existingDuration != null && incomingDuration != null &&
                    kotlin.math.abs(existingDuration - incomingDuration) < 2_000
                else -> true // unknown size is evidence to stream, never a mismatch
            }
            if (!plausible) continue
            val candidateBytes = snapshot.locator?.let { locator -> withContext(Dispatchers.IO) { readAudioEvidence(locator) } }
            if (candidateBytes == null || selectedAudio == null) {
                uncertain = true
                candidates += ReviewedImportCandidate(track.trackId, track.externalUuid, track.title, false)
            } else if (snapshot.audioSha256 != null && snapshot.audioSha256 != candidateBytes.sha256) {
                // Stored evidence became stale (including same-locator mutation).
                if (sameSourceFingerprint && candidateBytes.sha256 != selectedAudio.sha256) {
                    verifiedDistinctFingerprint = true
                }
                uncertain = true
                candidates += ReviewedImportCandidate(track.trackId, track.externalUuid, track.title, false)
            } else if (candidateBytes.sha256 == selectedAudio.sha256) {
                val exact = lyricVersions?.verifiedVersionMatch(track.trackId, reviewed) is LyricVersionAddOutcome.ReuseOffered
                candidates += ReviewedImportCandidate(track.trackId, track.externalUuid, track.title, exact)
            } else if (sameSourceFingerprint) {
                verifiedDistinctFingerprint = true
            }
        }
        if ((choice == null && (candidates.isNotEmpty() || uncertain)) ||
            (uncertain && choice != ReviewedImportChoice.SAVE_INDEPENDENT && targetTrackId == null)
        ) {
            return ReviewedImportOutcome.NeedsDecision(request?.copy(
                candidates = candidates, evidenceUncertain = uncertain, selectedAudio = selectedAudio,
            ) ?: ReviewedImportRequest(UUID.randomUUID().toString(), stableUuid,
                bundle.sourceFingerprint, snapshots, candidates, uncertain, selectedAudio))
        }
        if (choice == ReviewedImportChoice.OPEN_EXISTING) {
            val match = candidates.firstOrNull { targetTrackId == null || it.trackId == targetTrackId }
                ?: return ReviewedImportOutcome.Rejected("未找到可打开的匹配歌曲")
            return ReviewedImportOutcome.Opened(match.trackId, match.externalUuid)
        }
        if (choice == ReviewedImportChoice.ADD_VERSION) {
            val target = candidates.firstOrNull { it.trackId == targetTrackId }
                ?: return ReviewedImportOutcome.Rejected("请选择要添加歌词版本的歌曲")
            val active = tracks[target.trackId]?.activeVersionUuid
                ?: return ReviewedImportOutcome.Rejected("歌曲版本状态已变化，请重试")
            return when (val added = lyricVersions?.addVersionGuarded(target.trackId, active, reviewed, snapshots)
                ?: return ReviewedImportOutcome.Rejected("歌词版本管理不可用")) {
                is LyricVersionAddOutcome.Added -> ReviewedImportOutcome.Saved(target.trackId, target.externalUuid)
                is LyricVersionAddOutcome.ReuseOffered -> ReviewedImportOutcome.Rejected("相同歌词版本已存在")
                is LyricVersionAddOutcome.Rejected -> ReviewedImportOutcome.Rejected(added.message)
            }
        }
        val saved = persistReviewedWithIdentity(
            bundle, reviewed, stableUuid, bundle.sourceFingerprint, snapshots, selectedAudio,
            approvedCollision = verifiedDistinctFingerprint ||
                (choice == ReviewedImportChoice.SAVE_INDEPENDENT &&
                    snapshots.any { it.sourceFingerprint == bundle.sourceFingerprint }),
        )
        if (saved is TrackImportResult.Duplicate) throw ImportCandidateSnapshotChangedException()
        return when (saved) {
            is TrackImportResult.Saved -> ReviewedImportOutcome.Saved(saved.trackId, saved.externalUuid)
            is TrackImportResult.Duplicate -> ReviewedImportOutcome.Rejected("歌曲来源指纹发生冲突，请重试")
        }
    }

    private fun independentFingerprint(original: String, uuid: String): String {
        fun quote(value: String): String = buildString {
            append('"')
            value.forEach { ch ->
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000c' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
                }
            }
            append('"')
        }
        val json = "[\"track-independent-v2\",${quote(original)},${quote(uuid)}]"
        return java.security.MessageDigest.getInstance("SHA-256")
            .digest(json.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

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
        val audioEvidence = readAudioEvidence(bundle.mediaLocator.uriString)
        val mediaSource = MediaSourceEntity(
            trackId = 0L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = bundle.mediaLocator.uriString,
            healthState = permission.toHealthState().storageKey,
            permissionState = permission.toStorageKey(),
            permissionDetail = (permission as? AudioUriPermissionState.Error)?.message,
            createdAt = now,
            byteSize = audioEvidence?.byteSize,
            audioSha256 = audioEvidence?.sha256,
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
        val snapshot = dataSource.importCandidateSnapshots()
        val audio = withContext(Dispatchers.IO) { readAudioEvidence(bundle.mediaLocator.uriString) }
        return persistReviewedWithIdentity(
            bundle, reviewed, UUID.randomUUID().toString(), bundle.sourceFingerprint,
            snapshot, audio, approvedCollision = false,
        )
    }

    private suspend fun persistReviewedWithIdentity(
        bundle: TrackBundle,
        reviewed: ReviewedLyrics,
        stableUuid: String,
        sourceFingerprint: String,
        candidateSnapshot: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>,
        selectedAudio: AudioContentDigest?,
        approvedCollision: Boolean,
    ): TrackImportResult {
        val now = System.currentTimeMillis()
        val primaryLanguage = reviewed.primaryLanguage?.trim()?.takeIf { it.isNotEmpty() }
        val track = TrackEntity(
            externalUuid = stableUuid,
            title = bundle.metadata.title,
            artist = bundle.metadata.artist,
            durationMs = bundle.metadata.durationMs,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = reviewed.isMixedLanguage,
            sourceFingerprint = if (approvedCollision) independentFingerprint(bundle.sourceFingerprint, stableUuid) else sourceFingerprint,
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
            byteSize = selectedAudio?.byteSize,
            audioSha256 = selectedAudio?.sha256,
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
            dataSource.persistIfAbsentWithSourceGuarded(
                track = track,
                mediaSource = mediaSource,
                lyricLines = lyricLines,
                version = version,
                sourceText = reviewed.sourceText,
                expectedCandidates = candidateSnapshot,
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
        // Probe real access outside any Room transaction, then write back only
        // for this exact media row, locator and recording revision.
        val decision = source.toMediaHealthDecision(audioImportEnvironment)
        val nextHealth = decision.healthState.storageKey
        val nextDetail = decision.detail
        if (nextHealth == source.healthState && nextDetail == source.permissionDetail) {
            return source.toSnapshot()
        }
        val updated = dataSource.updateMediaHealthIfCurrent(
            mediaSourceId = source.mediaSourceId,
            trackId = source.trackId,
            locator = source.locator,
            recordingRevision = source.recordingRevision,
            healthState = nextHealth,
            permissionDetail = nextDetail,
        )
        // A newer binding owns this Song now; discard the stale probe result.
        if (updated != 1) return null
        return source.copy(
            healthState = nextHealth,
            permissionDetail = nextDetail,
        ).toSnapshot()
    }

    override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> =
        library.first().mapNotNull { track -> refreshMediaHealth(track.trackId) }

    override suspend fun relinkMedia(
        trackId: Long,
        draft: AudioImportDraft,
    ): TrackRelinkResult {
        val preview = previewRelink(trackId, draft) ?: return TrackRelinkResult.TrackNotFound
        return confirmRelink(preview, draft)
    }

    override suspend fun previewRelink(trackId: Long, draft: AudioImportDraft): TrackRelinkPreview? {
        val song = library.first().firstOrNull { it.trackId == trackId } ?: return null
        val primary = dataSource.mediaSourcesForTrack(trackId).firstOrNull()
        val lines = dataSource.lyricRelinkRanges(trackId)
        val clips = dataSource.clipRelinkRanges(trackId)
        val oldDuration = song.durationMs
        val grouped = lines.groupBy { it.versionUuid.orEmpty() }.mapValues { (_, values) -> values.map { RelinkTimeRange(it.startMs, it.endMs) } }
        return TrackRelinkPreview(trackId, primary, oldDuration, draft.durationMs, draft.uriString,
            calculateRelinkImpact(oldDuration, draft.durationMs, grouped, clips.map { RelinkTimeRange(it.startMs, it.endMs) }))
    }

    override suspend fun confirmRelink(preview: TrackRelinkPreview, draft: AudioImportDraft): TrackRelinkResult {
        require(preview.proposedLocator == draft.uriString && preview.proposedDurationMs == draft.durationMs) { "Relink candidate changed after preview" }
        val trackId = preview.trackId
        val source = preview.expectedPrimary
        val permission = draft.permissionState
        val healthState = permission.toHealthState()
        when (permission) {
            AudioUriPermissionState.Persisted,
            AudioUriPermissionState.NotPersistable,
            -> {
                val evidence = withContext(Dispatchers.IO) { readAudioEvidence(draft.uriString) }
                val relinked = (source ?: com.lyricautopsy.app.data.MediaSourceEntity(
                    trackId = trackId,
                    sourceKind = com.lyricautopsy.app.data.MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = draft.uriString,
                    healthState = healthState.storageKey,
                    permissionState = permission.toStorageKey(),
                    permissionDetail = null,
                    createdAt = System.currentTimeMillis(),
                )).copy(
                    locator = draft.uriString,
                    healthState = healthState.storageKey,
                    permissionState = permission.toStorageKey(),
                    permissionDetail = null,
                    // A newer binding invalidates late probes from the old one.
                    recordingRevision = (source?.recordingRevision ?: 0) + 1,
                    byteSize = evidence?.byteSize,
                    audioSha256 = evidence?.sha256,
                )
                if (!dataSource.relinkPrimaryIfCurrent(trackId, source, relinked, draft.durationMs)) {
                    return TrackRelinkResult.Rejected(trackId, healthState, "录音已发生变化，请重新选择后重试。")
                }
                // Ticket 22: bumped on every success, including a relink that
                // keeps the same locator and duration.
                waveformRevisions.bump(draft.uriString)
                return TrackRelinkResult.Success(trackId = trackId, healthState = healthState)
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

    /** Probe candidate bytes before Room; inaccessible providers simply retain unknown evidence. */
    private fun readAudioEvidence(locator: String): AudioContentDigest? = try {
        audioImportEnvironment.openAudioStream(locator)?.let { stream ->
            digestAudio { stream }
        }
    } catch (_: Exception) {
        null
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
