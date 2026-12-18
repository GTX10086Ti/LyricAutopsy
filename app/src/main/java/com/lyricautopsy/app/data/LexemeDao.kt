package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.lyricautopsy.app.review.LexemeCountByLanguage
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewLexemeDataSource
import com.lyricautopsy.app.review.ReviewLexemeEntry
import kotlinx.coroutines.flow.Flow

/**
 * One occurrence joined with its lexeme: a flat projection the UI can render
 * directly (no nested/recursive object graph, no query inside recomposition).
 *
 * [utf16Start]/[utf16End] index the lyric line's `normalizedText`, i.e. the
 * display text the highlight is drawn on.
 *
 * [baseMeaning] is the dictionary meaning of the head form ([meaningSource] says
 * where it came from). [contextualMeaning]/[provenance] are the occurrence's own
 * best meaning: T06 copies the dictionary gloss here and labels it `DICTIONARY`,
 * so a non-null value is **not** automatically a contextual sense — only a
 * `GENERATED` provenance is a real per-line sense, and that is not written yet.
 *
 * [reading] is the kana reading of the head form (Japanese) and [ipa] the English
 * pronunciation; a pack fills one of them, never both.
 *
 * [lineText]/[lineStartMs]/[lineEndMs] are copied from the joined lyric line (the
 * normalized layer), so a single-song lexeme card can show the original line and
 * clip the same range playback uses without a second query per card.
 */
data class LineLexeme(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "partOfSpeech") val partOfSpeech: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "baseMeaning") val baseMeaning: String?,
    @ColumnInfo(name = "meaningSource") val meaningSource: String?,
    @ColumnInfo(name = "contextualMeaning") val contextualMeaning: String?,
    @ColumnInfo(name = "provenance") val provenance: String?,
    @ColumnInfo(name = "lineText") val lineText: String = "",
    @ColumnInfo(name = "lineStartMs") val lineStartMs: Long = 0L,
    @ColumnInfo(name = "lineEndMs") val lineEndMs: Long = 0L,
    /**
     * Ticket 29: raw LRC evidence is carried beside the normalized layer so a
     * lexeme card can recover the same timed words as the lyric row without a
     * second query. Empty values keep older/untimed lines manually editable.
     */
    @ColumnInfo(name = "lineRawText") val lineRawText: String? = null,
    @ColumnInfo(name = "lineRawStartMs") val lineRawStartMs: Long? = null,
    @ColumnInfo(name = "lineRawEndMs") val lineRawEndMs: Long? = null,
    @ColumnInfo(name = "lineInlineTimingMs") val lineInlineTimingMs: String? = null,
    @ColumnInfo(name = "lineTimingSource") val lineTimingSource: String? = null,
    /**
     * Ticket 11: owning lyric version of the joined line. Consumers only combine
     * a projection with lines and highlights carrying the same active version,
     * so two versions can never mix in one snapshot.
     */
    @ColumnInfo(name = "versionUuid") val versionUuid: String = "",
    /** Ticket 14: stable key of the live line, used by version-safe clip checks. */
    @ColumnInfo(name = "lineKey") val lineKey: String = "",
)

/** A lexeme to persist together with every occurrence found for it in one run. */
data class LexemeWrite(
    val lexeme: LexemeEntity,
    val occurrences: List<OccurrenceEntity>,
)

/** Why a version-targeted extraction write was refused; nothing was written. */
enum class LexemeWriteRejectionReason {
    /** The target is no longer the Song's active version (superseded or deleted). */
    VERSION_NOT_ACTIVE,

    /** An occurrence tried to point at a line outside the target version. */
    LINE_NOT_IN_VERSION,
}

/** Outcome of an atomic, version-guarded lexeme/occurrence upsert. */
sealed interface LexemeWriteOutcome {
    data class Written(val newOccurrences: Int) : LexemeWriteOutcome

    data class Rejected(val reason: LexemeWriteRejectionReason) : LexemeWriteOutcome
}

/** Read seam for the detail screen; projections are flat and offset ordered. */
interface LexemeDataSource {
    fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>>
    fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>>
}

@Dao
interface LexemeDao : LexemeDataSource, ReviewLexemeDataSource {
    @Query("SELECT * FROM lexemes WHERE id = :id")
    fun observeHeadword(id: Long): Flow<LexemeEntity?>

