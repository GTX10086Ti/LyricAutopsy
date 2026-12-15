package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Source kinds understood by the first local-only release. */
enum class MediaSourceKind(val storageKey: String) {
    LOCAL_FILE("LOCAL_FILE"),
}

/** Explicit health states; PENDING is reserved for later repair/relink flows. */
enum class MediaHealthState(val storageKey: String) {
    HEALTHY("HEALTHY"),
    NOT_PERSISTABLE("NOT_PERSISTABLE"),
    STALE_PERMISSION("STALE_PERMISSION"),
    ERROR("ERROR"),
    PENDING("PENDING"),
}

/**
 * A local media locator belonging to one track. Keeping the foreign key indexed
 * allows one track to gain additional sources later without changing identity.
 */
@Entity(
    tableName = "media_sources",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["trackId"], name = "index_media_sources_trackId"),
        Index(value = ["byteSize"], name = "index_media_sources_byteSize"),
        Index(value = ["audioSha256"], name = "index_media_sources_audioSha256"),
    ],
)
data class MediaSourceEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val mediaSourceId: Long = 0L,
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    @ColumnInfo(name = "sourceKind")
    val sourceKind: String,
    val locator: String,
    @ColumnInfo(name = "healthState")
    val healthState: String,
    @ColumnInfo(name = "permissionState")
    val permissionState: String,
    @ColumnInfo(name = "permissionDetail")
    val permissionDetail: String?,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
    /** Optional byte evidence of the selected recording; never fabricated. */
    @ColumnInfo(name = "byteSize")
    val byteSize: Long? = null,
    /** Optional lowercase SHA-256 of the audio bytes; nonunique evidence. */
    @ColumnInfo(name = "audioSha256")
    val audioSha256: String? = null,
    /** Recording revision bumped by relinks; version changes never touch it. */
    @ColumnInfo(name = "recordingRevision", defaultValue = "0")
    val recordingRevision: Int = 0,
)
