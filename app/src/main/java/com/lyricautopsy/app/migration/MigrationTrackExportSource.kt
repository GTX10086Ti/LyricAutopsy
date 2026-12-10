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

/**
 * Aggregates one transactional Room snapshot into the exported models.
 *
 * The local `trackId` is used only to attach media sources and lyric lines to
 * their track; every exported association carries [ExportedTrack.externalUuid]
 * instead, so a local auto-increment id never becomes an exported identity.
 */
class RoomMigrationTrackExportSource @Inject constructor(
    private val dao: MigrationTrackExportDao,
) : MigrationTrackExportSource {
    override suspend fun snapshot(): MigrationTrackExportSnapshot {
        val raw = dao.snapshot()
        val mediaByTrack = raw.mediaSources.groupBy { it.trackId }
        val linesByTrack = raw.lyricLines.groupBy { it.trackId }
        return MigrationTrackExportSnapshot(
            tracks = raw.tracks.map { track ->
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
                )
            },
            lyricLines = raw.tracks.flatMap { track ->
                linesByTrack[track.trackId].orEmpty().map { line ->
                    ExportedLyricLine(
                        trackUuid = track.externalUuid,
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
                    )
                }
            },
        )
    }
}
