package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Flat library projection; screens must not build recursive object graphs. */
data class LibraryTrack(
    @ColumnInfo(name = "id")
    val trackId: Long,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    val title: String?,
    val artist: String?,
    val durationMs: Long?,
    @ColumnInfo(name = "primaryLanguage")
    val primaryLanguage: String?,
    @ColumnInfo(name = "isMixedLanguage")
    val isMixedLanguage: Boolean = false,
    @ColumnInfo(name = "sourceFingerprint")
    val sourceFingerprint: String,
    @ColumnInfo(name = "healthState")
    val mediaHealthState: String? = null,
    /** Ticket 24: stored permission state for the one shared media-health decision. */
    @ColumnInfo(name = "mediaPermissionState")
    val mediaPermissionState: String? = null,
    /** Ticket 24: stored explanation shown beside an unavailable recording. */
    @ColumnInfo(name = "mediaPermissionDetail")
    val mediaPermissionDetail: String? = null,
    /** Transient URI for resolving a legacy file name; never persisted on tracks. */
    @ColumnInfo(name = "audioLocator")
    val audioLocator: String? = null,
    /**
     * Ticket 11: the Song's active lyric version, joined from
     * `track_lyric_state` in the same query as the summary projection. Library
     * summaries are tagged with the same active identity detail and playback
     * read; there is no newest-version fallback (null only when the state row
     * is missing, which is an integrity error).
     */
    @ColumnInfo(name = "activeVersionUuid")
    val activeVersionUuid: String? = null,
)

/** Stable duplicate-screen snapshot; revision changes whenever audio is relinked. */
data class ImportCandidateSnapshot(
    val trackId: Long,
    val externalUuid: String,
    val sourceFingerprint: String,
    val mediaSourceId: Long?,
    val locator: String?,
    val byteSize: Long?,
    val audioSha256: String?,
    val recordingRevision: Int?,
    val activeVersionUuid: String?,
)

class ImportCandidateSnapshotChangedException : IllegalStateException(
    "Import candidate set changed; retry duplicate comparison",
)

enum class TrackPersistDuplicateReason {
    EXTERNAL_UUID,
    SOURCE_FINGERPRINT,
}

/** Result of the single transactional import entry point. */
sealed interface TrackPersistOutcome {
    data class Saved(
        val trackId: Long,
        val externalUuid: String,
    ) : TrackPersistOutcome

    data class Duplicate(
        val trackId: Long,
        val externalUuid: String,
        val reason: TrackPersistDuplicateReason,
    ) : TrackPersistOutcome
}

