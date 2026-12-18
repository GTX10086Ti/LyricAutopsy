package com.lyricautopsy.app.search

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
) {
    /** Stable tag suffix for a result card; lexemes win over their context line. */
    val resultId: Long get() = lexemeId ?: lyricLineId ?: trackId

    /**
     * Unique identity for the LazyColumn key and test tags. One lexeme can carry
     * several matching tags, so TAG results fall back to the tag id to avoid
     * duplicate keys.
     */
    val uniqueId: Long get() = if (kind == SearchResultKind.TAG) tagId ?: resultId else resultId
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
}

/** Message shown when a matched global lexeme has no current Song context. */
const val SEARCH_NO_CURRENT_CONTEXT_MESSAGE =
    "该词条当前没有出现在任何歌曲的当前版本中，可在复习中继续查看。"

/** Pure routing rule for one search result, independent of Compose or Room. */
fun searchOpenTarget(result: SearchResult): SearchOpenTarget {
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
