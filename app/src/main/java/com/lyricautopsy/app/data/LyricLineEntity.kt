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
 *
 * [lineKey] is the **stable identity of a line inside its track**: it is
 * `"<language>|<normalizedText>|<duplicateOrdinal>"` (see
 * [com.lyricautopsy.app.library.LineKey]) and therefore never depends on the
 * auto-increment `id`. The ordinal counts, from 1, the occurrences of the same
 * `(language, normalizedText)` pair inside one track, so two identical lyric
 * lines get `...|1` and `...|2` instead of colliding. Re-parsing the same
 * source, restarting the app or migrating the database therefore reproduces
 * the same key.
 *
 * An empty string only means "not derived yet": it is the value every
 * pre-v11 row carried and what a construction site that does not care about
 * identity leaves behind. The single write seam
 * [com.lyricautopsy.app.data.TrackDao.insertLyricLines] replaces it before the
 * insert, so a persisted row is never empty. The unique index on
 * `(trackId, lineKey)` makes a duplicate key inside one track impossible at
 * the database level.
 */
@Entity(
    tableName = "lyric_lines",
    foreignKeys = [
        ForeignKey(
            entity = LyricVersionEntity::class,
            parentColumns = ["trackId", "versionUuid"],
            childColumns = ["trackId", "versionUuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["versionUuid", "lineKey"],
            name = "index_lyric_lines_versionUuid_lineKey",
            unique = true,
        ),
        Index(
            value = ["trackId", "versionUuid", "lineOrder"],
            name = "index_lyric_lines_trackId_versionUuid_lineOrder",
        ),
    ],
)
data class LyricLineEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val lyricLineId: Long = 0L,
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    /** Owning lyric version; every row belongs to exactly one version of [trackId]. */
    @ColumnInfo(name = "versionUuid")
    val versionUuid: String = "",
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
    @ColumnInfo(name = "lineKey", defaultValue = "")
    val lineKey: String = "",
    /** Optional translated secondary text; excluded from study material. */
    @ColumnInfo(name = "translationText")
    val translationText: String? = null,
    /** One-based source row carrying [translationText], or null when untranslated. */
    @ColumnInfo(name = "translationRow")
    val translationRow: Int? = null,
    /** Ordered JSON array of reliable word-timing spans on the final original. */
    @ColumnInfo(name = "inlineRangesJson")
    val inlineRangesJson: String? = null,
)

/** Flat track-detail projection; no nested relations or recursive object graph. */
data class LyricLineContext(
    val current: LyricLineEntity,
    val previous: LyricLineEntity?,
    val next: LyricLineEntity?,
)