    @Query(
        "SELECT o.id AS occurrenceId, o.lexemeId AS lexemeId, o.lyricLineId AS lyricLineId, " +
            "ll.lineOrder AS lineOrder, o.language AS language, o.surface AS surface, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "l.normalizedForm AS normalizedForm, l.displayForm AS displayForm, " +
            "l.partOfSpeech AS partOfSpeech, l.ipa AS ipa, l.reading AS reading, " +
            "l.baseMeaning AS baseMeaning, l.meaningSource AS meaningSource, " +
            "o.contextualMeaning AS contextualMeaning, o.provenance AS provenance, " +
            "ll.normalizedText AS lineText, ll.startTimeMs AS lineStartMs, " +
            "ll.endTimeMs AS lineEndMs, ll.rawText AS lineRawText, " +
            "ll.rawStartTimeMs AS lineRawStartMs, ll.rawEndTimeMs AS lineRawEndMs, " +
            "ll.inlineTimingMs AS lineInlineTimingMs, ll.timingSource AS lineTimingSource, " +
            "ll.versionUuid AS versionUuid, ll.lineKey AS lineKey " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "WHERE o.lyricLineId = :lyricLineId ORDER BY o.utf16Start ASC, o.id ASC",
    )
    override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>>

    /**
     * Ticket 11: only occurrences whose line belongs to the Song's active
     * version. The state join happens before ordering, so the projection never
     * mixes two versions and follows a switch in the same emission.
     */
    @Query(
        "SELECT o.id AS occurrenceId, o.lexemeId AS lexemeId, o.lyricLineId AS lyricLineId, " +
            "ll.lineOrder AS lineOrder, o.language AS language, o.surface AS surface, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "l.normalizedForm AS normalizedForm, l.displayForm AS displayForm, " +
            "l.partOfSpeech AS partOfSpeech, l.ipa AS ipa, l.reading AS reading, " +
            "l.baseMeaning AS baseMeaning, l.meaningSource AS meaningSource, " +
            "o.contextualMeaning AS contextualMeaning, o.provenance AS provenance, " +
            "ll.normalizedText AS lineText, ll.startTimeMs AS lineStartMs, " +
            "ll.endTimeMs AS lineEndMs, ll.rawText AS lineRawText, " +
            "ll.rawStartTimeMs AS lineRawStartMs, ll.rawEndTimeMs AS lineRawEndMs, " +
            "ll.inlineTimingMs AS lineInlineTimingMs, ll.timingSource AS lineTimingSource, " +
            "ll.versionUuid AS versionUuid, ll.lineKey AS lineKey " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE ll.trackId = :trackId ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC",
    )
    override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>>

    /**
     * One Lexeme's occurrences across Songs, for one language, restricted to
     * each Song's active version only (Ticket 11): occurrences of inactive
     * versions are excluded by the same `track_lyric_state` join used by
     * `observeTrackLexemes`.
     *
     * The occurrence's own language (not the track's primary language) is the
     * partition key: a mixed-language song can hold lines of both, and the
     * review detail must not silently mix them. The flat projection joins the
     * track only for its title and id (playback / return-to-lyrics), and the
     * order is stable by track, line and text offset.
     *
     * Ticket 12 completes the read-path audit: search first-hit queries, track
     * user-content projections and context-based interop exports use the same
     * active join, while global review counts/queue stay Lexeme-based and full
     * backups / per-Song transfer ownership keep all versions.
     */
    @Query(
        "SELECT o.id AS occurrenceId, o.lexemeId AS lexemeId, " +
            "o.lyricLineId AS lyricLineId, ll.lineOrder AS lineOrder, " +
            "o.language AS language, o.surface AS surface, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "l.normalizedForm AS normalizedForm, l.displayForm AS displayForm, " +
            "l.partOfSpeech AS partOfSpeech, l.ipa AS ipa, l.reading AS reading, " +
            "l.baseMeaning AS baseMeaning, l.meaningSource AS meaningSource, " +
            "o.contextualMeaning AS contextualMeaning, o.provenance AS provenance, " +
            "ll.normalizedText AS lineText, ll.startTimeMs AS lineStartMs, " +
            "ll.endTimeMs AS lineEndMs, ll.rawText AS lineRawText, " +
            "ll.rawStartTimeMs AS lineRawStartMs, ll.rawEndTimeMs AS lineRawEndMs, " +
            "ll.inlineTimingMs AS lineInlineTimingMs, ll.timingSource AS lineTimingSource, " +
            "t.id AS trackId, t.title AS trackTitle, ll.versionUuid AS versionUuid, " +
            "ll.lineKey AS lineKey " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN tracks t ON t.id = ll.trackId " +
            "JOIN track_lyric_state s ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE o.lexemeId = :lexemeId AND o.language = :languageTag " +
            "ORDER BY t.id ASC, ll.lineOrder ASC, o.utf16Start ASC, o.id ASC",
    )
    override fun observeLexemeContexts(
        lexemeId: Long,
        languageTag: String,
    ): Flow<List<ReviewLexemeContext>>

    @Query(
        "SELECT * FROM lexemes WHERE language = :language AND normalizedForm = :normalizedForm LIMIT 1",
    )
    suspend fun findLexeme(language: String, normalizedForm: String): LexemeEntity?