/** Plain seam so the persistence use-case can be unit tested without Android. */
interface TrackLibraryDataSource : TrackMediaSourceDataSource {
    suspend fun importCandidateSnapshots(): List<ImportCandidateSnapshot> = emptyList()
    suspend fun findByExternalUuid(externalUuid: String): TrackEntity?
    suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?
    suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity> = emptyList(),
        version: LyricVersionEntity? = null,
    ): TrackPersistOutcome

    /**
     * Same atomic new-Song write, additionally storing the exact decoded LRC
     * source for [version] in `lyric_version_sources`. The default keeps older
     * in-memory data sources source-compatible; Room overrides it with the
     * full transaction.
     */
    suspend fun persistIfAbsentWithSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity,
        sourceText: String,
    ): TrackPersistOutcome = persistIfAbsent(track, mediaSource, lyricLines, version)

    suspend fun persistIfAbsentWithSourceGuarded(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity,
        sourceText: String,
        expectedCandidates: List<ImportCandidateSnapshot>,
    ): TrackPersistOutcome = persistIfAbsentWithSource(track, mediaSource, lyricLines, version, sourceText)
    suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity> = emptyList(),
    ): Long

    fun observeLibrary(): Flow<List<LibraryTrack>>
    suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity>
    suspend fun lyricRelinkRanges(trackId: Long): List<RelinkRangeRow> = emptyList()
    suspend fun clipRelinkRanges(trackId: Long): List<RelinkRangeRow> = emptyList()
    suspend fun updateMediaSource(mediaSource: MediaSourceEntity)
    suspend fun updateSongDuration(trackId: Long, durationMs: Long?) {}
    suspend fun relinkPrimaryIfCurrent(trackId: Long, expected: MediaSourceEntity?, replacement: MediaSourceEntity, durationMs: Long?): Boolean {
        val primary = mediaSourcesForTrack(trackId).firstOrNull()
        if (expected == null) { if (primary != null) return false; insertMediaSource(replacement.copy(trackId = trackId)) }
        else {
            if (primary?.mediaSourceId != expected.mediaSourceId || primary.locator != expected.locator || primary.recordingRevision != expected.recordingRevision) return false
            updateMediaSource(replacement)
        }
        updateSongDuration(trackId, durationMs)
        return true
    }
    suspend fun insertMediaSource(mediaSource: MediaSourceEntity) {}



    /**
     * Ticket 24: refresh access writes only health and explanation for the
     * exact probed media row (ID, locator and recording revision). Returns the
     * number of updated rows; 0 discards a stale probe result.
     */
    suspend fun updateMediaHealthIfCurrent(
        mediaSourceId: Long,
        trackId: Long,
        locator: String,
        recordingRevision: Int,
        healthState: String,
        permissionDetail: String?,
    ): Int {
        val current = mediaSourcesForTrack(trackId).firstOrNull {
            it.mediaSourceId == mediaSourceId
        } ?: return 0
        if (current.locator != locator || current.recordingRevision != recordingRevision) return 0
        if (current.healthState == healthState && current.permissionDetail == permissionDetail) return 1
        updateMediaSource(current.copy(healthState = healthState, permissionDetail = permissionDetail))
        return 1
    }

    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?>
}

data class RelinkRangeRow(val versionUuid: String?, val startMs: Long, val endMs: Long)

/**
 * Ticket 11: one consistent, version-tagged view of a Song's active lyrics.
 * Every context in [contexts] belongs to [versionUuid]; neighbors are computed
 * inside this single emission after the active-state join, never across
 * versions. An empty [versionUuid] only appears for legacy in-memory fakes
 * that carry untagged lines.
 */
data class ActiveLyricSnapshot(
    val trackId: Long,
    val versionUuid: String,
    val contexts: List<LyricLineContext>,
)

/** Read seam for track detail; projections are flat and ordered by lineOrder. */
interface LyricLineDataSource {
    fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>>
    fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>>

    /**
     * Active-only, version-tagged snapshot for detail and playback. The default
     * derives it from the (already active-joined) context flow so older test
     * fakes stay source-compatible; Room's query is one active-state join.
     */
    fun observeActiveLyricSnapshot(trackId: Long): Flow<ActiveLyricSnapshot> =
        observeLyricLineContexts(trackId).map { contexts ->
            ActiveLyricSnapshot(
                trackId = trackId,
                versionUuid = contexts.firstOrNull()?.current?.versionUuid.orEmpty(),
                contexts = contexts,
            )
        }
}

@Dao
interface TrackDao : TrackLibraryDataSource, LyricLineDataSource {
    @Query(
        "SELECT t.id AS trackId, t.externalUuid AS externalUuid, " +
            "t.sourceFingerprint AS sourceFingerprint, m.id AS mediaSourceId, " +
            "m.locator AS locator, m.byteSize AS byteSize, m.audioSha256 AS audioSha256, " +
            "m.recordingRevision AS recordingRevision, s.activeVersionUuid AS activeVersionUuid " +
            "FROM tracks t LEFT JOIN media_sources m ON m.id = (" +
            "SELECT id FROM media_sources WHERE trackId = t.id ORDER BY id ASC LIMIT 1) " +
            "LEFT JOIN track_lyric_state s ON s.trackId = t.id ORDER BY t.id",
    )
    override suspend fun importCandidateSnapshots(): List<ImportCandidateSnapshot>

