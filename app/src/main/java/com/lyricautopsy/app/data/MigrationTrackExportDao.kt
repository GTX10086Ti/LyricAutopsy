package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * Raw, read-only snapshot behind the v2 track/version/line export.
 *
 * Local row ids stay inside this snapshot so tracks can be joined to their
 * media sources, versions and lyric lines; the export mapper replaces them with
 * stable external UUIDs. [versionSources] maps every exported version UUID to
 * its exact decoded source text, or to null when no `lyric_version_sources` row
 * exists. The source bytes are read in bounded UTF-8 chunks so a document
 * larger than an Android cursor window is never truncated.
 */
data class MigrationTrackRawSnapshot(
    val tracks: List<TrackEntity>,
    val mediaSources: List<MediaSourceEntity>,
    val lyricLines: List<LyricLineEntity>,
    val trackStates: List<TrackLyricStateEntity> = emptyList(),
    val versions: List<LyricVersionEntity> = emptyList(),
    val versionSources: Map<String, String?> = emptyMap(),
)

@Dao
interface MigrationTrackExportDao {
    @Query("SELECT * FROM tracks ORDER BY externalUuid ASC")
    suspend fun tracks(): List<TrackEntity>

    @Query("SELECT * FROM media_sources ORDER BY trackId ASC, createdAt ASC, sourceKind ASC, locator ASC")
    suspend fun mediaSources(): List<MediaSourceEntity>

    @Query("SELECT * FROM lyric_lines ORDER BY trackId ASC, lineOrder ASC, id ASC")
    suspend fun lyricLines(): List<LyricLineEntity>

    @Query("SELECT * FROM track_lyric_state ORDER BY trackId ASC")
    suspend fun trackStates(): List<TrackLyricStateEntity>

    @Query("SELECT * FROM lyric_versions ORDER BY trackId ASC, createdAt ASC, versionUuid ASC")
    suspend fun versions(): List<LyricVersionEntity>

    /** Bounded UTF-8 byte slice of one version's exact source. */
    @Query(
        "SELECT substr(CAST(sourceText AS BLOB), :start, :length) " +
            "FROM lyric_version_sources WHERE versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun sourceBytesChunk(versionUuid: String, start: Int, length: Int): ByteArray?

    /** Reads the exact source text without projecting it through one cursor window. */
    suspend fun readSource(versionUuid: String): String? {
        val chunkSize = LYRIC_SOURCE_READ_CHUNK_BYTES
        val first = sourceBytesChunk(versionUuid, 1, chunkSize) ?: return null
        if (first.size < chunkSize) return first.toString(Charsets.UTF_8)
        val output = java.io.ByteArrayOutputStream(first.size + chunkSize)
        output.write(first)
        var offset = first.size
        while (true) {
            val chunk = sourceBytesChunk(versionUuid, offset + 1, chunkSize) ?: return null
            if (chunk.isEmpty()) break
            output.write(chunk)
            offset += chunk.size
            if (chunk.size < chunkSize) break
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    @Transaction
    suspend fun snapshot(): MigrationTrackRawSnapshot {
        val tracks = tracks()
        val mediaSources = mediaSources()
        val lyricLines = lyricLines()
        val states = trackStates()
        val versions = versions()
        val sources = LinkedHashMap<String, String?>()
        for (version in versions) {
            sources[version.versionUuid] = readSource(version.versionUuid)
        }
        return MigrationTrackRawSnapshot(
            tracks = tracks,
            mediaSources = mediaSources,
            lyricLines = lyricLines,
            trackStates = states,
            versions = versions,
            versionSources = sources,
        )
    }
}
