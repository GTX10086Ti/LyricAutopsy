package com.lyricautopsy.app.library

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.PracticeClipEntity

/**
 * Ticket 14: production apply guard for confirmed external annotation clips.
 *
 * The captured target (Song owner, active version, recording revision and
 * previewed original lines) is revalidated against live Room state inside the
 * same transaction as the batch write. The live recording duration is read in
 * the same transaction for interval bounds. When any check fails, nothing is
 * written: a stale preview from a switched version, a replaced/deleted line,
 * a shortened recording or a relinked recording never lands on the new
 * version. The write itself still
 * uses [com.lyricautopsy.app.data.PracticeClipDao.insertAll], so a failure
 * midway through the batch rolls back every clip.
 */
class RoomExternalAnnotationApplyGuard(
    private val database: LyricAutopsyDatabase,
) : ExternalAnnotationApplyGuard {
    override suspend fun apply(
        clips: List<PracticeClipEntity>,
        target: ExternalAnnotationTarget,
        snapshotLines: List<LyricLineEntity>,
    ): ExternalAnnotationApplyResult {
        if (clips.isEmpty()) return ExternalAnnotationApplyResult.Applied
        return database.withTransaction {
            if (database.lyricVersionDao().versionFor(target.trackId, target.versionUuid) == null) {
                return@withTransaction ExternalAnnotationApplyResult.Rejected(
                    "歌曲或目标歌词版本已不存在，预览已失效。",
                )
            }
            val active = database.lexemeDao().isVersionActive(target.trackId, target.versionUuid)
            val liveLines = database.lexemeDao()
                .lyricLinesForVersion(target.trackId, target.versionUuid)
            val liveRevision = database.trackDao()
                .mediaSourcesForTrack(target.trackId)
                .firstOrNull()
                ?.recordingRevision
            // Ticket 14: interval bounds use the live recording duration read
            // in this same transaction; the captured duration is only a
            // fallback while storage has no positive duration yet.
            val liveDurationMs = database.trackDao().trackDurationMsFor(target.trackId)
            val liveDurationTarget = target.copy(
                durationMs = liveDurationMs?.takeIf { it > 0L } ?: target.durationMs,
            )
            val reason = verifyExternalAnnotationTarget(
                target = target,
                snapshotLines = snapshotLines,
                liveLines = liveLines,
                activeVersionUuid = if (active) target.versionUuid else null,
                liveRecordingRevision = liveRevision,
            ) ?: validateExternalAnnotationClipsAgainstSnapshot(
                clips = clips,
                target = liveDurationTarget,
                snapshotLines = snapshotLines,
            )
            if (reason != null) {
                ExternalAnnotationApplyResult.Rejected(reason)
            } else {
                database.practiceClipDao().insertAll(clips)
                ExternalAnnotationApplyResult.Applied
            }
        }
    }
}
