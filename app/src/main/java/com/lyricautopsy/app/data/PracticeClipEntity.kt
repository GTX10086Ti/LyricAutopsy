package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Where a saved clip came from; stored verbatim so the list can explain it. */
const val PRACTICE_CLIP_SOURCE_SONG = "歌曲精听"
const val PRACTICE_CLIP_SOURCE_REVIEW = "复习语境"
/** Ticket 16: a passage written by one confirmed external-annotation import. */
const val PRACTICE_CLIP_SOURCE_EXTERNAL = "外部标注"

/**
 * One learner-named practice passage (listening-practice Ticket 09).
 *
 * The row keeps its own stable [externalUuid] and creation time, so renaming,
 * refining or re-importing content cannot change which clip it is. It points at
 * the song and the originating lyric line, but also snapshots the line's stable
 * key, order and text and the optional occurrence/text range: the clip stays
 * meaningful if lexeme extraction changes or the lyric line is re-parsed. No
 * audio bytes or file locator live here — the song's media source is the only
 * recording, and a relink does not move these times.
 *
 * [source] records the learning context that saved the clip. [estimated] is the
 * provenance of the selected timing (false for a hand-edited selection, true
 * for an externally estimated one); it is stored, never inferred from a future
 * lexeme extraction.
 */
@Entity(
    tableName = "practice_clips",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LyricLineEntity::class,
            parentColumns = ["id"],
            childColumns = ["lyricLineId"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = OccurrenceEntity::class,
            parentColumns = ["id"],
            childColumns = ["occurrenceId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(
            value = ["externalUuid"],
            name = "index_practice_clips_externalUuid",
            unique = true,
        ),
        Index(
            value = ["trackId", "createdAt"],
            name = "index_practice_clips_trackId_createdAt",
        ),
        Index(
            value = ["trackId", "lyricLineId"],
            name = "index_practice_clips_trackId_lyricLineId",
        ),
        Index(
            value = ["lyricLineId"],
            name = "index_practice_clips_lyricLineId",
        ),
        Index(
            value = ["occurrenceId"],
            name = "index_practice_clips_occurrenceId",
        ),
    ],
)
data class PracticeClipEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    /** Snapshot provenance of the lyric version this clip was created from. */
    @ColumnInfo(name = "sourceVersionUuid")
    val sourceVersionUuid: String? = null,
    @ColumnInfo(name = "lyricLineId")
    val lyricLineId: Long?,
    @ColumnInfo(name = "lineKey")
    val lineKey: String,
    @ColumnInfo(name = "lineOrder")
    val lineOrder: Int,
    @ColumnInfo(name = "contextText")
    val contextText: String,
    @ColumnInfo(name = "occurrenceId")
    val occurrenceId: Long?,
    @ColumnInfo(name = "utf16Start")
    val utf16Start: Int?,
    @ColumnInfo(name = "utf16End")
    val utf16End: Int?,
    @ColumnInfo(name = "selectedText")
    val selectedText: String?,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "startMs")
    val startMs: Long,
    @ColumnInfo(name = "endMs")
    val endMs: Long,
    @ColumnInfo(name = "source")
    val source: String,
    @ColumnInfo(name = "estimated")
    val estimated: Boolean,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
)
