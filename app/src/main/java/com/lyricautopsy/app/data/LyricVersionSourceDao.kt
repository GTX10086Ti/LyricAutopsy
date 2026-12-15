package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/** Load/store seam for exact decoded LRC text, kept separate from version lists. */
@Dao
interface LyricVersionSourceDao {
    /** No row means the full source is unavailable (distinct from an empty file). */
    @Query("SELECT sourceText FROM lyric_version_sources WHERE versionUuid = :versionUuid LIMIT 1")
    suspend fun sourceFor(versionUuid: String): String?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(source: LyricVersionSourceEntity)

    @Query(
        "UPDATE lyric_version_sources SET sourceText = :sourceText WHERE versionUuid = :versionUuid",
    )
    suspend fun update(versionUuid: String, sourceText: String): Int

    /** Saves one version's exact source; missing parent version fails via FK. */
    @Transaction
    suspend fun saveSource(versionUuid: String, sourceText: String) {
        require(versionUuid.isNotBlank()) { "Version UUID must not be blank" }
        if (update(versionUuid, sourceText) == 0) {
            insert(LyricVersionSourceEntity(versionUuid = versionUuid, sourceText = sourceText))
        }
    }
}
