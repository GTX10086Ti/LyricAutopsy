package com.lyricautopsy.app.search

import com.lyricautopsy.app.library.dictionaryPronunciationTagSuffix

/**
 * Searchable content types. The labels are the Chinese badges shown on every
 * result card; Grammar Pack hints are deliberately absent until T13/T14 create
 * a Grammar Pack table (there is nothing local to search today).
 */
enum class SearchResultKind(val label: String) {
    TRACK("歌曲"),
    LYRIC_LINE("歌词"),
    LEXEME("词条"),
    NOTE("笔记"),
    TAG("标签"),
    ;
}

/**
 * One flat search hit with everything the UI needs to return to its context.
 *
 * TRACK and LYRIC_LINE hits always own a real [trackId]. LEXEME, NOTE and TAG
 * hits carry the real [trackId] of their first active occurrence when one
 * exists; a global hit whose Lexeme has no occurrence in any Song's active
 * version uses the `trackId = 0` sentinel instead (no Song to open).
 */
data class SearchResult(
    val kind: SearchResultKind,
    val title: String,
    val detail: String,
    val trackId: Long,
    val lyricLineId: Long? = null,
    val lexemeId: Long? = null,
    val tagId: Long? = null,
    /** Ticket 12: vocabulary identity (language, normalized Headword) when kind is LEXEME. */
    val language: String? = null,
    val normalizedForm: String? = null,
    val displayForm: String? = null,
    /** Ticket 12: distinct Songs with an active occurrence; 0 means 无歌曲. */
    val songCount: Int = 0,
    /** Ticket 20: effective written reading for pronunciation resolution. */
    val reading: String? = null,
    /** Ticket 25: flagged dictionary-only row whose source dictionary head is gone. */
    val sourceRemoved: Boolean = false,
) {
    /** Stable tag suffix for a result card; lexemes win over their context line. */
    val resultId: Long get() = lexemeId ?: lyricLineId ?: trackId

    /**
     * Unique identity for the LazyColumn key and test tags. One lexeme can carry
     * several matching tags, so TAG results fall back to the tag id to avoid
     * duplicate keys.
     */
    val uniqueId: Long get() = if (kind == SearchResultKind.TAG) tagId ?: resultId else resultId

    /** Ticket 12: a dictionary-only head has no Lexeme, Tag or Song id, so use K. */
    val isDictionaryOnly: Boolean
        get() = kind == SearchResultKind.LEXEME &&
            lexemeId == null &&
            !language.isNullOrBlank() &&
            !normalizedForm.isNullOrBlank()

    /** Stable per-list key/test-tag suffix; existing ids stay unchanged. */
    val cardId: String
        get() = if (isDictionaryOnly) "dict_${language}_${normalizedForm}" else uniqueId.toString()

    /**
     * Ticket 12: Songs counted for the visible context label. Older callers
     * that only supplied a real trackId keep showing one contextual Song.
     */
    val activeSongCount: Int
        get() = if (kind == SearchResultKind.LEXEME) {
            songCount.coerceAtLeast(if (trackId > 0L) 1 else 0)
        } else {
            0
        }

    /** Ticket 20: test-tag suffix shared with song-card speakers. */
    val pronunciationTagSuffix: Long
        get() = lexemeId ?: dictionaryPronunciationTagSuffix(
            language ?: "",
            normalizedForm ?: cardId,
        )

    val hasActiveLyricContext: Boolean
        get() = kind == SearchResultKind.LEXEME && activeSongCount > 0
}

/**
 * Where "打开" on a search result is allowed to go.
 *
 * A Lexeme, note or tag is global learner data: it stays searchable after the
 * last active lyric example disappears, and its row then carries the
 * `trackId = 0` sentinel (and no real line). That result has no Song to open,
 * so navigation must not jump to Song id 0 or to a line owned by an inactive
 * version — it stays on search with an explanation instead.
 */
sealed interface SearchOpenTarget {
    data class TrackContext(
        val trackId: Long,
        val title: String?,
        val initialLineId: Long?,
        val initialLexemeId: Long?,
    ) : SearchOpenTarget

    data object NoCurrentContext : SearchOpenTarget

    /**
     * Ticket 12: a dictionary-only vocabulary head opens read-only 词条详情
     * keyed by K (language + normalized Headword), never a Song or a lexeme id.
     */
    data class DictionaryEntry(
        val language: String,
        val normalizedForm: String,
        val displayForm: String,
    ) : SearchOpenTarget
}

/** Message shown when a matched global lexeme has no current Song context. */
const val SEARCH_NO_CURRENT_CONTEXT_MESSAGE =
    "该词条当前没有出现在任何歌曲的当前版本中，可在复习中继续查看。"

/** Pure routing rule for one search result, independent of Compose or Room. */
fun searchOpenTarget(result: SearchResult): SearchOpenTarget {
    if (result.isDictionaryOnly) {
        return SearchOpenTarget.DictionaryEntry(
            language = requireNotNull(result.language),
            normalizedForm = requireNotNull(result.normalizedForm),
            displayForm = result.displayForm?.takeIf(String::isNotBlank)
                ?: result.title.takeIf(String::isNotBlank)
                ?: requireNotNull(result.normalizedForm),
        )
    }
    if (result.trackId <= 0L) {
        return SearchOpenTarget.NoCurrentContext
    }
    return SearchOpenTarget.TrackContext(
        trackId = result.trackId,
        title = result.title.takeIf { result.kind == SearchResultKind.TRACK },
        initialLineId = result.lyricLineId?.takeIf { it > 0L },
        initialLexemeId = result.lexemeId?.takeIf { it > 0L },
    )
}
