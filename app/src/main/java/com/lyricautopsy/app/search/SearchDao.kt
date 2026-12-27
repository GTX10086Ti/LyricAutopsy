package com.lyricautopsy.app.search

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Flat projection of a song title hit; the id is enough to reopen its library context. */
data class TrackHit(
    @ColumnInfo(name = "trackId") val trackId: Long,
    val title: String?,
    val artist: String?,
)

/**
 * Flat projection of one lyric line. Search reads the normalized original
 * only; the raw bilingual source row and display translations never become
 * search hits or snippets.
 */
data class LyricLineHit(
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "trackTitle") val trackTitle: String?,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "text") val text: String,
)

/**
 * Flat projection of one lexeme plus its first context. `trackId`, `lyricLineId`
 * and `surface` come from one correlated subquery restricted to occurrences in
 * each Song's active version and ordered by line, offset and occurrence id, so
 * the hit lands on that active context. When the lexeme has no active
 * occurrence, the sentinels `trackId = 0`, `lyricLineId = 0` and an empty
 * `surface` mean "no current context": navigation must not open Song 0 or a
 * line owned by an inactive version.
 *
 * `meaning` is the displayed meaning: a user MEANING override replaces the
 * dictionary gloss for presentation only; `lexemes.baseMeaning` is never read
 * with a write and never modified here.
 */
data class LexemeHit(
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "lemma") val lemma: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "meaning") val meaning: String?,
    /** Ticket 12: language of the headword; the vocabulary identity is (language, lemma). */
    @ColumnInfo(name = "language") val language: String = "en",
    /**
     * Ticket 12: distinct Songs (not Occurrences) whose active Lyric version
     * contains at least one Occurrence of this Lexeme. Zero means no current
     * lyric context; the active-first search partition reads this value.
     */
    @ColumnInfo(name = "songCount") val songCount: Int = 0,
)

/**
 * Ticket 12: one imported dictionary head that matched local search. The
 * identity is (language, normalizedForm); [lexemeId] is null for a
 * dictionary-only head and non-null once the same K has a learning record.
 * Effective display fields resolve correction -> built-in -> imported here
 * without promoting imported values into the lexeme columns.
 */
data class DictionaryHit(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long?,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "meaning") val meaning: String?,
    @ColumnInfo(name = "songCount") val songCount: Int = 0,
)

/**
 * Flat projection of one user-content hit. [isTag] is 0 for a note and 1 for a
 * tag, letting one query cover both user-owned tables without a nested object.
 */
data class UserContentHit(
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "lemma") val lemma: String,
    @ColumnInfo(name = "content") val content: String,
    @ColumnInfo(name = "isTag") val isTag: Int,
    @ColumnInfo(name = "tagId") val tagId: Long? = null,
)

/**
 * Read-only local search. There is no FTS table, no network client and no write
 * statement: every projection is a plain Room query over the existing schema.
 *
 * All text comparisons use bound parameters with `ESCAPE '\'`, so `%`, `_` and
 * `\` in a learner's query stay literal. Japanese readings match either the
 * normalized query or its katakana-folded form. Grammar hints are intentionally
 * absent: no Grammar Pack table exists before T13/T14.
 */
@Dao
interface SearchDao {
    @Query(
        """
        SELECT id AS trackId, title, artist
        FROM tracks
        WHERE title LIKE :pattern ESCAPE '\'
           OR artist LIKE :pattern ESCAPE '\'
        ORDER BY id ASC
        """,
    )
    fun observeTrackHits(pattern: String): Flow<List<TrackHit>>

    /**
     * Ticket 12: lyric hits read only each Song's active version. The state
     * join happens before the match, ordering and any limit/pagination, and
     * only `normalizedText` (the plain original) is searched — never the raw
     * bilingual source row or a translation.
     */
    @Query(
        """
        SELECT ll.id AS lyricLineId, ll.trackId AS trackId, t.title AS trackTitle,
               ll.lineOrder AS lineOrder, ll.normalizedText AS text
        FROM lyric_lines ll
        JOIN tracks t ON t.id = ll.trackId
        JOIN track_lyric_state s
          ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
        WHERE ll.normalizedText LIKE :pattern ESCAPE '\'
        ORDER BY ll.trackId ASC, ll.lineOrder ASC, ll.id ASC
        """,
    )
    fun observeLyricLineHits(pattern: String): Flow<List<LyricLineHit>>

