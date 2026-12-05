package com.lyricautopsy.app.data

import androidx.room.Entity

/**
 * Generic key/value storage for schema and contract versions.
 * This is infrastructure only; lyric, lexeme and review tables remain undefined
 * until their owning tickets establish stable contracts.
 */
@Entity(tableName = "schema_metadata", primaryKeys = ["key"])
data class SchemaMetadataEntity(
    val key: String,
    val value: String,
)
