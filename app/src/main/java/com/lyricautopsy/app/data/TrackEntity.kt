package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A locally imported song.
 *
 * [trackId] is only for local joins; [externalUuid] is the stable identity used
 * by export, migration and future merging. A null [primaryLanguage] is an
 * explicit UNKNOWN/PENDING state until the user confirms a language.
 *
 * [primaryLanguage] is the song-level language only. Per-line language lives on
 * [LyricLineEntity.language], and occurrence language will live on the future
 * occurrence entity; the three layers are independent and must not be copies.
 * See [com.lyricautopsy.app.language.LanguageLayers] for the explicit contract.
 */
@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["externalUuid"], name = "index_tracks_external_uuid", unique = true),
        Index(value = ["sourceFingerprint"], name = "index_tracks_source_fingerprint", unique = true),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val trackId: Long = 0L,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    val title: String?,
    val artist: String?,
    val durationMs: Long?,
    @ColumnInfo(name = "primaryLanguage")
    val primaryLanguage: String?,
    @ColumnInfo(name = "isMixedLanguage", defaultValue = "0")
    val isMixedLanguage: Boolean = false,
    @ColumnInfo(name = "sourceFingerprint")
    val sourceFingerprint: String,
    @ColumnInfo(name = "createdAt")
    val createdAt: Long,
)