    @Query("SELECT * FROM tracks WHERE externalUuid = :externalUuid LIMIT 1")
    override suspend fun findByExternalUuid(externalUuid: String): TrackEntity?

    /** Ticket 19: one Song's display identity for the read-only preview header. */
    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun trackFor(trackId: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE sourceFingerprint = :sourceFingerprint LIMIT 1")
    override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?

    @Query(
        "SELECT tracks.id, tracks.externalUuid, tracks.title, tracks.artist, tracks.durationMs, " +
            "tracks.primaryLanguage, tracks.isMixedLanguage, tracks.sourceFingerprint, " +
            "(SELECT media_sources.healthState FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS healthState " +
            ",(SELECT media_sources.permissionState FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS mediaPermissionState " +
            ",(SELECT media_sources.permissionDetail FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS mediaPermissionDetail " +
            ",(SELECT media_sources.locator FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS audioLocator " +
            ",s.activeVersionUuid AS activeVersionUuid " +
            "FROM tracks LEFT JOIN track_lyric_state s ON s.trackId = tracks.id " +
            "ORDER BY tracks.createdAt DESC, tracks.id DESC",
    )
    override fun observeLibrary(): Flow<List<LibraryTrack>>

    /** Backwards-compatible seam for callers that do not import lyrics. */
    suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): TrackPersistOutcome = persistIfAbsent(track, mediaSource, emptyList(), null)

