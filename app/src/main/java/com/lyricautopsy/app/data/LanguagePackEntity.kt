package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** Explicit installation state; MISSING must stay visible instead of being hidden. */
enum class LanguagePackInstallationState(val storageKey: String) {
    INSTALLED("INSTALLED"),
    MISSING("MISSING"),
    ;

    companion object {
        fun fromStorageKey(value: String?): LanguagePackInstallationState? =
            entries.firstOrNull { it.storageKey == value?.trim() }
    }
}

/**
 * Metadata descriptor for one language's dictionary assets.
 *
 * Dictionary assets are physically separate per language. The first release does
 * not ship real assets, so seeded rows start as MISSING; version, size and
 * license are placeholder constants (see [LanguagePackCatalog]) until real
 * assets are published. No asset bytes live in this table.
 */
@Entity(tableName = "language_packs")
data class LanguagePackEntity(
    @PrimaryKey
    @ColumnInfo(name = "language")
    val language: String,
    @ColumnInfo(name = "version")
    val version: String,
    @ColumnInfo(name = "sizeBytes")
    val sizeBytes: Long,
    @ColumnInfo(name = "license")
    val license: String,
    @ColumnInfo(name = "installationState")
    val installationState: String,
    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long,
) {
    val installation: LanguagePackInstallationState?
        get() = LanguagePackInstallationState.fromStorageKey(installationState)

    val isInstalled: Boolean get() = installation == LanguagePackInstallationState.INSTALLED
}
