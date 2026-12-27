package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One occurrence joined with the **stable** identities of its lexeme, track and
 * lyric line.
 *
 * `occurrenceId` is carried only because it is the cheapest deterministic tie-
 * breaker for ordering; the export mapper never writes it. A backup that named
 * an occurrence by an auto-increment id would attach the hit to whatever row
 * happened to take that id on another device.
 *
 * A line key is only unique *inside* a track (`(trackId, lineKey)`), so the
 * exported reference is the pair [trackUuid] + [lineKey]; either half alone
 * would be ambiguous across songs.
 */
data class MigrationOccurrenceRow(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "trackUuid") val trackUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "contextualMeaning") val contextualMeaning: String?,
    @ColumnInfo(name = "provenance") val provenance: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean = false,
)

/**
 * Raw, read-only snapshot behind T16.3's export.
 *
 * Lexemes and language packs keep their entity shape because the export keeps
 * every column; occurrences come pre-joined so no local foreign key survives.
 * [orphanOccurrenceCount] counts occurrences whose lexeme, lyric line or track
 * could not be joined — the foreign keys should make that impossible, and the
 * aggregation refuses to export when it is not zero instead of silently
 * dropping rows.
 */
data class MigrationLexemeRawSnapshot(
    val lexemes: List<LexemeEntity>,
    val occurrences: List<MigrationOccurrenceRow>,
    val languagePacks: List<LanguagePackEntity>,
    val orphanOccurrenceCount: Int,
)

/**
 * T16.3's dedicated read-only seam over `lexemes`, `occurrences` and
 * `language_packs`, following T16.2's pattern: a **new DAO** instead of a change
 * to any existing entity/DAO signature.
 *
 * `LexemeDao.lexemes()`/`occurrences()` are test-only whole-table reads, so the
 * production export path must not borrow them; `LanguagePackDao.packs()` exists
 * but reusing it here would let a later change to that read silently reshape a
 * backup. Every query below is `SELECT` only, and the whole snapshot runs in one
 * Room transaction so the exported rows describe one consistent point in time.
 */
@Dao
interface MigrationLexemeExportDao {
    @Query("SELECT * FROM lexemes ORDER BY language ASC, normalizedForm ASC, id ASC")
    suspend fun lexemes(): List<LexemeEntity>

    @Query(
        "SELECT o.id AS occurrenceId, l.externalUuid AS lexemeUuid, " +
            "t.externalUuid AS trackUuid, ll.versionUuid AS versionUuid, " +
            "ll.lineKey AS lineKey, " +
            "o.language AS language, o.surface AS surface, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "o.contextualMeaning AS contextualMeaning, o.provenance AS provenance, " +
            "o.createdAt AS createdAt, o.manuallyAssigned AS manuallyAssigned " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN tracks t ON t.id = ll.trackId " +
            "ORDER BY o.language ASC, l.externalUuid ASC, t.externalUuid ASC, " +
            "ll.versionUuid ASC, ll.lineKey ASC, o.utf16Start ASC, o.id ASC",
    )
    suspend fun occurrences(): List<MigrationOccurrenceRow>

    @Query("SELECT * FROM language_packs ORDER BY language ASC")
    suspend fun languagePacks(): List<LanguagePackEntity>

    /**
     * Occurrences whose reference chain is broken. Zero is the only acceptable
     * value for an export; anything else means [occurrences] dropped a row on
     * the floor and the caller must report it instead of shipping a partial
     * backup.
     *
     * All three joins of [occurrences] are mirrored here — lexeme, lyric line
     * and the track reached through that line — so a broken link anywhere in
     * the chain is counted instead of being silently swallowed by an
     * `INNER JOIN`.
     */
    @Query(
        "SELECT COUNT(*) FROM occurrences o " +
            "LEFT JOIN lexemes l ON l.id = o.lexemeId " +
            "LEFT JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "LEFT JOIN tracks t ON t.id = ll.trackId " +
            "WHERE l.id IS NULL OR ll.id IS NULL OR t.id IS NULL",
    )
    suspend fun orphanOccurrenceCount(): Int

    @Transaction
    suspend fun snapshot(): MigrationLexemeRawSnapshot = MigrationLexemeRawSnapshot(
        lexemes = lexemes(),
        occurrences = occurrences(),
        languagePacks = languagePacks(),
        orphanOccurrenceCount = orphanOccurrenceCount(),
    )
}