    /**
     * Stable-identity lookup used by the user-content restore: an export names a
     * lexeme by its UUID, never by the local row id.
     */
    @Query("SELECT * FROM lexemes WHERE externalUuid = :externalUuid LIMIT 1")
    suspend fun findByExternalUuid(externalUuid: String): LexemeEntity?

    /** Test seam: whole-table read, used by DAO/extraction tests only. */
    @Query("SELECT * FROM lexemes ORDER BY id ASC")
    suspend fun lexemes(): List<LexemeEntity>

    /**
     * T11.1 review-home read seam: every stored lexeme per language, grouped in
     * SQL so the UI never walks the whole lexeme table just to render a number.
     *
     * Since T11.7 this is no longer what the home shows (a stored lexeme is not
     * necessarily new); it stays as the raw "how many words does this language
     * have?" count that the due/new pair is derived from, and to keep the earlier
     * counts contract testable. It is a regular implementation of
     * `ReviewLexemeDataSource.observeLexemeCounts`, so it carries no
     * `@VisibleForTesting`: callers of the interface are entitled to it.
     */
    @Query(
        "SELECT language, COUNT(*) AS count FROM lexemes " +
            "WHERE language IN (:languages) GROUP BY language",
    )
    override fun observeLexemeCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>

    /**
     * Words of these languages whose Review State has come due at [now].
     *
     * Joins `review_states` rather than counting reviews: the append-only event
     * history records what happened, not when the lexeme is next expected. A
     * lexeme that was never reviewed has no state row and is therefore **not**
     * due — it is [observeNewCounts].
     */
    @Query(
        "SELECT l.language AS language, COUNT(*) AS count FROM lexemes l " +
            "JOIN review_states s ON s.lexemeId = l.id " +
        "LEFT JOIN user_lexeme_content c ON c.lexemeId = l.id " +
            "WHERE l.language IN (:languages) AND s.dueAt <= :now GROUP BY l.language",
    )
    override fun observeDueCounts(
        languages: List<String>,
        now: Long,
    ): Flow<List<LexemeCountByLanguage>>

    /**
     * Words of these languages that have never been reviewed (no state row).
     *
     * A LEFT JOIN with `IS NULL` rather than `NOT EXISTS`: Room's Flow
     * invalidation watches every table in the statement's FROM clause, so a new
     * state row (i.e. a word that just stopped being new) re-emits this count.
     */
    @Query(
        "SELECT l.language AS language, COUNT(*) AS count FROM lexemes l " +
            "LEFT JOIN review_states s ON s.lexemeId = l.id " +
        "LEFT JOIN user_lexeme_content c ON c.lexemeId = l.id " +
            "WHERE l.language IN (:languages) AND s.lexemeId IS NULL " +
            "AND COALESCE(c.familiarity, 'UNKNOWN') != 'KNOWN' " +
            "GROUP BY l.language",
    )
    override fun observeNewCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>

    /**
     * Stable review candidates: ordered by the `(language, normalizedForm)`
     * identity, never by the local auto-increment id alone.
     */
    @Query(
        "SELECT l.id AS lexemeId, l.language, l.normalizedForm FROM lexemes l " +
            "LEFT JOIN review_states s ON s.lexemeId = l.id " +
            "LEFT JOIN user_lexeme_content c ON c.lexemeId = l.id " +
            "WHERE l.language IN (:languages) AND " +
            "((s.lexemeId IS NULL AND COALESCE(c.familiarity, 'UNKNOWN') != 'KNOWN') OR s.dueAt <= :now) " +
            "ORDER BY l.language ASC, l.normalizedForm ASC, l.id ASC",
    )
    override fun observeLexemeEntries(
        languages: List<String>,
        now: Long,
    ): Flow<List<ReviewLexemeEntry>>

    @Query("SELECT * FROM occurrences WHERE lyricLineId = :lyricLineId ORDER BY utf16Start ASC")
    suspend fun occurrencesForLine(lyricLineId: Long): List<OccurrenceEntity>

    /** Test seam: whole-table read, used by DAO/extraction tests only. */
    @Query("SELECT * FROM occurrences ORDER BY id ASC")
    suspend fun occurrences(): List<OccurrenceEntity>

    /**
     * Ticket 11: extraction reads exactly one explicit version of one Song.
     * There is deliberately no unversioned or "active/newest" fallback read.
     */
    @Query(
        "SELECT * FROM lyric_lines WHERE trackId = :trackId AND versionUuid = :versionUuid " +
            "ORDER BY lineOrder ASC, id ASC",
    )
    suspend fun lyricLinesForVersion(trackId: Long, versionUuid: String): List<LyricLineEntity>