    /**
     * Ticket 12: every first-hit subquery (track, line, surface) reads only
     * occurrences of each Song's active version, and the surface OR branch
     * matches only active surfaces. The outer occurrence gate is deliberately
     * absent: a global headword, reading, dictionary gloss or user override
     * stays findable even when its last active example disappeared. With no
     * active occurrence the sentinels are `trackId = 0`, `lyricLineId = 0` and
     * an empty `surface`, which navigation treats as "no Song context".
     */
    @Query(
        """
        SELECT l.id AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS lyricLineId,
               COALESCE((
                 SELECT o.surface FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), '') AS surface,
               l.normalizedForm AS lemma,
               l.displayForm AS displayForm,
               l.language AS language,
               CASE WHEN l.language = 'ja' THEN COALESCE((
                 SELECT v.value FROM user_overrides v
                 WHERE v.lexemeId = l.id AND v.field = 'READING'
                 ORDER BY v.overrideId DESC LIMIT 1
               ), NULLIF(TRIM(l.reading), ''), CASE WHEN l.learnerCreated = 0 THEN (
                 SELECT s.reading FROM vocabulary_senses s
                 WHERE s.language = l.language AND s.normalizedForm = l.normalizedForm
                   AND s.reading IS NOT NULL AND TRIM(s.reading) <> ''
                 ORDER BY s.senseOrder ASC LIMIT 1
               ) END) ELSE l.reading END AS reading,
               COALESCE((
                 SELECT v.value FROM user_overrides v
                 WHERE v.lexemeId = l.id AND v.field = 'MEANING'
                 ORDER BY v.overrideId DESC LIMIT 1
               ), NULLIF(TRIM(l.baseMeaning), ''), CASE WHEN l.learnerCreated = 0 THEN (
                 SELECT s.meaning FROM vocabulary_senses s
                 WHERE s.language = l.language AND s.normalizedForm = l.normalizedForm
                   AND s.meaning IS NOT NULL AND TRIM(s.meaning) <> ''
                 ORDER BY s.senseOrder ASC LIMIT 1
               ) END) AS meaning,
               COALESCE((
                 SELECT COUNT(DISTINCT ll.trackId) FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
               ), 0) AS songCount
        FROM lexemes l
        WHERE (
                l.normalizedForm LIKE :pattern ESCAPE '\'
             OR l.displayForm LIKE :pattern ESCAPE '\'
             OR COALESCE((
                  SELECT v.value FROM user_overrides v
                  WHERE v.lexemeId = l.id AND v.field = 'READING'
                  ORDER BY v.overrideId DESC LIMIT 1
                ), l.reading) LIKE :pattern ESCAPE '\'
             OR COALESCE((
                  SELECT v.value FROM user_overrides v
                  WHERE v.lexemeId = l.id AND v.field = 'READING'
                  ORDER BY v.overrideId DESC LIMIT 1
                ), l.reading) LIKE :foldedPattern ESCAPE '\'
             OR COALESCE((
                  SELECT v.value FROM user_overrides v
                  WHERE v.lexemeId = l.id AND v.field = 'IPA'
                  ORDER BY v.overrideId DESC LIMIT 1
                ), l.ipa) LIKE :pattern ESCAPE '\'
             OR l.baseMeaning LIKE :pattern ESCAPE '\'
             OR COALESCE((
                  SELECT v.value FROM user_overrides v
                  WHERE v.lexemeId = l.id AND v.field = 'MEANING'
                  ORDER BY v.overrideId DESC LIMIT 1
                ), l.baseMeaning) LIKE :pattern ESCAPE '\'
             OR EXISTS (
                  SELECT 1 FROM occurrences o
                  JOIN lyric_lines ll ON ll.id = o.lyricLineId
                  JOIN track_lyric_state s
                    ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                  WHERE o.lexemeId = l.id AND o.surface LIKE :pattern ESCAPE '\'
                )
          )
        ORDER BY l.id ASC
        """,
    )
    fun observeLexemeHits(
        pattern: String,
        foldedPattern: String,
    ): Flow<List<LexemeHit>>

