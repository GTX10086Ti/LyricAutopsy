package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Ticket 08: read/write seam over `vocabulary_groups` and
 * `vocabulary_memberships` only.
 *
 * Inserting a group uses `INSERT OR IGNORE` so an existing definition
 * (display name and selected flag) is preserved. Inserting memberships uses
 * `IGNORE`, making repeated imports idempotent. Clearing a group deletes only
 * that group's membership rows and keeps its definition. No dictionary
 * entries, senses, lexemes, occurrences, learning records or personal tags are
 * referenced here.
 */
@Dao
interface VocabularyMembershipDao {
    @Query(
        "SELECT * FROM vocabulary_groups " +
            "WHERE language = :language AND groupKey = :groupKey LIMIT 1",
    )
    suspend fun group(language: String, groupKey: String): VocabularyGroupEntity?

    @Query(
        "SELECT normalizedForm FROM vocabulary_memberships " +
            "WHERE language = :language AND groupKey = :groupKey",
    )
    suspend fun membershipForms(language: String, groupKey: String): List<String>

    @Query(
        "INSERT OR IGNORE INTO vocabulary_groups (language, groupKey, displayName, selected) " +
            "VALUES (:language, :groupKey, :displayName, 0)",
    )
    suspend fun insertGroupIfAbsent(language: String, groupKey: String, displayName: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMemberships(memberships: List<VocabularyMembershipEntity>)

    @Query(
        "DELETE FROM vocabulary_memberships " +
            "WHERE language = :language AND groupKey = :groupKey",
    )
    suspend fun deleteMembershipsForGroup(language: String, groupKey: String): Int

    @Query(
        "SELECT COUNT(*) FROM vocabulary_memberships " +
            "WHERE language = :language AND groupKey = :groupKey",
    )
    suspend fun membershipCount(language: String, groupKey: String): Int
}
