package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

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
}
