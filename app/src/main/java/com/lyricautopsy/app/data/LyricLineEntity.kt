package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Source of the normalized end time; never inferred from whether a text was corrected. */
enum class LyricTimingSource(val storageKey: String) {
    RAW("RAW"),
    DERIVED("DERIVED"),
}

/** Explicit timing validity. Invalid rows stay readable for correction/retry flows. */
enum class LyricLineValidityState(val storageKey: String) {
    VALID("VALID"),
    INVALID_TIMING("INVALID_TIMING"),
}

/**
 * One persisted lyric line with independent source and normalized timing layers.
 *
 * `raw*` columns are immutable import values. [startTimeMs], [endTimeMs] and
 * [normalizedText] are the normalized layer consumed by playback/detail. Inline
 * word timing is kept as its own serialized layer so later corrections cannot
 * overwrite the imported values.
 *
 * [language] is this line's actual language and is never derived from the
 * track's primary language, so a mixed-language song can store different tags
 * per line. Occurrence language (T06/T07) is a separate layer that will be
 * stored on the occurrence entity itself, not copied from this column.
 * See [com.lyricautopsy.app.language.LanguageLayers] for the explicit contract.
 */
@Entity(
    tableName = "lyric_lines",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["trackId"], name = "index_lyric_lines_trackId"),
        Index(value = ["lineOrder"], name = "index_lyric_lines_lineOrder"),
    ],
)
data class LyricLineEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val lyricLineId: Long = 0L,
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    @ColumnInfo(name = "lineOrder")
    val lineOrder: Int,
    @ColumnInfo(name = "rawStartTimeMs")
    val rawStartTimeMs: Long,
    @ColumnInfo(name = "rawEndTimeMs")
    val rawEndTimeMs: Long?,
    @ColumnInfo(name = "rawLineNumber")
    val rawLineNumber: Int,
    @ColumnInfo(name = "rawText")
    val rawText: String,
    @ColumnInfo(name = "startTimeMs")
    val startTimeMs: Long,
    @ColumnInfo(name = "endTimeMs")
    val endTimeMs: Long,
    @ColumnInfo(name = "timingSource")
    val timingSource: String,
    @ColumnInfo(name = "normalizedText")
    val normalizedText: String,
    @ColumnInfo(name = "language")
    val language: String?,
    @ColumnInfo(name = "inlineTimingMs")
    val inlineTimingMs: String?,
    @ColumnInfo(name = "validityState")
    val validityState: String,
)

/** Flat track-detail projection; no nested relations or recursive object graph. */
data class LyricLineContext(
    val current: LyricLineEntity,
    val previous: LyricLineEntity?,
    val next: LyricLineEntity?,
)