    /**
     * Ticket 12: imported dictionary matches across both languages. Headword
     * prefix candidates use the indexed folded `searchKey` range; existing
     * spelling, reading and meaning matches stay available through LIKE. One
     * row per (language, normalizedForm); a LEFT JOIN finds an existing
     * learning record and its active context without creating one. Senses are
     * never loaded in bulk: only the first nonblank value per effective field
     * is projected.
     */
    @Query(
        """
        SELECT e.language AS language,
               e.normalizedForm AS normalizedForm,
               CASE WHEN l.id IS NOT NULL AND TRIM(COALESCE(l.displayForm, '')) <> ''
                    THEN l.displayForm ELSE e.displayForm END AS displayForm,
               l.id AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS lyricLineId,
               COALESCE((
                 SELECT o.surface FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), '') AS surface,
               CASE WHEN e.language = 'ja' THEN COALESCE((
                 SELECT v.value FROM user_overrides v
                 WHERE v.lexemeId = l.id AND v.field = 'READING'
                 ORDER BY v.overrideId DESC LIMIT 1
               ), NULLIF(TRIM(l.reading), ''), CASE WHEN l.id IS NULL OR l.learnerCreated = 0 THEN (
                 SELECT s.reading FROM vocabulary_senses s
                 WHERE s.language = e.language AND s.normalizedForm = e.normalizedForm
                   AND s.reading IS NOT NULL AND TRIM(s.reading) <> ''
                 ORDER BY s.senseOrder ASC LIMIT 1
               ) END) ELSE l.reading END AS reading,
               COALESCE((
                 SELECT v.value FROM user_overrides v
                 WHERE v.lexemeId = l.id AND v.field = 'MEANING'
                 ORDER BY v.overrideId DESC LIMIT 1
               ), NULLIF(TRIM(l.baseMeaning), ''), CASE WHEN l.id IS NULL OR l.learnerCreated = 0 THEN (
                 SELECT s.meaning FROM vocabulary_senses s
                 WHERE s.language = e.language AND s.normalizedForm = e.normalizedForm
                   AND s.meaning IS NOT NULL AND TRIM(s.meaning) <> ''
                 ORDER BY s.senseOrder ASC LIMIT 1
               ) END) AS meaning,
               COALESCE((
                 SELECT COUNT(DISTINCT ll.trackId) FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = l.id
               ), 0) AS songCount
        FROM (
          SELECT e.language, e.normalizedForm, e.displayForm FROM vocabulary_entries e
          WHERE e.language = 'en' AND e.searchKey >= :enPrefix
            AND (:enUpper IS NULL OR e.searchKey < :enUpper)
          UNION
          SELECT e.language, e.normalizedForm, e.displayForm FROM vocabulary_entries e
          WHERE e.language = 'ja' AND e.searchKey >= :jaPrefix
            AND (:jaUpper IS NULL OR e.searchKey < :jaUpper)
          UNION
          SELECT e.language, e.normalizedForm, e.displayForm FROM vocabulary_entries e
          WHERE e.displayForm LIKE :pattern ESCAPE '\'
             OR e.normalizedForm LIKE :pattern ESCAPE '\'
          UNION
          SELECT e.language, e.normalizedForm, e.displayForm FROM vocabulary_entries e
          WHERE EXISTS (
            SELECT 1 FROM vocabulary_senses s
            WHERE s.language = e.language AND s.normalizedForm = e.normalizedForm
              AND (s.meaning LIKE :pattern ESCAPE '\'
                OR s.reading LIKE :pattern ESCAPE '\'
                OR s.reading LIKE :foldedPattern ESCAPE '\'
                OR s.ipa LIKE :pattern ESCAPE '\')
          )
        ) AS e
        LEFT JOIN lexemes l
          ON l.language = e.language AND l.normalizedForm = e.normalizedForm
          AND l.recognitionDefault = 1
        ORDER BY e.language ASC, e.normalizedForm ASC
        """,
    )
    fun observeDictionaryHits(
        enPrefix: String,
        enUpper: String?,
        jaPrefix: String,
        jaUpper: String?,
        pattern: String,
        foldedPattern: String,
    ): Flow<List<DictionaryHit>>

    /**
     * Ticket 12: notes and tags are global learner data, so they remain
     * findable even when their Lexeme has no active occurrence (and therefore
     * no Song context). Their first-hit subqueries still read only active
     * occurrences; `trackId = 0` / `lyricLineId = 0` mean "no current context".
     */
    @Query(
        """
        SELECT u.lexemeId AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = u.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = u.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS lyricLineId,
               l.normalizedForm AS lemma,
               COALESCE(u.note, '') AS content,
               0 AS isTag,
               NULL AS tagId
        FROM user_lexeme_content u
        JOIN lexemes l ON l.id = u.lexemeId
        WHERE COALESCE(u.note, '') LIKE :pattern ESCAPE '\'
        UNION ALL
        SELECT lt.lexemeId AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = lt.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 JOIN track_lyric_state s
                   ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid
                 WHERE o.lexemeId = lt.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS lyricLineId,
               l.normalizedForm AS lemma,
               t.name AS content,
               1 AS isTag,
               lt.tagId AS tagId
        FROM lexeme_tags lt
        JOIN tags t ON t.tagId = lt.tagId
        JOIN lexemes l ON l.id = lt.lexemeId
        WHERE t.name LIKE :pattern ESCAPE '\'
        ORDER BY lexemeId ASC, isTag ASC, content ASC
        """,
    )
    fun observeUserContentHits(pattern: String): Flow<List<UserContentHit>>
}