    /**
     * Single transactional entry point for an import: dedupe lookups and the
     * Track + MediaSource + fresh LyricVersion + state + LyricLine writes all
     * happen in one Room transaction, so two concurrent imports of the same
     * content cannot both create a Track. Any exception from any write escapes
     * the transaction, so Room rolls everything back and a retry starts clean.
     *
     * A null [version] is the legacy/test convenience: it creates the
     * deterministic LEGACY version whose UUID is the Song's external UUID. A
     * production import supplies a fresh version UUID (`splitRule = NONE`).
     */
    @Transaction
    override suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity?,
    ): TrackPersistOutcome = persistNewSong(
        track = track,
        mediaSource = mediaSource,
        lyricLines = lyricLines,
        version = version,
        sourceText = null,
    )

    /** Production Create Song path: inserts the exact source inside the same transaction. */
    @Transaction
    override suspend fun persistIfAbsentWithSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity,
        sourceText: String,
    ): TrackPersistOutcome = persistNewSong(
        track = track,
        mediaSource = mediaSource,
        lyricLines = lyricLines,
        version = version,
        sourceText = sourceText,
    )

    @Transaction
    override suspend fun persistIfAbsentWithSourceGuarded(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity,
        sourceText: String,
        expectedCandidates: List<ImportCandidateSnapshot>,
    ): TrackPersistOutcome {
        if (importCandidateSnapshots() != expectedCandidates) throw ImportCandidateSnapshotChangedException()
        return persistNewSong(track, mediaSource, lyricLines, version, sourceText)
    }

    /**
     * Shared transactional body. Duplicate lookups return before any write;
     * any failure after the first insert escapes so Room rolls back the whole
     * Song, recording, version, source, lines and active state together.
     */
    private suspend fun persistNewSong(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
        version: LyricVersionEntity?,
        sourceText: String?,
    ): TrackPersistOutcome {
        findByExternalUuid(track.externalUuid)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.EXTERNAL_UUID)
        }
        findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.SOURCE_FINGERPRINT)
        }

        // Only a Track INSERT can be a duplicate. Catching later writes here
        // could return Duplicate and commit a partial Track + MediaSource row.
        val trackId = try {
            insertTrackRow(track)
        } catch (constraint: SQLiteConstraintException) {
            // The unique indexes are authoritative if another writer committed
            // after the lookups above; resolve the winner instead of failing.
            findByExternalUuid(track.externalUuid)?.let { existing ->
                return existing.asDuplicate(TrackPersistDuplicateReason.EXTERNAL_UUID)
            }
            findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
                return existing.asDuplicate(TrackPersistDuplicateReason.SOURCE_FINGERPRINT)
            }
            throw constraint
        }
        insertMediaSourceInternal(mediaSource.copy(trackId = trackId))
        val resolvedVersion = version?.let { requested ->
            val preparedVersion = prepareNewVersion(track, requested, trackId)
            insertLyricVersion(preparedVersion)
            preparedVersion
        } ?: legacyLyricVersion(track, trackId).also { legacyVersion ->
            insertLyricVersion(legacyVersion)
        }
        if (sourceText != null) {
            require(version != null) {
                "Exact source can only be stored with an explicit new lyric version"
            }
            // Bind the decoded UTF-8 bytes and cast to TEXT so SQLite stores
            // them verbatim; Android's UTF-16 string bind path drops a leading BOM.
            insertLyricVersionSourceBytes(
                versionUuid = resolvedVersion.versionUuid,
                sourceBytes = sourceText.toByteArray(Charsets.UTF_8),
            )
        }
        if (lyricLines.isNotEmpty()) {
            insertLyricLinesForVersionInternal(trackId, resolvedVersion.versionUuid, lyricLines)
        }
        val pendingLanguages = pendingRecognitionLanguages(lyricLines)
        if (pendingLanguages.isNotEmpty()) {
            insertPendingExtractions(
                pendingLanguages.map { language ->
                    PendingLexemeExtractionEntity(
                        versionUuid = resolvedVersion.versionUuid,
                        language = language,
                    )
                },
            )
        }
        insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = resolvedVersion.versionUuid,
                showTranslations = true,
            ),
        )
        val projected = updateTrackLanguageProjection(
            trackId = trackId,
            primaryLanguage = resolvedVersion.primaryLanguage,
            isMixedLanguage = resolvedVersion.isMixedLanguage,
        )
        check(projected == 1) { "Inserted Song $trackId disappeared during import" }
        return TrackPersistOutcome.Saved(trackId = trackId, externalUuid = track.externalUuid)
    }

    /** Backwards-compatible seam for callers that do not import lyrics. */
    suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): Long = insertTrackWithMediaSource(track, mediaSource, emptyList())

    /**
     * Import write seam used by legacy/test fixtures: every row belongs to the
     * same Room transaction and the Song gets its deterministic LEGACY version
     * plus one active state row.
     */
    @Transaction
    override suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
    ): Long {
        val trackId = insertTrack(track)
        insertMediaSourceInternal(mediaSource.copy(trackId = trackId))
        if (lyricLines.isNotEmpty()) {
            insertLyricLinesForVersionInternal(trackId, track.externalUuid, lyricLines)
        }
        return trackId
    }

    /** Raw Song insert; callers are responsible for creating its version + state in the transaction. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackRow(track: TrackEntity): Long

    /**
     * Fixture/legacy Song insert: inserts the row and its deterministic LEGACY
     * version and active state in one transaction. Production imports call
     * [persistIfAbsent] with a fresh version instead.
     */
    @Transaction
    suspend fun insertTrack(track: TrackEntity): Long {
        val trackId = insertTrackRow(track)
        val legacyVersion = legacyLyricVersion(track, trackId)
        insertLyricVersion(legacyVersion)
        insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = legacyVersion.versionUuid,
                showTranslations = true,
            ),
        )
        return trackId
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMediaSourceInternal(mediaSource: MediaSourceEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricVersion(version: LyricVersionEntity)

    @Query(
        "INSERT INTO lyric_version_sources (versionUuid, sourceText) " +
            "VALUES (:versionUuid, CAST(:sourceBytes AS TEXT))",
    )
    suspend fun insertLyricVersionSourceBytes(versionUuid: String, sourceBytes: ByteArray)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackLyricState(state: TrackLyricStateEntity)

    /**
     * Ticket 02: first recognition work for a brand-new Lyric version, written
     * in the same transaction that inserts its confirmed original lines.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingExtractions(pending: List<PendingLexemeExtractionEntity>)

    @Query(
        "UPDATE tracks SET primaryLanguage = :primaryLanguage, isMixedLanguage = :isMixedLanguage " +
            "WHERE id = :trackId",
    )
    suspend fun updateTrackLanguageProjection(
        trackId: Long,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    ): Int

    @Query("SELECT activeVersionUuid FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    suspend fun activeVersionUuidFor(trackId: Long): String?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM lyric_versions " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid)",
    )
    suspend fun versionExistsForTrack(trackId: Long, versionUuid: String): Boolean

    /**
     * Raw insert, reachable only from [insertLyricLines] inside this DAO.
     *
     * Calling it directly skips the [LineKey] backfill, so an empty `lineKey`
     * reaches the unique index on `(versionUuid, lineKey)` and the insert fails
     * on a constraint violation. A blank `versionUuid` fails the composite
     * ownership foreign key.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricLinesRaw(lyricLines: List<LyricLineEntity>)

    /**
     * Existing seam: inserts a complete line set for one Song, targeting the
     * version carried by the rows, or the Song's active version when blank.
     * A missing state row is an integrity error, never a fallback to newest.
     */
    @Transaction
    suspend fun insertLyricLines(lyricLines: List<LyricLineEntity>) {
        if (lyricLines.isEmpty()) return
        for ((trackId, group) in lyricLines.groupBy { it.trackId }) {
            val requested = group.mapNotNull { it.versionUuid.takeIf(String::isNotBlank) }.distinct()
            val active = activeVersionUuidFor(trackId)
                ?: error("Song $trackId has no track_lyric_state row")
            val target = when {
                requested.isEmpty() -> active
                requested.size == 1 -> requested.single()
                else -> error("Lyric lines for Song $trackId span multiple versions: $requested")
            }
            insertLyricLinesForVersionInternal(trackId, target, group)
        }
    }

    /** Explicit version-targeted line write; requires ownership and nonblank UUID. */
    @Transaction
    suspend fun insertLyricLinesForVersion(
        trackId: Long,
        versionUuid: String,
        lyricLines: List<LyricLineEntity>,
    ) {
        require(versionUuid.isNotBlank()) { "Version UUID must not be blank" }
        require(versionExistsForTrack(trackId, versionUuid)) {
            "Lyric version $versionUuid is not owned by Song $trackId"
        }
        insertLyricLinesForVersionInternal(trackId, versionUuid, lyricLines)
    }

    suspend fun insertLyricLinesForVersionInternal(
        trackId: Long,
        versionUuid: String,
        lyricLines: List<LyricLineEntity>,
    ) {
        require(versionUuid.isNotBlank()) { "Version UUID must not be blank" }
        require(versionExistsForTrack(trackId, versionUuid)) {
            "Lyric version $versionUuid is not owned by Song $trackId"
        }
        val prepared = lyricLines.map { line ->
            require(line.versionUuid.isBlank() || line.versionUuid == versionUuid) {
                "Line targets version ${line.versionUuid}, expected $versionUuid"
            }
            line.copy(trackId = trackId, versionUuid = versionUuid)
        }
        insertLyricLinesRaw(LineKey.assign(prepared))
    }

    private fun prepareNewVersion(
        track: TrackEntity,
        requested: LyricVersionEntity,
        trackId: Long,
    ): LyricVersionEntity {
        require(requested.versionUuid.isNotBlank()) { "A new lyric version needs a fresh UUID" }
        require(requested.versionUuid != track.externalUuid) {
            "A new lyric version must use its own fresh UUID, not the Song UUID"
        }
        val trimmedName = requested.displayName.trim()
        require(trimmedName.isNotEmpty()) { "A lyric version display name must not be blank" }
        return requested.copy(trackId = trackId, displayName = trimmedName)
    }

    @Query("SELECT * FROM media_sources WHERE trackId = :trackId ORDER BY id")
    override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity>

    @Query("SELECT versionUuid, startTimeMs AS startMs, endTimeMs AS endMs FROM lyric_lines WHERE trackId = :trackId AND validityState <> 'INVALID_TIMING' AND endTimeMs > startTimeMs")
    override suspend fun lyricRelinkRanges(trackId: Long): List<RelinkRangeRow>

    @Query("SELECT NULL AS versionUuid, startMs, endMs FROM practice_clips WHERE trackId = :trackId")
    override suspend fun clipRelinkRanges(trackId: Long): List<RelinkRangeRow>

    /**
     * Ticket 14: current known recording duration of one Song, read inside the
     * apply transaction so interval bounds never rely only on a captured
     * snapshot. Null when the Song row or its duration is unknown.
     */
    @Query("SELECT durationMs FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun trackDurationMsFor(trackId: Long): Long?

    @Query("SELECT * FROM media_sources WHERE trackId = :trackId ORDER BY id ASC LIMIT 1")
    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?>

    @Update(onConflict = OnConflictStrategy.ABORT)
    override suspend fun updateMediaSource(mediaSource: MediaSourceEntity)

    @Query("UPDATE tracks SET durationMs = :durationMs WHERE id = :trackId")
    override suspend fun updateSongDuration(trackId: Long, durationMs: Long?)

    @Query("UPDATE media_sources SET locator = :locator, healthState = :healthState, permissionState = :permissionState, permissionDetail = :permissionDetail, byteSize = :byteSize, audioSha256 = :audioSha256, recordingRevision = :recordingRevision WHERE id = :sourceId AND trackId = :trackId AND locator = :expectedLocator AND recordingRevision = :expectedRevision AND id = (SELECT MIN(id) FROM media_sources WHERE trackId = :trackId)")
    suspend fun updatePrimaryGuarded(sourceId: Long, trackId: Long, expectedLocator: String, expectedRevision: Int, locator: String, healthState: String, permissionState: String, permissionDetail: String?, byteSize: Long?, audioSha256: String?, recordingRevision: Int): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    override suspend fun insertMediaSource(mediaSource: MediaSourceEntity) = insertMediaSourceInternal(mediaSource)

    @Transaction
    override suspend fun relinkPrimaryIfCurrent(trackId: Long, expected: MediaSourceEntity?, replacement: MediaSourceEntity, durationMs: Long?): Boolean {
        if (expected == null) {
            if (mediaSourcesForTrack(trackId).isNotEmpty()) return false
            insertMediaSource(replacement.copy(trackId = trackId))
        } else {
            val updated = updatePrimaryGuarded(expected.mediaSourceId, trackId, expected.locator, expected.recordingRevision, replacement.locator, replacement.healthState, replacement.permissionState, replacement.permissionDetail, replacement.byteSize, replacement.audioSha256, replacement.recordingRevision)
            if (updated != 1) return false
        }
        updateSongDuration(trackId, durationMs)
        return true
    }


    @Query(
        "UPDATE media_sources SET healthState = :healthState, " +
            "permissionDetail = :permissionDetail " +
            "WHERE id = :mediaSourceId AND trackId = :trackId " +
            "AND locator = :locator AND recordingRevision = :recordingRevision",
    )
    override suspend fun updateMediaHealthIfCurrent(
        mediaSourceId: Long,
        trackId: Long,
        locator: String,
        recordingRevision: Int,
        healthState: String,
        permissionDetail: String?,
    ): Int

    @Query(
        "SELECT l.* FROM lyric_lines AS l " +
            "JOIN track_lyric_state AS s " +
            "ON s.trackId = l.trackId AND s.activeVersionUuid = l.versionUuid " +
            "WHERE l.trackId = :trackId ORDER BY l.lineOrder ASC, l.id ASC",
    )
    override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>>

    override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
        observeLyricLines(trackId).map { lines ->
            lines.mapIndexed { index, line ->
                LyricLineContext(
                    current = line,
                    previous = lines.getOrNull(index - 1),
                    next = lines.getOrNull(index + 1),
                )
            }
        }
}

private fun TrackEntity.asDuplicate(reason: TrackPersistDuplicateReason) =
    TrackPersistOutcome.Duplicate(
        trackId = trackId,
        externalUuid = externalUuid,
        reason = reason,
    )
