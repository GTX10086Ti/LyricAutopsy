package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.lyricautopsy.app.model.SupportedLanguage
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
    /** Ticket 04: true for a learner-created entry; its saved columns are the creation snapshot. */
    @ColumnInfo(name = "learnerCreated") val learnerCreated: Boolean = false,
    /** Ticket 04: optional learner-written recall cue of a created entry. */
    @ColumnInfo(name = "recallCue") val recallCue: String? = null,
)

/**
 * Ticket 19 read-only snapshot row: one existing occurrence of an exact Lyric
 * version joined with its Lexeme. Used by the re-extraction preview; it never
 * participates in a write.
 */
data class OccurrenceSpanRow(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "baseMeaning") val baseMeaning: String?,
    @ColumnInfo(name = "legacySpanSlot") val legacySpanSlot: Long = 0L,
    /** Ticket 04: a manually chosen link is protected through re-extraction. */
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean = false,
)

/** One headword group that breaks the one-recognition-default invariant. */
data class RecognitionDefaultViolation(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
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

/**
 * Ticket 02: one ready language's tokenized first-pass result plus the
 * dictionary revision it was computed against. The pending row is consumed in
 * the same transaction as [writes].
 */
data class PendingInitialExtractionWrite(
    val language: String,
    val dictionaryRevision: Long,
    val writes: List<LexemeWrite>,
)

/** Why a pending first-pass transaction refused to commit; nothing was written. */
enum class PendingExtractionRejectionReason {
    VERSION_NOT_ACTIVE,
    INPUT_CHANGED,
    DICTIONARY_CHANGED,
    LINE_NOT_IN_VERSION,
}

/** Outcome of consuming pending first-pass rows together with their Occurrences. */
sealed interface PendingExtractionWriteOutcome {
    data class Applied(
        val newOccurrences: Int,
        val appliedLanguages: Set<String>,
    ) : PendingExtractionWriteOutcome

    data class Rejected(val reason: PendingExtractionRejectionReason) : PendingExtractionWriteOutcome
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
            "ll.versionUuid AS versionUuid, ll.lineKey AS lineKey, " +
            "l.learnerCreated AS learnerCreated, l.recallCue AS recallCue " +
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
            "ll.versionUuid AS versionUuid, ll.lineKey AS lineKey, " +
            "l.learnerCreated AS learnerCreated, l.recallCue AS recallCue " +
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
        "SELECT * FROM lexemes WHERE language = :language AND normalizedForm = :normalizedForm " +
            "AND recognitionDefault = 1 LIMIT 1",
    )
    suspend fun findDesignatedLexeme(language: String, normalizedForm: String): LexemeEntity?

    @Query(
        "SELECT * FROM lexemes WHERE language = :language AND normalizedForm = :normalizedForm " +
            "ORDER BY id ASC",
    )
    suspend fun lexemesForHeadword(language: String, normalizedForm: String): List<LexemeEntity>

    @Query("SELECT * FROM lexemes WHERE id = :id LIMIT 1")
    suspend fun lexemeById(id: Long): LexemeEntity?

    /**
     * The designated recognition default for a head form, or null when the group
     * has no lexeme at all. A missing default among existing peers is an
     * invariant failure; row order never picks a match.
     */
    suspend fun findLexeme(language: String, normalizedForm: String): LexemeEntity? {
        val designated = findDesignatedLexeme(language, normalizedForm)
        if (designated != null) return designated
        check(lexemesForHeadword(language, normalizedForm).isEmpty()) {
            "No recognition default for $language/$normalizedForm"
        }
        return null
    }

    /** Expect zero rows after migration, restore and each membership write. */
    @Query(
        "SELECT language, normalizedForm FROM lexemes " +
            "GROUP BY language, normalizedForm " +
            "HAVING SUM(CASE WHEN recognitionDefault = 1 THEN 1 ELSE 0 END) <> 1 " +
            "OR SUM(CASE WHEN recognitionDefault IS NOT NULL AND recognitionDefault <> 1 " +
            "THEN 1 ELSE 0 END) > 0",
    )
    suspend fun recognitionDefaultViolations(): List<RecognitionDefaultViolation>

    suspend fun checkRecognitionDefaultInvariant() {
        val violation = recognitionDefaultViolations().firstOrNull() ?: return
        error(
            "Recognition default invariant violated for " +
                "${violation.language}/${violation.normalizedForm}",
        )
    }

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
    /**
     * Ticket 13: "范围内" per language from the shared study projection —
     * distinct encountered Lexemes after saved scope and exceptions, including
     * mastered and future cards. An absent scope row means ALL, so every
     * stored lexeme is counted exactly as before.
     */
    @Query(com.lyricautopsy.app.study.StudyProjection.IN_SCOPE_COUNTS)
    override fun observeLexemeCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>

    /**
     * Words of these languages whose Review State has come due at [now] and
     * which are in the saved study scope (Ticket 13). An out-of-scope or
     * IGNORE card contributes nothing; a state due exactly at [now] counts.
     */
    @Query(com.lyricautopsy.app.study.StudyProjection.DUE_COUNTS)
    override fun observeDueCounts(
        languages: List<String>,
        now: Long,
    ): Flow<List<LexemeCountByLanguage>>

    /**
     * Words of these languages that are in the saved study scope, unmastered
     * and have never been reviewed (no Review State row). Hidden affects list
     * visibility only, never eligibility.
     */
    @Query(com.lyricautopsy.app.study.StudyProjection.NEW_COUNTS)
    override fun observeNewCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>

    /**
     * Stable review candidates from the same study projection: in-scope cards
     * that are new or due at [now], ordered by the `(language, normalizedForm)`
     * identity rather than by the local auto-increment id alone.
     */
    @Query(com.lyricautopsy.app.study.StudyProjection.QUEUE_ENTRIES)
    override fun observeLexemeEntries(
        languages: List<String>,
        now: Long,
    ): Flow<List<ReviewLexemeEntry>>

    @Query("SELECT * FROM occurrences WHERE lyricLineId = :lyricLineId ORDER BY utf16Start ASC, id ASC")
    suspend fun occurrencesForLine(lyricLineId: Long): List<OccurrenceEntity>

    /**
     * Ticket 19 preview snapshot: every stored occurrence of exactly one
     * version, joined with its Lexeme, ordered by line and span. Read-only;
     * the preview never writes through this projection. Kept as a default
     * method over existing reads so test doubles stay source-compatible.
     */
    @Query(
        """
        SELECT
            o.id AS occurrenceId,
            o.lexemeId AS lexemeId,
            o.lyricLineId AS lyricLineId,
            o.language AS language,
            o.surface AS surface,
            o.utf16Start AS utf16Start,
            o.utf16End AS utf16End,
            l.normalizedForm AS normalizedForm,
            l.reading AS reading,
            l.ipa AS ipa,
            l.baseMeaning AS baseMeaning,
            o.legacySpanSlot AS legacySpanSlot,
            o.manuallyAssigned AS manuallyAssigned
        FROM occurrences o
        INNER JOIN lyric_lines ll ON ll.id = o.lyricLineId
        INNER JOIN lexemes l ON l.id = o.lexemeId
        WHERE ll.trackId = :trackId AND ll.versionUuid = :versionUuid
        ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
        """,
    )
    suspend fun occurrenceSpanRowsForVersionQuery(
        trackId: Long,
        versionUuid: String,
    ): List<OccurrenceSpanRow>

    suspend fun occurrenceSpanRowsForVersion(
        trackId: Long,
        versionUuid: String,
    ): List<OccurrenceSpanRow> = occurrenceSpanRowsForVersionQuery(trackId, versionUuid)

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

    /** Ticket 02: pending first-pass languages for exactly one new Lyric version. */
    @Query(
        "SELECT language FROM pending_lexeme_extractions " +
            "WHERE versionUuid = :versionUuid ORDER BY language ASC",
    )
    suspend fun pendingExtractionLanguages(versionUuid: String): List<String>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM pending_lexeme_extractions " +
            "WHERE versionUuid = :versionUuid AND language = :language)",
    )
    suspend fun hasPendingExtraction(versionUuid: String, language: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingExtractions(pending: List<PendingLexemeExtractionEntity>)

    @Query(
        "DELETE FROM pending_lexeme_extractions " +
            "WHERE versionUuid = :versionUuid AND language = :language",
    )
    suspend fun deletePendingExtraction(versionUuid: String, language: String): Int

    /** Missing state means revision 0, the same default as an unset language. */
    @Query("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = :language LIMIT 1")
    suspend fun dictionaryRevisionFor(language: String): Long?

    /** Only imported dictionary heads are recognition candidates; memberships are not. */
    @Query("SELECT normalizedForm FROM vocabulary_entries WHERE language = :language ORDER BY normalizedForm ASC")
    suspend fun importedHeadwordsFor(language: String): List<String>

    /**
     * Ticket 04: learner-created headwords join built-in and imported heads as
     * recognition candidates for future songs; extracted rows are already
     * covered by the packs and are not repeated here.
     */
    @Query(
        "SELECT DISTINCT normalizedForm FROM lexemes WHERE language = :language " +
            "AND learnerCreated = 1 ORDER BY normalizedForm ASC",
    )
    suspend fun learnerCreatedHeadwordsFor(language: String): List<String>

    /**
     * Ticket 07: any lexeme may carry a learner-written recall cue, including
     * extracted same-headword peers. The write targets exactly one row id.
     */
    @Query("UPDATE lexemes SET recallCue = :cue WHERE id = :lexemeId")
    suspend fun updateRecallCue(lexemeId: Long, cue: String?): Int

    /**
     * Ticket 06: ordered imported senses for one K, observed for the effective
     * field overlay. Joining the parent entry keeps a head-only entry observed
     * too; removing the dictionary row removes its fallback immediately.
     */
    @Query(
        "SELECT s.partOfSpeech AS partOfSpeech, s.meaning AS meaning, " +
            "s.ipa AS ipa, s.reading AS reading " +
            "FROM vocabulary_senses AS s " +
            "INNER JOIN vocabulary_entries AS e " +
            "ON e.language = s.language AND e.normalizedForm = s.normalizedForm " +
            "WHERE s.language = :language AND s.normalizedForm = :normalizedForm " +
            "ORDER BY s.senseOrder ASC",
    )
    fun observeImportedSenseRows(
        language: String,
        normalizedForm: String,
    ): Flow<List<VocabularyImportedSenseRow>>

    /**
     * Ticket 12: imported group badges for one vocabulary head K. A read-only
     * join of memberships and group definitions; headers that were never placed
     * in a group show 暂无分组 in the UI.
     */
    @Query(
        "SELECT g.displayName FROM vocabulary_memberships AS m " +
            "INNER JOIN vocabulary_groups AS g " +
            "ON g.language = m.language AND g.groupKey = m.groupKey " +
            "WHERE m.language = :language AND m.normalizedForm = :normalizedForm " +
            "ORDER BY g.displayName ASC, g.groupKey ASC",
    )
    fun observeHeadwordGroups(
        language: String,
        normalizedForm: String,
    ): Flow<List<String>>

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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLexemeRow(lexeme: LexemeEntity): Long

    /**
     * Rejects the invalid marker 0 and requires the first lexeme of a group to
     * carry the designated default. IGNORE (not ABORT) keeps a concurrent or
     * duplicate designated default from crashing the run: the caller re-reads
     * the stored row instead. Returns `-1` on that conflict.
     */
    @Transaction
    suspend fun insertLexeme(lexeme: LexemeEntity): Long {
        val marker = lexeme.recognitionDefault
        require(marker == null || marker == 1) {
            "recognitionDefault must be 1 or NULL, was $marker"
        }
        if (marker == null) {
            require(lexemesForHeadword(lexeme.language, lexeme.normalizedForm).isNotEmpty()) {
                "First lexeme for ${lexeme.language}/${lexeme.normalizedForm} must be the default"
            }
        }
        return insertLexemeRow(lexeme)
    }

    /**
     * Refreshes the dictionary-derived fields of an extracted lexeme after a pack
     * upgrade. `externalUuid` and `createdAt` are identity/history and stay;
     * learner-created rows keep their confirmed creation snapshot.
     */
    @Query(
        "UPDATE `lexemes` SET `displayForm` = :displayForm, `partOfSpeech` = :partOfSpeech, " +
            "`ipa` = :ipa, `reading` = :reading, `baseMeaning` = :baseMeaning, " +
            "`meaningSource` = :meaningSource " +
            "WHERE `id` = :lexemeId AND `learnerCreated` = 0",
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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOccurrenceRows(occurrences: List<OccurrenceEntity>): List<Long>

    /**
     * Ordinary occurrence writes always use slot 0. A span group that contains
     * any legacy collision row is protected from automatic insertion, and the
     * unique span index rejects a new same-range row even for another lexeme.
     */
    @Transaction
    suspend fun insertOccurrences(occurrences: List<OccurrenceEntity>): List<Long> {
        if (occurrences.isEmpty()) return emptyList()
        occurrences.forEach { occurrence ->
            require(occurrence.legacySpanSlot == 0L) {
                "Only the v15 upgrade may allocate a legacy span slot"
            }
        }
        val protectedSpans = occurrences
            .map { Triple(it.lyricLineId, it.utf16Start, it.utf16End) }
            .distinct()
            .filter { (lineId, start, end) -> spanHasLegacySlot(lineId, start, end) }
            .toSet()
        val result = MutableList(occurrences.size) { -1L }
        val insertable = occurrences.indices.filter { index ->
            val occurrence = occurrences[index]
            Triple(occurrence.lyricLineId, occurrence.utf16Start, occurrence.utf16End) !in
                protectedSpans
        }
        if (insertable.isNotEmpty()) {
            val rowIds = insertOccurrenceRows(insertable.map { occurrences[it] })
            insertable.forEachIndexed { position, original -> result[original] = rowIds[position] }
        }
        return result
    }

    /** True when any row of this exact span is a protected legacy collision row. */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM occurrences WHERE lyricLineId = :lyricLineId " +
            "AND utf16Start = :utf16Start AND utf16End = :utf16End AND legacySpanSlot <> 0)",
    )
    suspend fun spanHasLegacySlot(lyricLineId: Long, utf16Start: Int, utf16End: Int): Boolean

    /** Every stored row of one exact span, including protected legacy slots. */
    @Query(
        "SELECT * FROM occurrences WHERE lyricLineId = :lyricLineId " +
            "AND utf16Start = :utf16Start AND utf16End = :utf16End " +
            "ORDER BY legacySpanSlot ASC, id ASC",
    )
    suspend fun occurrencesAtSpan(
        lyricLineId: Long,
        utf16Start: Int,
        utf16End: Int,
    ): List<OccurrenceEntity>

    /**
     * Ticket 20: removes only one confirmed obsolete occurrence. Its Lexeme and
     * learner records stay; clips are detached first by [PracticeClipDao].
     */
    @Query("DELETE FROM occurrences WHERE id = :occurrenceId")
    suspend fun deleteOccurrence(occurrenceId: Long): Int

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
        return LexemeWriteOutcome.Written(applyLexemeWrites(writes))
    }

    /**
     * Ticket 02: consumes outstanding first-pass work and persists its
     * Occurrences in one transaction. Inside the transaction it rechecks:
     * - the target version is still the Song's active owned version;
     * - the confirmed original lines are unchanged;
     * - each ready language still has its pending row and unchanged dictionary
     *   revision (a competing caller that consumed it is skipped without
     *   duplicating writes);
     * - occurrence spans and languages remain valid for those lines.
     *
     * A rejected transaction writes nothing and deletes no pending row, so a
     * retry sees the same outstanding work. On success every consumed language
     * deletes its pending row in this same transaction, even with zero hits.
     */
    @Transaction
    suspend fun applyPendingLexemeExtractions(
        trackId: Long,
        versionUuid: String,
        expectedLines: List<LyricLineEntity>,
        batches: List<PendingInitialExtractionWrite>,
    ): PendingExtractionWriteOutcome {
        if (versionUuid.isBlank() || !isVersionActive(trackId, versionUuid)) {
            return PendingExtractionWriteOutcome.Rejected(
                PendingExtractionRejectionReason.VERSION_NOT_ACTIVE,
            )
        }
        if (lyricLinesForVersion(trackId, versionUuid) != expectedLines) {
            return PendingExtractionWriteOutcome.Rejected(
                PendingExtractionRejectionReason.INPUT_CHANGED,
            )
        }
        val linesById = expectedLines.associateBy { it.lyricLineId }
        val applicable = mutableListOf<PendingInitialExtractionWrite>()
        for (batch in batches) {
            // A competing caller may already have consumed this language.
            if (!hasPendingExtraction(versionUuid, batch.language)) continue
            if ((dictionaryRevisionFor(batch.language) ?: 0L) != batch.dictionaryRevision) {
                return PendingExtractionWriteOutcome.Rejected(
                    PendingExtractionRejectionReason.DICTIONARY_CHANGED,
                )
            }
            if (!batch.writesMatchLines(linesById)) {
                return PendingExtractionWriteOutcome.Rejected(
                    PendingExtractionRejectionReason.INPUT_CHANGED,
                )
            }
            applicable += batch
        }
        if (applicable.isEmpty()) {
            return PendingExtractionWriteOutcome.Applied(0, emptySet())
        }
        val lineIds = applicable
            .flatMap { batch -> batch.writes.flatMap { it.occurrences } }
            .map { it.lyricLineId }
            .distinct()
        if (lineIds.isNotEmpty() &&
            countLyricLinesInVersion(trackId, versionUuid, lineIds) != lineIds.size
        ) {
            return PendingExtractionWriteOutcome.Rejected(
                PendingExtractionRejectionReason.LINE_NOT_IN_VERSION,
            )
        }
        var inserted = 0
        val appliedLanguages = mutableSetOf<String>()
        for (batch in applicable) {
            inserted += applyLexemeWrites(batch.writes)
            deletePendingExtraction(versionUuid, batch.language)
            appliedLanguages += batch.language
        }
        return PendingExtractionWriteOutcome.Applied(inserted, appliedLanguages)
    }
}

