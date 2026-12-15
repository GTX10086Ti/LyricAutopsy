package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/** Bounded UTF-8 byte chunk size used when reading a stored source document. */
const val LYRIC_SOURCE_READ_CHUNK_BYTES: Int = 256 * 1024

/** Load/store seam for exact decoded LRC text, kept separate from version lists. */
@Dao
interface LyricVersionSourceDao {
    /**
     * One bounded UTF-8 byte slice of the stored text, starting at SQLite's
     * one-based [start]. `null` means the version has no source row; an empty
     * blob means the row exists with no bytes.
     */
    @Query(
        "SELECT substr(CAST(sourceText AS BLOB), :start, :length) " +
            "FROM lyric_version_sources WHERE versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun sourceBytesChunk(versionUuid: String, start: Int, length: Int): ByteArray?

    /**
     * Loads the exact source without projecting the whole text through one
     * Android CursorWindow. UTF-8 bytes are read in bounded pieces in order,
     * concatenated and decoded once, so multi-byte characters split across a
     * chunk boundary stay intact. No row means unavailable; an empty row is "".
     */
    suspend fun readSource(versionUuid: String): String? {
        val first = sourceBytesChunk(versionUuid, 1, LYRIC_SOURCE_READ_CHUNK_BYTES) ?: return null
        if (first.size < LYRIC_SOURCE_READ_CHUNK_BYTES) return first.toString(Charsets.UTF_8)
        val output = java.io.ByteArrayOutputStream(first.size + LYRIC_SOURCE_READ_CHUNK_BYTES)
        output.write(first)
        var offset = first.size
        while (true) {
            val chunk = sourceBytesChunk(versionUuid, offset + 1, LYRIC_SOURCE_READ_CHUNK_BYTES)
                ?: return null
            if (chunk.isEmpty()) break
            output.write(chunk)
            offset += chunk.size
            if (chunk.size < LYRIC_SOURCE_READ_CHUNK_BYTES) break
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    /** Exact source text for [versionUuid]; bounded for documents over a CursorWindow. */
    suspend fun sourceFor(versionUuid: String): String? = readSource(versionUuid)

    /** Number of UTF-8 bytes stored for one version (diagnostics/tests). */
    @Query(
        "SELECT length(CAST(sourceText AS BLOB)) FROM lyric_version_sources " +
            "WHERE versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun sourceByteLength(versionUuid: String): Long?

    @Query(
        "INSERT INTO lyric_version_sources (versionUuid, sourceText) " +
            "VALUES (:versionUuid, CAST(:sourceBytes AS TEXT))",
    )
    suspend fun insertBytes(versionUuid: String, sourceBytes: ByteArray)

    @Query(
        "UPDATE lyric_version_sources SET sourceText = CAST(:sourceBytes AS TEXT) " +
            "WHERE versionUuid = :versionUuid",
    )
    suspend fun updateBytes(versionUuid: String, sourceBytes: ByteArray): Int

    suspend fun insert(source: LyricVersionSourceEntity) {
        // Byte path keeps an exact leading BOM; Room's string bind drops it.
        insertBytes(source.versionUuid, source.sourceText.toByteArray(Charsets.UTF_8))
    }

    @Query(
        "UPDATE lyric_version_sources SET sourceText = :sourceText WHERE versionUuid = :versionUuid",
    )
    suspend fun update(versionUuid: String, sourceText: String): Int = updateBytes(
        versionUuid = versionUuid,
        sourceBytes = sourceText.toByteArray(Charsets.UTF_8),
    )

    /** Saves one version's exact source; missing parent version fails via FK. */
    @Transaction
    suspend fun saveSource(versionUuid: String, sourceText: String) {
        require(versionUuid.isNotBlank()) { "Version UUID must not be blank" }
        val bytes = sourceText.toByteArray(Charsets.UTF_8)
        if (updateBytes(versionUuid, bytes) == 0) {
            insertBytes(versionUuid, bytes)
        }
    }
}
