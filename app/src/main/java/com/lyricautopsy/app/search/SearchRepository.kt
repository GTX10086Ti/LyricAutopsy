package com.lyricautopsy.app.search

import com.lyricautopsy.app.search.SearchResultKind.LEXEME
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.NOTE
import com.lyricautopsy.app.search.SearchResultKind.TAG
import com.lyricautopsy.app.search.SearchResultKind.TRACK
import com.lyricautopsy.app.library.SongDisplayName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject

/** Local-only search seam; the UI never touches Room or any remote client. */
interface SearchRepository {
    fun search(query: String): Flow<List<SearchResult>>
}

/** How well a hit matched: exact outranks prefix, prefix outranks containment. */
enum class SearchMatchRank {
    EXACT,
    PREFIX,
    CONTAINS,
    ;
}

/** A result plus the rank computed from the normalized query and matched fields. */
data class SearchHit(
    val result: SearchResult,
    val match: SearchMatchRank,
)

/**
 * Deterministic ordering: match quality, content type, then title length and
 * stable id. Pure so the ranking contract can be tested without Room.
 */
fun rankResults(hits: List<SearchHit>): List<SearchResult> = hits
    .sortedWith(
        compareBy<SearchHit> { it.match.ordinal }
            .thenBy { it.result.kind.ordinal }
            .thenBy { it.result.title.length }
            .thenBy { it.result.title }
            .thenBy { it.result.resultId },
    )
    .map { it.result }

/**
 * Combines the DAO's four read-only projections into ranked results.
 *
 * A blank query never queries Room. A persistence failure propagates to the
 * caller, whose screen renders a visible, retryable failure state (T19) instead
 * of pretending there were no matches; no partial hit list is shown.
 */
class SearchRepositoryImpl @Inject constructor(
    private val searchDao: SearchDao,
) : SearchRepository {
    override fun search(query: String): Flow<List<SearchResult>> {
        val normalized = normalizeSearchQuery(query)
        if (normalized.isEmpty()) return flowOf(emptyList())
        val queryKey = foldKatakanaToHiragana(normalized)
        val pattern = likePattern(normalized)
        val foldedPattern = likePattern(queryKey)

        return combine(
            searchDao.observeTrackHits(pattern),
            searchDao.observeLyricLineHits(pattern),
            searchDao.observeLexemeHits(pattern, foldedPattern),
            searchDao.observeUserContentHits(pattern),
        ) { tracks, lines, lexemes, userContent ->
            rankResults(
                buildList {
                    tracks.forEach { hit ->
                        add(
                            score(
                                queryKey,
                                SearchResult(
                                    kind = TRACK,
                                    title = SongDisplayName.title(hit.title),
                                    detail = SongDisplayName.artist(hit.artist),
                                    trackId = hit.trackId,
                                ),
                                listOfNotNull(hit.title, hit.artist),
                            ),
                        )
                    }
                    lines.forEach { hit ->
                        val song = SongDisplayName.title(hit.trackTitle)
                        add(
                            score(
                                queryKey,
                                SearchResult(
                                    kind = LYRIC_LINE,
                                    title = hit.text.ifBlank { "（空行）" },
                                    detail = "$song · 歌词",
                                    trackId = hit.trackId,
                                    lyricLineId = hit.lyricLineId,
                                ),
                                listOf(hit.text),
                            ),
                        )
                    }
                    lexemes.forEach { hit ->
                        val title = hit.lemma.ifBlank { hit.displayForm } +
                            hit.reading?.takeIf(String::isNotBlank)?.let { "（$it）" }.orEmpty()
                        val detail = listOfNotNull(
                            hit.surface.takeIf(String::isNotBlank),
                            hit.meaning?.takeIf(String::isNotBlank),
                        ).ifEmpty { listOf("词条") }.joinToString(" · ")
                        add(
                            score(
                                queryKey,
                                SearchResult(
                                    kind = LEXEME,
                                    title = title,
                                    detail = detail,
                                    trackId = hit.trackId,
                                    // 0 is the "no active occurrence" sentinel: no real line.
                                    lyricLineId = hit.lyricLineId.takeIf { it > 0L },
                                    lexemeId = hit.lexemeId,
                                ),
                                listOfNotNull(
                                    hit.lemma,
                                    hit.displayForm,
                                    hit.reading,
                                    hit.surface,
                                    hit.meaning,
                                ),
                            ),
                        )
                    }
                    userContent.forEach { hit ->
                        val isTag = hit.isTag == 1
                        add(
                            score(
                                queryKey,
                                SearchResult(
                                    kind = if (isTag) TAG else NOTE,
                                    title = hit.content,
                                    detail = "${hit.lemma} · ${if (isTag) "标签" else "笔记"}",
                                    trackId = hit.trackId,
                                    // 0 is the "no active occurrence" sentinel: no real line.
                                    lyricLineId = hit.lyricLineId.takeIf { it > 0L },
                                    lexemeId = hit.lexemeId,
                                    tagId = hit.tagId,
                                ),
                                listOf(hit.content, hit.lemma),
                            ),
                        )
                    }
                },
            )
        }
    }
}

private fun score(
    query: String,
    result: SearchResult,
    candidates: List<String>,
): SearchHit = SearchHit(result, matchRank(query, candidates))

private fun matchRank(query: String, candidates: List<String>): SearchMatchRank {
    var best = SearchMatchRank.CONTAINS
    candidates.forEach { candidate ->
        val normalized = foldKatakanaToHiragana(normalizeSearchQuery(candidate))
        when {
            normalized == query -> return SearchMatchRank.EXACT
            normalized.startsWith(query) -> best = SearchMatchRank.PREFIX
        }
    }
    return best
}
