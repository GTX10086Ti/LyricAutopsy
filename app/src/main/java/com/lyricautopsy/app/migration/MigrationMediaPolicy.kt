package com.lyricautopsy.app.migration

/**
 * Whether the package carries playable audio or only references/metadata.
 *
 * [storageKey] is the on-disk value; it is stable and must not be renamed
 * casually, because an older package has to keep importing after a refactor.
 */
enum class MigrationMediaPolicy(val storageKey: String) {
    METADATA_ONLY("METADATA_ONLY"),
    WITH_AUDIO("WITH_AUDIO"),
    ;

    companion object {
        /** Returns null for an unknown key so the codec can reject it with a clear reason. */
        fun fromStorageKey(key: String): MigrationMediaPolicy? =
            values().firstOrNull { it.storageKey == key }
    }
}
