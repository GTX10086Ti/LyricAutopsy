package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Label written on the deterministic version synthesized for an upgraded legacy Song. */
const val LEGACY_LYRIC_VERSION_DISPLAY_NAME = "原有歌词"

/** Split rule marker for upgraded data only; it claims no complete source. */
const val LEGACY_LYRIC_SPLIT_RULE = "LEGACY"

/** First import rule: keep each timed original intact. */
const val LYRIC_SPLIT_RULE_NONE = "NONE"

/** Split inline translations at the first valid tab boundary. */
const val LYRIC_SPLIT_RULE_TAB = "TAB"

/** Split inline translations at the first run of two or more ASCII spaces. */
const val LYRIC_SPLIT_RULE_SPACES = "SPACES"

/** Split inline translations at the first valid literal separator. */
const val LYRIC_SPLIT_RULE_CUSTOM = "CUSTOM"

/** Split at a single ASCII space only when Latin and Han meet uniquely. */
const val LYRIC_SPLIT_RULE_SPACE_BOUNDARY = "SPACE_BOUNDARY"

/** Pair the first two text rows at the same effective start in source order. */
const val LYRIC_SPLIT_RULE_SAME_TIME = "SAME_TIME"

/** Pair one untimed text row immediately after a timed original source row. */
const val LYRIC_SPLIT_RULE_UNTIMED_NEXT = "UNTIMED_NEXT"

/** Localized fallback when an import has no usable filename. */
const val DEFAULT_LYRIC_VERSION_DISPLAY_NAME = "未命名歌词"

/**
 * One lyric document belonging to a Song.
 *
 * [versionUuid] is the globally unique identity of the version; local row ids
 * are never portable. A newly imported version always gets a fresh UUID, while
 * an upgraded legacy Song deterministically reuses its `tracks.externalUuid`
 * with [LEGACY_LYRIC_SPLIT_RULE] and [LEGACY_LYRIC_VERSION_DISPLAY_NAME].
 *
 * The `(trackId, versionUuid)` unique index is the parent key of the composite
 * ownership foreign keys from lyric lines and the Song's active state.
 */
@Entity(
    tableName = "lyric_versions",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["trackId", "versionUuid"],
            name = "index_lyric_versions_trackId_versionUuid",
            unique = true,
        ),
        Index(
            value = ["trackId", "createdAt"],
            name = "index_lyric_versions_trackId_createdAt",
        ),
        Index(
            value = ["trackId", "contentFingerprint"],
            name = "index_lyric_versions_trackId_contentFingerprint",
        ),
    ],
)
data class LyricVersionEntity(
    @PrimaryKey
    @ColumnInfo(name = "versionUuid")
    val versionUuid: String,
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    @ColumnInfo(name = "displayName")
    val displayName: String,
    @ColumnInfo(name = "fileName")
    val fileName: String?,
    @ColumnInfo(name = "primaryLanguage")
    val primaryLanguage: String?,
    @ColumnInfo(name = "isMixedLanguage", defaultValue = "0")
    val isMixedLanguage: Boolean,
    @ColumnInfo(name = "splitRule")
    val splitRule: String,
    @ColumnInfo(name = "separator")
    val separator: String?,
    @ColumnInfo(name = "contentFingerprint")
    val contentFingerprint: String?,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
)

/** Exact decoded LRC text for one version, kept out of list queries. */
@Entity(
    tableName = "lyric_version_sources",
    foreignKeys = [
        ForeignKey(
            entity = LyricVersionEntity::class,
            parentColumns = ["versionUuid"],
            childColumns = ["versionUuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class LyricVersionSourceEntity(
    @PrimaryKey
    @ColumnInfo(name = "versionUuid")
    val versionUuid: String,
    @ColumnInfo(name = "sourceText")
    val sourceText: String,
)

/**
 * The one active version of a Song plus its Song-wide translation visibility.
 *
 * `trackId` is the primary key, so a Song can never own two state rows. The
 * composite foreign key proves the selected version belongs to this Song; its
 * NO ACTION delete action rejects deleting the active version.
 */
@Entity(
    tableName = "track_lyric_state",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = LyricVersionEntity::class,
            parentColumns = ["trackId", "versionUuid"],
            childColumns = ["trackId", "activeVersionUuid"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [
        Index(
            value = ["trackId", "activeVersionUuid"],
            name = "index_track_lyric_state_trackId_activeVersionUuid",
        ),
    ],
)
data class TrackLyricStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "trackId")
    val trackId: Long,
    @ColumnInfo(name = "activeVersionUuid")
    val activeVersionUuid: String,
    @ColumnInfo(name = "showTranslations", defaultValue = "1")
    val showTranslations: Boolean = true,
)

/** Deterministic LEGACY version for an already-persisted legacy Song row. */
fun legacyLyricVersion(track: TrackEntity, trackId: Long): LyricVersionEntity =
    LyricVersionEntity(
        versionUuid = track.externalUuid,
        trackId = trackId,
        displayName = LEGACY_LYRIC_VERSION_DISPLAY_NAME,
        fileName = null,
        primaryLanguage = track.primaryLanguage,
        isMixedLanguage = track.isMixedLanguage,
        splitRule = LEGACY_LYRIC_SPLIT_RULE,
        separator = null,
        contentFingerprint = null,
        createdAt = track.createdAt,
    )
