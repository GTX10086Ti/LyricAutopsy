package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.lyricautopsy.app.pronunciation.ManagedPronunciationPack
import com.lyricautopsy.app.pronunciation.PersonalPronunciationRow
import com.lyricautopsy.app.pronunciation.PronunciationCandidateRow

/**
 * Ticket 12: read/write gateway for installed pronunciation packs and their
 * recordings. Writes touch only `pronunciation_packs` and
 * `pronunciation_recordings`; the repository wraps them in one transaction.
 */
@Dao
interface PronunciationPackDao {
    @Query(
        "SELECT * FROM pronunciation_packs " +
            "WHERE language = :language AND packageId = :packageId LIMIT 1",
    )
    suspend fun findStandardPack(language: String, packageId: String): PronunciationPackEntity?

    @Query(
        "SELECT * FROM pronunciation_recordings WHERE packUuid = :packUuid " +
            "ORDER BY sourceOrder ASC, recordingUuid ASC",
    )
    suspend fun recordingsForPack(packUuid: String): List<PronunciationRecordingEntity>

    /**
     * Ticket 14: installed simple collections of one language. They have no
     * authoritative package ID, so a repeat import compares their full
     * inventory instead of a manifest identity.
     */
    @Query(
        "SELECT * FROM pronunciation_packs WHERE language = :language AND packageId IS NULL " +
            "ORDER BY priority ASC, packUuid ASC",
    )
    suspend fun simplePacks(language: String): List<PronunciationPackEntity>

    @Query("SELECT COALESCE(MAX(priority), -1) FROM pronunciation_packs WHERE language = :language")
    suspend fun maxPriority(language: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPack(pack: PronunciationPackEntity)

    @Update
    suspend fun updatePack(pack: PronunciationPackEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRecordings(recordings: List<PronunciationRecordingEntity>)

    @Update
    suspend fun updateRecording(recording: PronunciationRecordingEntity)

    @Query("DELETE FROM pronunciation_recordings WHERE recordingUuid = :recordingUuid")
    suspend fun deleteRecording(recordingUuid: String): Int

    @Query("DELETE FROM pronunciation_recordings WHERE packUuid = :packUuid")
    suspend fun deleteRecordingsForPack(packUuid: String): Int

    @Query("SELECT generation FROM pronunciation_packs WHERE generation IS NOT NULL")
    suspend fun activeGenerations(): List<String>

    @Query("SELECT relativePath FROM pronunciation_recordings WHERE relativePath IS NOT NULL")
    suspend fun referencedPaths(): List<String>

    /**
     * Ticket 13: the last applied dictionary edition of one standard release
     * and the dictionary revision the merge produced. Text and audio are
     * tracked independently.
     */
    @Query(
        "SELECT * FROM dictionary_package_receipts " +
            "WHERE language = :language AND packageId = :packageId LIMIT 1",
    )
    suspend fun findDictionaryReceipt(
        language: String,
        packageId: String,
    ): DictionaryPackageReceiptEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDictionaryReceipt(receipt: DictionaryPackageReceiptEntity)

    /**
     * Ticket 16: every installed pack of one language with its derived recording
     * count and byte total, in the learner's priority order. Absent packs (NULL
     * generation) carry no storage and are not managed here.
     */
    @Query(
        """
        SELECT p.packUuid AS packUuid, p.displayName AS displayName, p.packageId AS packageId,
               p.enabled AS enabled, p.priority AS priority, p.generation AS generation,
               COUNT(r.recordingUuid) AS recordingCount,
               COALESCE(SUM(r.byteSize), 0) AS totalBytes
        FROM pronunciation_packs AS p
        LEFT JOIN pronunciation_recordings AS r ON r.packUuid = p.packUuid
        WHERE p.language = :language AND p.generation IS NOT NULL
        GROUP BY p.packUuid
        ORDER BY p.priority ASC, p.packUuid ASC
        """,
    )
    suspend fun installedPacks(language: String): List<ManagedPronunciationPack>

    @Query("SELECT * FROM pronunciation_packs WHERE language = :language ORDER BY priority ASC, packUuid ASC")
    suspend fun packsForLanguage(language: String): List<PronunciationPackEntity>

    @Query("SELECT * FROM pronunciation_packs WHERE packUuid = :packUuid LIMIT 1")
    suspend fun findPack(packUuid: String): PronunciationPackEntity?

    @Query("DELETE FROM pronunciation_packs WHERE packUuid IN (:packUuids)")
    suspend fun deletePacks(packUuids: List<String>): Int

    @Query("SELECT COUNT(*) FROM pronunciation_recordings WHERE packUuid IN (:packUuids)")
    suspend fun countRecordingsForPacks(packUuids: List<String>): Int

    /**
     * Ticket 16: personal recordings attached to a target of one language. They
     * are never pack-owned and survive any pack or dictionary removal.
     */
    @Query(
        """
        SELECT COUNT(DISTINCT r.recordingUuid)
        FROM pronunciation_recordings AS r
        INNER JOIN pronunciation_links AS l ON l.recordingUuid = r.recordingUuid
        INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
        WHERE r.packUuid IS NULL AND t.language = :language
        """,
    )
    suspend fun personalRecordingsForLanguage(language: String): Int

    @Query(
        "SELECT * FROM dictionary_package_receipts WHERE language = :language ORDER BY packageId ASC",
    )
    suspend fun dictionaryReceipts(language: String): List<DictionaryPackageReceiptEntity>

    @Query("DELETE FROM dictionary_package_receipts WHERE language = :language")
    suspend fun deleteDictionaryReceipts(language: String): Int

    /**
     * Ticket 16: candidate evidence for one language and normalized headword.
     * Disabled packs, absent packs and missing files are returned with their
     * state so [com.lyricautopsy.app.pronunciation.eligiblePackCandidates] can
     * exclude them without a second query; the star is reported, not rewritten.
     */
    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.packUuid AS packUuid, p.language AS language,
               p.enabled AS enabled, p.generation AS generation, p.priority AS priority,
               r.sourceOrder AS sourceOrder, r.label AS label, r.normalizedForm AS normalizedForm,
               r.readingKey AS readingKey, r.relativePath AS relativePath, r.durationMs AS durationMs,
               EXISTS(
                   SELECT 1 FROM pronunciation_links AS l
                   WHERE l.recordingUuid = r.recordingUuid AND l.preferred = 1
               ) AS preferred
        FROM pronunciation_recordings AS r
        INNER JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
        WHERE p.language = :language AND r.normalizedForm = :normalizedForm
        """,
    )
    suspend fun candidateRows(
        language: String,
        normalizedForm: String,
    ): List<PronunciationCandidateRow>

    /**
     * Ticket 17: the personal recordings explicitly attached to one lexeme's
     * pronunciation target, in the learner's order. Pack-owned rows are excluded
     * here because they are matched by reading instead of by owner.
     */
    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.label AS label,
               l.customLabel AS customLabel, r.readingKey AS readingKey,
               r.relativePath AS relativePath, l.sortOrder AS sortOrder,
               COALESCE(l.preferred, 0) AS preferred
        FROM pronunciation_links AS l
        INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
        INNER JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
        WHERE t.lexemeId = :lexemeId AND r.packUuid IS NULL
        ORDER BY l.sortOrder ASC, r.recordingUuid ASC
        """,
    )
    suspend fun personalAttachments(lexemeId: Long): List<PersonalPronunciationRow>
}
