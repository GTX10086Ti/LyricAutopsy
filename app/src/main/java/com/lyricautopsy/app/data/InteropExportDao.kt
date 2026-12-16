package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.lyricautopsy.app.interop.InteropExportSnapshot
import com.lyricautopsy.app.review.ReviewLexemeContext

/**
 * T18's read-only, one-shot export seam. It is a **new DAO**, not a change to
 * any existing entity, query signature or schema: the interop export needs a
 * whole-library snapshot, while the existing DAOs expose per-track Flows or
 * `@VisibleForTesting` whole-table reads that a production export must not use.
 *
 * All four reads run in one Room transaction so the flat rows describe one
 * consistent point in time; the export itself never writes.
 */
@Dao
interface InteropExportDao {
    @Query("SELECT * FROM lexemes ORDER BY language ASC, normalizedForm ASC, externalUuid ASC, id ASC")
    suspend fun lexemes(): List<LexemeEntity>

    /**
     * Every occurrence's cross-song context, with the same projection and stable
     * order rule as T12's `observeLexemeContexts`, but without its lexeme filter.
     *
     * Unlike `observeLexemeContexts` (active version only per Song since Ticket
     * 11), the export still covers occurrences of all versions: it is a whole
     * library backup, not a reading surface. Narrowing or annotating the export
     * for versions is left to T12/T18.
     *
     * Ticket 29 raw LRC evidence (`lineRawText`, `lineRawStartMs`,
     * `lineRawEndMs`, `lineInlineTimingMs`, `lineTimingSource`) travels with the
     * projection: an interop/backup consumer must be able to recover the same
     * timed words as song detail, so the raw and normalized layers both cross
     * this seam instead of being dropped and silently re-derived.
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
            "t.id AS trackId, t.title AS trackTitle, ll.versionUuid AS versionUuid " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN tracks t ON t.id = ll.trackId " +
            "ORDER BY l.language ASC, t.id ASC, ll.lineOrder ASC, " +
            "o.utf16Start ASC, o.id ASC",
    )
    suspend fun contexts(): List<ReviewLexemeContext>

    @Query("SELECT * FROM review_states ORDER BY lexemeId ASC")
    suspend fun states(): List<ReviewStateEntity>

    @Query("SELECT * FROM review_events ORDER BY lexemeId ASC, occurredAt ASC, id ASC")
    suspend fun events(): List<ReviewEventEntity>

    @Transaction
    suspend fun snapshot(): InteropExportSnapshot = InteropExportSnapshot(
        lexemes = lexemes(),
        contexts = contexts(),
        states = states(),
        events = events(),
    )
}
