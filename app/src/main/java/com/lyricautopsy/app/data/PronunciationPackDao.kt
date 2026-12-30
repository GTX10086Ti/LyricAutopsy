package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.pronunciation.FlaggedPronunciationEntry
import com.lyricautopsy.app.pronunciation.ManagedPronunciationPack
import com.lyricautopsy.app.pronunciation.PersonalPronunciationDetailRow
import com.lyricautopsy.app.pronunciation.PersonalPronunciationRow
import com.lyricautopsy.app.pronunciation.PronunciationCandidateRow
import com.lyricautopsy.app.pronunciation.ShareablePersonalRecordingRow
import kotlinx.coroutines.flow.Flow

/** Lightweight flag/note row for per-owner Flow observation. */
data class PronunciationFlagRow(
    val flagged: Boolean,
    val readingNote: String?,
)

/** Annotated target row joined with its owner's portable external UUID for backup export. */
data class PronunciationTargetExportRow(
    val lexemeId: Long?,
    val dictionarySource: String?,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val flagged: Boolean,
    val readingNote: String?,
    val lexemeExternalUuid: String?,
)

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

    @Query("SELECT id FROM pronunciation_targets WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun targetIdForLexeme(lexemeId: Long): Long?

    @Query("SELECT COUNT(*) FROM pronunciation_targets")
    suspend fun targetCount(): Int

    @Query(
        "SELECT id FROM pronunciation_targets WHERE language = :language " +
            "AND normalizedForm = :normalizedForm AND dictionarySource = :dictionarySource LIMIT 1",
    )
    suspend fun targetIdForDictionary(
        language: String,
        normalizedForm: String,
        dictionarySource: String,
    ): Long?

    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.label AS label,
               l.customLabel AS customLabel, r.readingKey AS readingKey,
               r.relativePath AS relativePath, l.sortOrder AS sortOrder,
               COALESCE(l.preferred, 0) AS preferred
        FROM pronunciation_links AS l
        INNER JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
        WHERE l.targetId = :targetId AND r.packUuid IS NULL
        ORDER BY l.sortOrder ASC, r.recordingUuid ASC
        """,
    )
    suspend fun personalAttachmentsForTarget(targetId: Long): List<PersonalPronunciationRow>

    @Query("SELECT COUNT(*) FROM pronunciation_links WHERE recordingUuid = :recordingUuid")
    suspend fun countLinksForRecording(recordingUuid: String): Int

    @Query(
        "UPDATE pronunciation_links SET customLabel = :customLabel " +
            "WHERE targetId = :targetId AND recordingUuid = :recordingUuid",
    )
    suspend fun updateLinkCustomLabel(
        targetId: Long,
        recordingUuid: String,
        customLabel: String?,
    )

    @Query(
        "UPDATE pronunciation_links SET sortOrder = :sortOrder " +
            "WHERE targetId = :targetId AND recordingUuid = :recordingUuid",
    )
    suspend fun updateLinkSortOrder(targetId: Long, recordingUuid: String, sortOrder: Int)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTarget(target: PronunciationTargetEntity): Long

    @Query(
        "SELECT * FROM pronunciation_links WHERE targetId = :targetId " +
            "AND recordingUuid = :recordingUuid LIMIT 1",
    )
    suspend fun linkForTarget(
        targetId: Long,
        recordingUuid: String,
    ): PronunciationLinkEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLink(link: PronunciationLinkEntity)

    @Query(
        "UPDATE pronunciation_links SET preferred = NULL " +
            "WHERE targetId = :targetId AND preferred = 1",
    )
    suspend fun clearAllPreferred(targetId: Long)

    @Query(
        "UPDATE pronunciation_links SET preferred = 1 " +
            "WHERE targetId = :targetId AND recordingUuid = :recordingUuid",
    )
    suspend fun setPreferredOnLink(targetId: Long, recordingUuid: String)

    @Query(
        "UPDATE pronunciation_links SET preferred = NULL " +
            "WHERE targetId = :targetId AND recordingUuid = :recordingUuid",
    )
    suspend fun clearPreferredOnLink(targetId: Long, recordingUuid: String)

    @Query(
        "DELETE FROM pronunciation_links WHERE targetId = :targetId " +
            "AND recordingUuid = :recordingUuid",
    )
    suspend fun deleteLink(targetId: Long, recordingUuid: String)

    /** Ticket 19: drop prior pack stars before assigning a new AUTO_STAR. */
    @Query("DELETE FROM pronunciation_links WHERE targetId = :targetId AND kind = 'AUTO_STAR'")
    suspend fun deleteAutoStarLinks(targetId: Long)

    @Query(
        "SELECT COUNT(*) FROM pronunciation_links WHERE targetId = :targetId " +
            "AND kind = 'AUTO_STAR' AND preferred IS NULL",
    )
    suspend fun countOrphanAutoStars(targetId: Long): Int

    @Query("SELECT * FROM pronunciation_recordings WHERE recordingUuid = :recordingUuid LIMIT 1")
    suspend fun recordingByUuid(recordingUuid: String): PronunciationRecordingEntity?

    /**
     * Ticket 19: pack candidates for one lexeme card. [preferred] is scoped to
     * this lexeme's target so same-headword peers cannot leak stars.
     */
    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.packUuid AS packUuid, p.language AS language,
               p.enabled AS enabled, p.generation AS generation, p.priority AS priority,
               r.sourceOrder AS sourceOrder, r.label AS label, r.normalizedForm AS normalizedForm,
               r.readingKey AS readingKey, r.relativePath AS relativePath, r.durationMs AS durationMs,
               EXISTS(
                   SELECT 1 FROM pronunciation_links AS l
                   INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
                   WHERE l.recordingUuid = r.recordingUuid
                     AND l.preferred = 1
                     AND (
                         (:targetId IS NOT NULL AND l.targetId = :targetId)
                         OR (:targetId IS NULL AND :lexemeId != 0 AND t.lexemeId = :lexemeId)
                     )
               ) AS preferred
        FROM pronunciation_recordings AS r
        INNER JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
        WHERE p.language = :language AND r.normalizedForm = :normalizedForm
        """,
    )
    suspend fun candidateRowsForLexeme(
        language: String,
        normalizedForm: String,
        lexemeId: Long,
        targetId: Long? = null,
    ): List<PronunciationCandidateRow>

    /**
     * Ticket 23: pack recordings explicitly confirmed for one target. They are
     * eligible only for that target and only while their pack stays available.
     */
    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.packUuid AS packUuid, p.language AS language,
               p.enabled AS enabled, p.generation AS generation, p.priority AS priority,
               r.sourceOrder AS sourceOrder, r.label AS label, r.normalizedForm AS normalizedForm,
               r.readingKey AS readingKey, r.relativePath AS relativePath, r.durationMs AS durationMs,
               COALESCE(l.preferred, 0) AS preferred
        FROM pronunciation_links AS l
        INNER JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
        INNER JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
        WHERE l.targetId = :targetId AND l.kind = 'CONFIRMED' AND r.packUuid IS NOT NULL
        """,
    )
    suspend fun confirmedPackRowsForTarget(targetId: Long): List<PronunciationCandidateRow>

    @Query(
        "SELECT recordingUuid FROM pronunciation_links " +
            "WHERE targetId = :targetId AND kind = 'CONFIRMED'",
    )
    suspend fun confirmedRecordingUuidsForTarget(targetId: Long): List<String>

    @Query(
        "SELECT * FROM pronunciation_links WHERE targetId = :targetId " +
            "AND preferred = 1 LIMIT 1",
    )
    suspend fun preferredLinkForTarget(targetId: Long): PronunciationLinkEntity?

    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.label AS label,
               l.customLabel AS customLabel, r.readingKey AS readingKey,
               r.relativePath AS relativePath, l.sortOrder AS sortOrder,
               COALESCE(l.preferred, 0) AS preferred, r.durationMs AS durationMs,
               p.displayName AS packDisplayName
        FROM pronunciation_links AS l
        INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
        INNER JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
        LEFT JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
        WHERE t.lexemeId = :lexemeId AND r.packUuid IS NULL
        ORDER BY l.sortOrder ASC, r.recordingUuid ASC
        """,
    )
    suspend fun personalAttachmentDetails(lexemeId: Long): List<PersonalPronunciationDetailRow>

    /**
     * Ticket 21: personal recordings not yet linked to [excludeTargetId]. When
     * the target does not exist yet, pass null to list every managed personal file.
     */
    @Query(
        """
        SELECT r.recordingUuid AS recordingUuid, r.label AS label,
               r.durationMs AS durationMs,
               (SELECT COUNT(*) FROM pronunciation_links AS l
                WHERE l.recordingUuid = r.recordingUuid) AS linkCount
        FROM pronunciation_recordings AS r
        WHERE r.packUuid IS NULL
          AND (:excludeTargetId IS NULL OR r.recordingUuid NOT IN (
                SELECT l2.recordingUuid FROM pronunciation_links AS l2
                WHERE l2.targetId = :excludeTargetId
              ))
        ORDER BY r.label ASC, r.recordingUuid ASC
        """,
    )
    suspend fun shareablePersonalRecordings(excludeTargetId: Long?): List<ShareablePersonalRecordingRow>

    // ---- Ticket 24: independent pronunciation flags and reading notes ----

    @Query(
        "SELECT flagged, readingNote FROM pronunciation_targets " +
            "WHERE lexemeId = :lexemeId LIMIT 1",
    )
    fun observeFlagRowForLexeme(lexemeId: Long): Flow<PronunciationFlagRow?>

    @Query(
        "SELECT flagged, readingNote FROM pronunciation_targets " +
            "WHERE language = :language AND dictionarySource = :dictionarySource " +
            "AND normalizedForm IN (:canonicalForm, :rawForm) LIMIT 1",
    )
    fun observeFlagRowForDictionary(
        language: String,
        dictionarySource: String,
        canonicalForm: String,
        rawForm: String,
    ): Flow<PronunciationFlagRow?>

    @Query(
        """
        SELECT t.id AS targetId, t.lexemeId AS lexemeId, t.dictionarySource AS dictionarySource,
               t.language AS language, t.normalizedForm AS normalizedForm,
               COALESCE(NULLIF(l.displayForm, ''), t.displayForm) AS displayForm,
               COALESCE(
                   NULLIF((SELECT v.value FROM user_overrides v
                           WHERE l.id IS NOT NULL AND v.lexemeId = l.id AND v.field = 'READING'
                           ORDER BY v.overrideId DESC LIMIT 1), ''),
                   NULLIF(l.reading, ''),
                   CASE WHEN l.id IS NULL OR l.language != 'ja' THEN l.ipa ELSE NULL END,
                   NULLIF((SELECT s.reading FROM vocabulary_senses s
                           WHERE s.language = t.language AND s.normalizedForm = t.normalizedForm
                             AND s.reading IS NOT NULL AND TRIM(s.reading) <> ''
                           ORDER BY s.senseOrder ASC LIMIT 1), ''),
                   NULLIF((SELECT s.ipa FROM vocabulary_senses s
                           WHERE s.language = t.language AND s.normalizedForm = t.normalizedForm
                             AND s.ipa IS NOT NULL AND TRIM(s.ipa) <> ''
                           ORDER BY s.senseOrder ASC LIMIT 1), '')
               ) AS reading,
               COALESCE(
                   (SELECT v.value FROM user_overrides v
                    WHERE l.id IS NOT NULL AND v.lexemeId = l.id AND v.field = 'MEANING'
                    ORDER BY v.overrideId DESC LIMIT 1),
                   NULLIF(TRIM(l.baseMeaning), ''),
                   NULLIF((SELECT s.meaning FROM vocabulary_senses s
                           WHERE s.language = t.language AND s.normalizedForm = t.normalizedForm
                             AND s.meaning IS NOT NULL AND TRIM(s.meaning) <> ''
                           ORDER BY s.senseOrder ASC LIMIT 1), '')
               ) AS meaning,
               t.flagged AS flagged, t.readingNote AS readingNote,
               CASE WHEN t.lexemeId IS NULL AND NOT EXISTS (
                   SELECT 1 FROM vocabulary_entries e
                   WHERE e.language = t.language AND e.normalizedForm = t.normalizedForm
               ) THEN 1 ELSE 0 END AS sourceRemoved
        FROM pronunciation_targets t
        LEFT JOIN lexemes l ON l.id = t.lexemeId
        WHERE t.flagged = 1
        ORDER BY t.normalizedForm ASC, t.language ASC, t.id ASC
        """,
    )
    fun observeFlaggedTargetRows(): Flow<List<FlaggedPronunciationEntry>>

    @Query(
        "UPDATE pronunciation_targets SET flagged = :flagged, readingNote = :readingNote " +
            "WHERE id = :targetId",
    )
    suspend fun updateFlagAndNote(targetId: Long, flagged: Boolean, readingNote: String?): Int

    @Query(
        """
        SELECT t.lexemeId AS lexemeId, t.dictionarySource AS dictionarySource,
               t.language AS language, t.normalizedForm AS normalizedForm,
               t.displayForm AS displayForm, t.flagged AS flagged, t.readingNote AS readingNote,
               l.externalUuid AS lexemeExternalUuid
        FROM pronunciation_targets t
        LEFT JOIN lexemes l ON l.id = t.lexemeId
        WHERE t.flagged = 1 OR t.readingNote IS NOT NULL
        ORDER BY t.normalizedForm ASC, t.language ASC, t.id ASC
        """,
    )
    suspend fun annotatedTargetsForExport(): List<PronunciationTargetExportRow>

    @Query("SELECT * FROM pronunciation_targets WHERE id = :targetId LIMIT 1")
    suspend fun targetById(targetId: Long): PronunciationTargetEntity?

    @Query("SELECT * FROM pronunciation_targets ORDER BY id ASC")
    suspend fun allTargets(): List<PronunciationTargetEntity>

    /** Ticket 25: all links on a target (personal, confirmed and auto-star), deterministic order. */
    @Query("SELECT * FROM pronunciation_links WHERE targetId = :targetId ORDER BY sortOrder ASC, recordingUuid ASC")
    suspend fun linksForTarget(targetId: Long): List<PronunciationLinkEntity>

    @Query("SELECT COUNT(*) FROM pronunciation_links WHERE targetId = :targetId")
    suspend fun countLinksForTarget(targetId: Long): Int

    /**
     * Ticket 25: moves a link row to another target with `preferred = NULL` first
     * so the unique `(targetId, preferred)` index can never conflict mid-merge.
     */
    @Query(
        "UPDATE pronunciation_links SET targetId = :newTargetId, sortOrder = :sortOrder, preferred = NULL " +
            "WHERE targetId = :oldTargetId AND recordingUuid = :recordingUuid",
    )
    suspend fun reassignLinkToTarget(
        oldTargetId: Long,
        newTargetId: Long,
        recordingUuid: String,
        sortOrder: Int,
    ): Int

    /** Ticket 25: re-homes a dictionary-only target row in place, keeping its id and links. */
    @Query(
        "UPDATE pronunciation_targets SET lexemeId = :lexemeId, dictionarySource = NULL, " +
            "language = :language, normalizedForm = :normalizedForm, displayForm = :displayForm, " +
            "flagged = :flagged, readingNote = :readingNote WHERE id = :targetId",
    )
    suspend fun rehomeDictionaryTargetToLexeme(
        targetId: Long,
        lexemeId: Long,
        language: String,
        normalizedForm: String,
        displayForm: String,
        flagged: Boolean,
        readingNote: String?,
    ): Int

    @Query("DELETE FROM pronunciation_targets WHERE id = :targetId")
    suspend fun deleteTargetById(targetId: Long): Int

    // ---- Ticket 26: independent pending pronunciation requests ----

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPending(item: PendingPronunciationEntity)

    @Query("SELECT * FROM pending_pronunciations ORDER BY createdAt ASC, requestUuid ASC")
    suspend fun allPending(): List<PendingPronunciationEntity>

    @Query("SELECT * FROM pending_pronunciations ORDER BY createdAt ASC, requestUuid ASC")
    fun observePending(): Flow<List<PendingPronunciationEntity>>

    @Query(
        "SELECT p.requestUuid AS requestUuid, p.language AS language, " +
            "p.selectedText AS selectedText, p.lexemeId AS lexemeId, " +
            "p.trackExternalUuid AS trackExternalUuid, p.versionUuid AS versionUuid, " +
            "p.lineKey AS lineKey, p.contextText AS contextText, " +
            "p.createdAt AS createdAt, t.title AS trackTitle " +
            "FROM pending_pronunciations p " +
            "LEFT JOIN tracks t ON t.externalUuid = p.trackExternalUuid " +
            "ORDER BY p.createdAt ASC, p.requestUuid ASC",
    )
    fun observePendingRows(): Flow<List<PendingPronunciationRow>>

    @Query("SELECT * FROM pending_pronunciations WHERE requestUuid = :requestUuid LIMIT 1")
    suspend fun pendingByRequestUuid(requestUuid: String): PendingPronunciationEntity?

    @Query("DELETE FROM pending_pronunciations WHERE requestUuid = :requestUuid")
    suspend fun deletePendingByUuid(requestUuid: String): Int

    @Query(
        "SELECT p.requestUuid AS requestUuid, p.language AS language, " +
            "p.selectedText AS selectedText, p.lexemeId AS lexemeId, " +
            "p.trackExternalUuid AS trackExternalUuid, p.versionUuid AS versionUuid, " +
            "p.lineKey AS lineKey, p.contextText AS contextText, " +
            "p.createdAt AS createdAt, l.externalUuid AS lexemeExternalUuid " +
            "FROM pending_pronunciations p " +
            "LEFT JOIN lexemes l ON l.id = p.lexemeId " +
            "ORDER BY p.createdAt ASC, p.requestUuid ASC",
    )
    suspend fun pendingExportRows(): List<PendingPronunciationExportRow>

    // ---- Ticket 28: portable pronunciation media sections ----

    @Query("SELECT * FROM pronunciation_packs ORDER BY language ASC, priority ASC, packUuid ASC")
    suspend fun allPacksForExport(): List<PronunciationPackEntity>

    @Query("SELECT * FROM pronunciation_recordings ORDER BY recordingUuid ASC")
    suspend fun allRecordingsForExport(): List<PronunciationRecordingEntity>

    @Query(
        """
        SELECT l.kind AS kind, l.customLabel AS customLabel, l.sortOrder AS sortOrder,
               l.preferred AS preferred, r.recordingUuid AS recordingUuid,
               t.lexemeId AS lexemeId,
               t.language AS language, t.normalizedForm AS normalizedForm,
               t.displayForm AS displayForm, t.dictionarySource AS dictionarySource,
               le.externalUuid AS lexemeExternalUuid
        FROM pronunciation_links AS l
        INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
        INNER JOIN pronunciation_recordings AS r ON r.recordingUuid = l.recordingUuid
        LEFT JOIN lexemes AS le ON le.id = t.lexemeId
        ORDER BY t.language ASC, t.normalizedForm ASC, l.sortOrder ASC, r.recordingUuid ASC
        """,
    )
    suspend fun allLinksForExport(): List<PronunciationLinkExportRow>
}

/** Portable owner and preference data for one pronunciation link. */
data class PronunciationLinkExportRow(
    val lexemeId: Long?,
    val kind: String,
    val customLabel: String?,
    val sortOrder: Int,
    val preferred: Int?,
    val recordingUuid: String,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val dictionarySource: String?,
    val lexemeExternalUuid: String?,
)

/** Pending request joined with live song title (null title + non-null UUID = source deleted). */
data class PendingPronunciationRow(
    val requestUuid: String,
    val language: String,
    val selectedText: String,
    val lexemeId: Long?,
    val trackExternalUuid: String?,
    val versionUuid: String?,
    val lineKey: String?,
    val contextText: String?,
    val createdAt: Long,
    val trackTitle: String?,
)

/** Pending request with its suggested lexeme's portable UUID for backup export. */
data class PendingPronunciationExportRow(
    val requestUuid: String,
    val language: String,
    val selectedText: String,
    val lexemeId: Long?,
    val trackExternalUuid: String?,
    val versionUuid: String?,
    val lineKey: String?,
    val contextText: String?,
    val createdAt: Long,
    val lexemeExternalUuid: String?,
)
