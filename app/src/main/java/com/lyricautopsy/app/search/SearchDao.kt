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

/** Flat projection of one lyric line; both display layers are searched. */
data class LyricLineHit(
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "trackTitle") val trackTitle: String?,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "rawText") val rawText: String,
)

/**
 * Flat projection of one lexeme plus its first context. `trackId`, `lyricLineId`
 * and `surface` come from one correlated subquery ordered by line, offset and
 * occurrence id, so the result always reopens the same original sentence.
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
 * statement: every projection is a plain Room query over the existing v7 schema.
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

    @Query(
        """
        SELECT ll.id AS lyricLineId, ll.trackId AS trackId, t.title AS trackTitle,
               ll.lineOrder AS lineOrder, ll.normalizedText AS text,
               ll.rawText AS rawText
        FROM lyric_lines ll
        JOIN tracks t ON t.id = ll.trackId
        WHERE ll.normalizedText LIKE :pattern ESCAPE '\'
           OR ll.rawText LIKE :pattern ESCAPE '\'
        ORDER BY ll.trackId ASC, ll.lineOrder ASC, ll.id ASC
        """,
    )
    fun observeLyricLineHits(pattern: String): Flow<List<LyricLineHit>>

    @Query(
        """
        SELECT l.id AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS lyricLineId,
               COALESCE((
                 SELECT o.surface FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 WHERE o.lexemeId = l.id
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), '') AS surface,
               l.normalizedForm AS lemma,
               l.displayForm AS displayForm,
               l.reading AS reading,
               COALESCE((
                 SELECT v.value FROM user_overrides v
                 WHERE v.lexemeId = l.id AND v.field = 'MEANING'
                 ORDER BY v.overrideId DESC LIMIT 1
               ), l.baseMeaning) AS meaning
        FROM lexemes l
        WHERE EXISTS (
                SELECT 1 FROM occurrences o
                JOIN lyric_lines ll ON ll.id = o.lyricLineId
                WHERE o.lexemeId = l.id
              )
          AND (
                l.normalizedForm LIKE :pattern ESCAPE '\'
             OR l.displayForm LIKE :pattern ESCAPE '\'
             OR l.reading LIKE :pattern ESCAPE '\'
             OR l.reading LIKE :foldedPattern ESCAPE '\'
             OR l.baseMeaning LIKE :pattern ESCAPE '\'
             OR COALESCE((
                  SELECT v.value FROM user_overrides v
                  WHERE v.lexemeId = l.id AND v.field = 'MEANING'
                  ORDER BY v.overrideId DESC LIMIT 1
                ), l.baseMeaning) LIKE :pattern ESCAPE '\'
             OR EXISTS (
                  SELECT 1 FROM occurrences o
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

    @Query(
        """
        SELECT u.lexemeId AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 WHERE o.lexemeId = u.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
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
          AND EXISTS (
                SELECT 1 FROM occurrences o
                JOIN lyric_lines ll ON ll.id = o.lyricLineId
                WHERE o.lexemeId = u.lexemeId
              )
        UNION ALL
        SELECT lt.lexemeId AS lexemeId,
               COALESCE((
                 SELECT ll.trackId FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
                 WHERE o.lexemeId = lt.lexemeId
                 ORDER BY ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
                 LIMIT 1
               ), 0) AS trackId,
               COALESCE((
                 SELECT ll.id FROM occurrences o
                 JOIN lyric_lines ll ON ll.id = o.lyricLineId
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
          AND EXISTS (
                SELECT 1 FROM occurrences o
                JOIN lyric_lines ll ON ll.id = o.lyricLineId
                WHERE o.lexemeId = lt.lexemeId
              )
        ORDER BY lexemeId ASC, isTag ASC, content ASC
        """,
    )
    fun observeUserContentHits(pattern: String): Flow<List<UserContentHit>>
}
