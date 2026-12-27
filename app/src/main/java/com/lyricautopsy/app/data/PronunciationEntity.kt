package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Last applied standard dictionary edition and post-merge revision per
 * `(language, packageId)`. No foreign key to audio or individual senses.
 */
@Entity(tableName = "dictionary_package_receipts", primaryKeys = ["language", "packageId"])
data class DictionaryPackageReceiptEntity(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "packageId") val packageId: String,
    @ColumnInfo(name = "version") val version: String,
    @ColumnInfo(name = "appliedRevision") val appliedRevision: Long,
)

/**
 * One logical pronunciation pack. Standard packs carry a unique
 * `(language, packageId)`; a NULL `generation` means the pack is absent while
 * its enabled state and priority are retained.
 */
@Entity(
    tableName = "pronunciation_packs",
    indices = [
        Index(
            value = ["language", "packageId"],
            name = "index_pronunciation_packs_package",
            unique = true,
        ),
    ],
)
data class PronunciationPackEntity(
    @PrimaryKey @ColumnInfo(name = "packUuid") val packUuid: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "packageId") val packageId: String?,
    @ColumnInfo(name = "version") val version: String?,
    @ColumnInfo(name = "displayName") val displayName: String,
    @ColumnInfo(name = "enabled", defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(name = "priority") val priority: Int,
    @ColumnInfo(name = "generation") val generation: String?,
)

/**
 * One managed recording. A nullable pack FK separates personal files from pack
 * recordings; audio bytes live in private app storage under [relativePath].
 */
@Entity(
    tableName = "pronunciation_recordings",
    foreignKeys = [
        ForeignKey(
            entity = PronunciationPackEntity::class,
            parentColumns = ["packUuid"],
            childColumns = ["packUuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["packUuid", "sourceId"],
            name = "index_pronunciation_recordings_source",
            unique = true,
        ),
        Index(
            value = ["packUuid", "normalizedForm", "readingKey"],
            name = "index_pronunciation_recordings_match",
        ),
        Index(
            value = ["relativePath"],
            name = "index_pronunciation_recordings_path",
            unique = true,
        ),
    ],
)
data class PronunciationRecordingEntity(
    @PrimaryKey @ColumnInfo(name = "recordingUuid") val recordingUuid: String,
    @ColumnInfo(name = "packUuid") val packUuid: String?,
    @ColumnInfo(name = "sourceId") val sourceId: String?,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String?,
    @ColumnInfo(name = "readingKey") val readingKey: String?,
    @ColumnInfo(name = "label") val label: String,
    @ColumnInfo(name = "sourceOrder", defaultValue = "0") val sourceOrder: Int = 0,
    @ColumnInfo(name = "contentSha256") val contentSha256: String,
    @ColumnInfo(name = "byteSize") val byteSize: Long,
    @ColumnInfo(name = "durationMs") val durationMs: Long,
    @ColumnInfo(name = "relativePath") val relativePath: String?,
)

/**
 * Sparse pronunciation annotation for one lexeme or one dictionary head. The
 * writer sets exactly one of [lexemeId] and [dictionarySource].
 */
@Entity(
    tableName = "pronunciation_targets",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["lexemeId"],
            name = "index_pronunciation_targets_lexeme",
            unique = true,
        ),
        Index(
            value = ["language", "normalizedForm", "dictionarySource"],
            name = "index_pronunciation_targets_dictionary",
            unique = true,
        ),
        Index(
            value = ["flagged", "language", "normalizedForm"],
            name = "index_pronunciation_targets_flagged",
        ),
    ],
)
data class PronunciationTargetEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0L,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long?,
    @ColumnInfo(name = "dictionarySource") val dictionarySource: String?,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "flagged", defaultValue = "0") val flagged: Boolean = false,
    @ColumnInfo(name = "readingNote") val readingNote: String?,
)

/**
 * Personal attachment, explicit confirmation or starred automatic match.
 * [preferred] stores 1 for the sole preferred link and NULL otherwise; 0 is
 * never valid.
 */
@Entity(
    tableName = "pronunciation_links",
    primaryKeys = ["targetId", "recordingUuid"],
    foreignKeys = [
        ForeignKey(
            entity = PronunciationTargetEntity::class,
            parentColumns = ["id"],
            childColumns = ["targetId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PronunciationRecordingEntity::class,
            parentColumns = ["recordingUuid"],
            childColumns = ["recordingUuid"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["targetId", "preferred"],
            name = "index_pronunciation_links_preferred",
            unique = true,
        ),
        Index(
            value = ["recordingUuid"],
            name = "index_pronunciation_links_recording",
        ),
    ],
)
data class PronunciationLinkEntity(
    @ColumnInfo(name = "targetId") val targetId: Long,
    @ColumnInfo(name = "recordingUuid") val recordingUuid: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "customLabel") val customLabel: String?,
    @ColumnInfo(name = "sortOrder", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "preferred") val preferred: Int?,
)

/**
 * Saved pronunciation request with its literal selection and optional source
 * snapshot. Removing a song never drops the request; [lexemeId] becomes null.
 */
@Entity(
    tableName = "pending_pronunciations",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(
            value = ["lexemeId"],
            name = "index_pending_pronunciations_lexeme",
        ),
    ],
)
data class PendingPronunciationEntity(
    @PrimaryKey @ColumnInfo(name = "requestUuid") val requestUuid: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "selectedText") val selectedText: String,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long?,
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String?,
    @ColumnInfo(name = "versionUuid") val versionUuid: String?,
    @ColumnInfo(name = "lineKey") val lineKey: String?,
    @ColumnInfo(name = "contextText") val contextText: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)
