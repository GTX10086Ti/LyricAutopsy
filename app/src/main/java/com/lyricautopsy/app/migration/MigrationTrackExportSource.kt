package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationTrackExportDao
import javax.inject.Inject

/**
 * Read-only seam for the migration export. A UI can request a snapshot without
 * putting a database query in a composable, and no implementation may write.
 */
interface MigrationTrackExportSource {
    suspend fun snapshot(): MigrationTrackExportSnapshot
}

/** A Song/version/line set that cannot be exported honestly (missing state, broken ownership). */
class MigrationTrackExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported models.
 *
 * The local `trackId` is used only to attach media sources, versions and lyric
 * lines to their track; every exported association carries stable UUIDs, so a
 * local auto-increment id never becomes an exported identity. Version sources
 * are the exact bounded read of `lyric_version_sources` (missing row = null).
 */
class RoomMigrationTrackExportSource @Inject constructor(
    private val dao: MigrationTrackExportDao,
) : MigrationTrackExportSource {
    override suspend fun snapshot(): MigrationTrackExportSnapshot {
        val raw = dao.snapshot()
        val statesByTrack = raw.trackStates.associateBy { it.trackId }
        val missingState = raw.tracks.firstOrNull { it.trackId !in statesByTrack }
        if (missingState != null) {
            throw MigrationTrackExportRejection(
                "歌曲 ${missingState.externalUuid} 缺少 track_lyric_state 行（当前歌词选择），" +
                    "无法导出完整备份；请修复数据库后重试",
            )
        }
        val mediaByTrack = raw.mediaSources.groupBy { it.trackId }
        val versionsByTrack = raw.versions.groupBy { it.trackId }
        val linesByTrack = raw.lyricLines.groupBy { it.trackId }
        val trackUuidById = raw.tracks.associate { it.trackId to it.externalUuid }

        val exportedTracks = raw.tracks.map { track ->
            val state = statesByTrack.getValue(track.trackId)
            ExportedTrack(
                externalUuid = track.externalUuid,
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                primaryLanguage = track.primaryLanguage,
                isMixedLanguage = track.isMixedLanguage,
                sourceFingerprint = track.sourceFingerprint,
                createdAt = track.createdAt,
                mediaSources = mediaByTrack[track.trackId].orEmpty().map { media ->
                    ExportedMediaSource(
                        sourceKind = media.sourceKind,
                        locator = MigrationTrackExport.exportedLocator(media.locator),
                        healthState = media.healthState,
                        permissionState = media.permissionState,
                        permissionDetail = media.permissionDetail,
                        createdAt = media.createdAt,
                    )
                },
                activeVersionUuid = state.activeVersionUuid,
                showTranslations = state.showTranslations,
            )
        }

        val exportedVersions = raw.tracks.flatMap { track ->
            versionsByTrack[track.trackId].orEmpty()
                .sortedWith(compareBy({ it.createdAt }, { it.versionUuid }))
                .map { version ->
                    ExportedLyricVersion(
                        trackUuid = track.externalUuid,
                        versionUuid = version.versionUuid,
                        displayName = version.displayName,
                        fileName = version.fileName,
                        primaryLanguage = version.primaryLanguage,
                        isMixedLanguage = version.isMixedLanguage,
                        splitRule = version.splitRule,
                        separator = version.separator,
                        contentFingerprint = version.contentFingerprint,
                        createdAt = version.createdAt,
                        sourceText = raw.versionSources[version.versionUuid],
                    )
                }
        }

        val exportedLines = raw.tracks.flatMap { track ->
            linesByTrack[track.trackId].orEmpty()
                .sortedWith(
                    compareBy(
                        { it.versionUuid },
                        { it.lineOrder },
                        { it.lineKey },
                    ),
                )
                .map { line ->
                    ExportedLyricLine(
                        trackUuid = trackUuidById.getValue(line.trackId),
                        lineKey = line.lineKey,
                        language = line.language,
                        lineOrder = line.lineOrder,
                        rawText = line.rawText,
                        rawStartTimeMs = line.rawStartTimeMs,
                        rawEndTimeMs = line.rawEndTimeMs,
                        rawLineNumber = line.rawLineNumber,
                        normalizedText = line.normalizedText,
                        startTimeMs = line.startTimeMs,
                        endTimeMs = line.endTimeMs,
                        timingSource = line.timingSource,
                        validityState = line.validityState,
                        inlineTimingMs = line.inlineTimingMs,
                        versionUuid = line.versionUuid,
                        translationText = line.translationText,
                        translationRow = line.translationRow,
                        inlineRangesJson = line.inlineRangesJson,
                    )
                }
        }

        val snapshot = MigrationTrackExportSnapshot(
            tracks = exportedTracks,
            lyricLines = exportedLines,
            lyricVersions = exportedVersions,
        )
        MigrationTrackExport.rejectionReason(snapshot)
            ?.let { throw MigrationTrackExportRejection(it) }
        return snapshot
    }
}