/**
 * Shared write body for both explicit extraction and the transactional pending
 * pass: reuse the designated recognition default for `(language, normalizedForm)`,
 * insert a new default lexeme when the group is absent, and insert occurrences
 * with unique-span semantics.
 *
 * A null incoming dictionary field never clears a stored value: imported and
 * built-in data stay separated and a weaker refresh cannot erase what an
 * earlier run stored.
 */
private suspend fun LexemeDao.applyLexemeWrites(writes: List<LexemeWrite>): Int {
    suspend fun resolveLexeme(lexeme: LexemeEntity): Pair<Long, Boolean> {
        val existing = findLexeme(lexeme.language, lexeme.normalizedForm)
        if (existing != null) {
            if (!existing.learnerCreated) {
                refreshLexemeDictionaryFields(
                    lexemeId = existing.lexemeId,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech ?: existing.partOfSpeech,
                    ipa = lexeme.ipa ?: existing.ipa,
                    reading = lexeme.reading ?: existing.reading,
                    baseMeaning = lexeme.baseMeaning ?: existing.baseMeaning,
                    meaningSource = if (lexeme.baseMeaning != null) {
                        lexeme.meaningSource ?: existing.meaningSource
                    } else {
                        existing.meaningSource
                    },
                )
            }
            return existing.lexemeId to existing.learnerCreated
        }
        val insertedId = insertLexeme(
            lexeme.copy(learnerCreated = false, recognitionDefault = 1),
        )
        if (insertedId > 0L) return insertedId to false
        val fallback = findLexeme(lexeme.language, lexeme.normalizedForm)
        return (fallback?.lexemeId ?: 0L) to (fallback?.learnerCreated == true)
    }

    var inserted = 0
    for (write in writes) {
        val (lexemeId, learnerCreated) = resolveLexeme(write.lexeme)
        if (write.occurrences.isEmpty()) continue
        // An unresolvable row is skipped instead of being written with a
        // dangling foreign key.
        if (lexemeId <= 0L) continue
        // A learner-created entry has no dictionary gloss; its occurrences never
        // carry a copied dictionary meaning that could outrank the saved value.
        val occurrences = if (learnerCreated) {
            write.occurrences.map {
                it.copy(lexemeId = lexemeId, contextualMeaning = null, provenance = null)
            }
        } else {
            write.occurrences.map { it.copy(lexemeId = lexemeId) }
        }
        val rowIds = insertOccurrences(occurrences)
        inserted += rowIds.count { it != -1L }
    }
    return inserted
}

private fun PendingInitialExtractionWrite.writesMatchLines(
    linesById: Map<Long, LyricLineEntity>,
): Boolean {
    for (write in writes) {
        if (write.lexeme.language != language) return false
        for (occurrence in write.occurrences) {
            val line = linesById[occurrence.lyricLineId] ?: return false
            if (SupportedLanguage.fromTag(line.language)?.tag != language) return false
            if (occurrence.language != language) return false
            if (occurrence.utf16Start < 0 ||
                occurrence.utf16End <= occurrence.utf16Start ||
                occurrence.utf16End > line.normalizedText.length
            ) {
                return false
            }
            if (line.normalizedText.substring(occurrence.utf16Start, occurrence.utf16End) != occurrence.surface) {
                return false
            }
        }
    }
    return true
}