    /** True only while [versionUuid] is the Song's active version (owned by its state row). */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM track_lyric_state " +
            "WHERE trackId = :trackId AND activeVersionUuid = :versionUuid)",
    )
    suspend fun isVersionActive(trackId: Long, versionUuid: String): Boolean

    /** Counts how many of [lyricLineIds] really belong to the target Song version. */
    @Query(
        "SELECT COUNT(*) FROM lyric_lines WHERE trackId = :trackId " +
            "AND versionUuid = :versionUuid AND id IN (:lyricLineIds)",
    )
    suspend fun countLyricLinesInVersion(
        trackId: Long,
        versionUuid: String,
        lyricLineIds: List<Long>,
    ): Int

    /**
     * IGNORE (not ABORT) so a concurrent extraction that already inserted the
     * same `(language, normalizedForm)` head form cannot fail the run: the
     * caller re-reads the stored row instead. Returns `-1` on that conflict.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLexeme(lexeme: LexemeEntity): Long

    /**
     * Refreshes the dictionary-derived fields of an existing lexeme after a pack
     * upgrade. `externalUuid` and `createdAt` are identity/history and stay.
     */
    @Query(
        "UPDATE `lexemes` SET `displayForm` = :displayForm, `partOfSpeech` = :partOfSpeech, " +
            "`ipa` = :ipa, `reading` = :reading, `baseMeaning` = :baseMeaning, " +
            "`meaningSource` = :meaningSource " +
            "WHERE `id` = :lexemeId",
    )
    suspend fun refreshLexemeDictionaryFields(
        lexemeId: Long,
        displayForm: String,
        partOfSpeech: String?,
        ipa: String?,
        reading: String?,
        baseMeaning: String?,
        meaningSource: String?,
    )

    /** IGNORE keeps the unique occurrence identity authoritative across re-runs. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOccurrences(occurrences: List<OccurrenceEntity>): List<Long>

    /**
     * Persists one extraction run for exactly one Song version in a single Room
     * transaction: an existing `(language, normalizedForm)` lexeme is reused
     * (with its dictionary fields refreshed), a new one is inserted, and
     * duplicate occurrences are ignored.
     *
     * Ticket 11 guard: inside the same transaction the target must still be the
     * Song's active version and every occurrence must point at a line of that
     * exact version. A superseded, deleted or foreign target is rejected before
     * any lexeme or occurrence is written, so a late extraction can never leak
     * study work into another version. Returns how many occurrences were new.
     */
    @Transaction
    suspend fun upsertLexemesForVersion(
        trackId: Long,
        versionUuid: String,
        writes: List<LexemeWrite>,
    ): LexemeWriteOutcome {
        if (versionUuid.isBlank() || !isVersionActive(trackId, versionUuid)) {
            return LexemeWriteOutcome.Rejected(
                LexemeWriteRejectionReason.VERSION_NOT_ACTIVE,
            )
        }
        val lineIds = writes.flatMap { it.occurrences }.map { it.lyricLineId }.distinct()
        if (lineIds.isNotEmpty() &&
            countLyricLinesInVersion(trackId, versionUuid, lineIds) != lineIds.size
        ) {
            return LexemeWriteOutcome.Rejected(
                LexemeWriteRejectionReason.LINE_NOT_IN_VERSION,
            )
        }

        // A local helper keeps the conflict handling next to its only caller.
        // A reused row gets its dictionary fields refreshed, so a pack upgrade is
        // visible without re-importing songs; when the insert hits the unique
        // index (a concurrent run won the race) the stored row is re-read by key.
        suspend fun resolveLexemeId(lexeme: LexemeEntity): Long {
            val existing = findLexeme(lexeme.language, lexeme.normalizedForm)
            if (existing != null) {
                refreshLexemeDictionaryFields(
                    lexemeId = existing.lexemeId,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech,
                    ipa = lexeme.ipa,
                    reading = lexeme.reading,
                    baseMeaning = lexeme.baseMeaning,
                    meaningSource = lexeme.meaningSource,
                )
                return existing.lexemeId
            }
            val insertedId = insertLexeme(lexeme)
            if (insertedId > 0L) return insertedId
            return findLexeme(lexeme.language, lexeme.normalizedForm)?.lexemeId ?: 0L
        }

        var inserted = 0
        for (write in writes) {
            val lexemeId = resolveLexemeId(write.lexeme)
            if (write.occurrences.isEmpty()) continue
            // An unresolvable row is skipped instead of being written with a
            // dangling foreign key.
            if (lexemeId <= 0L) continue
            val rowIds = insertOccurrences(
                write.occurrences.map { it.copy(lexemeId = lexemeId) },
            )
            inserted += rowIds.count { it != -1L }
        }
        return LexemeWriteOutcome.Written(inserted)
    }
}
