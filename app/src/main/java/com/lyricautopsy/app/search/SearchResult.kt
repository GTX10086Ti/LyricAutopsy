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
 * Every hit owns a [trackId]. Lyrics additionally carry the line; lexemes,
 * notes and tags carry the lexeme and its first context line, so "打开" can
 * land directly on the original sentence instead of a bare dictionary entry.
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
