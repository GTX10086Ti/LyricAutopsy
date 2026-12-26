package com.lyricautopsy.app.search

import com.lyricautopsy.app.search.SearchResultKind.LEXEME
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.NOTE
import com.lyricautopsy.app.search.SearchResultKind.TAG
import com.lyricautopsy.app.search.SearchResultKind.TRACK
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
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
 * stable id. Ticket 12 then stable-partitions only the vocabulary slots
 * (kind LEXEME): hits with current lyric context come first, hits without
 * context follow, and the default rank inside each set is preserved. Non-
 * vocabulary result types keep their relative positions; frequency, group
 * membership, dictionary source and review status never add rank.
 * Pure so the ranking contract can be tested without Room.
 */
fun rankResults(hits: List<SearchHit>): List<SearchResult> {
    val sorted = hits.sortedWith(
        compareBy<SearchHit> { it.match.ordinal }
            .thenBy { it.result.kind.ordinal }
            .thenBy { it.result.title.length }
            .thenBy { it.result.title }
            .thenBy { it.result.resultId },
    )
    val contextual = ArrayDeque<SearchResult>()
    val contextFree = ArrayDeque<SearchResult>()
    sorted.forEach { hit ->
        if (hit.result.kind == LEXEME) {
            if (hit.result.hasActiveLyricContext) contextual += hit.result else contextFree += hit.result
        }
    }
    val orderedVocabulary = (contextual + contextFree).iterator()
    return sorted.map { hit ->
        if (hit.result.kind == LEXEME) orderedVocabulary.next() else hit.result
    }
}

/**
 * Exclusive upper bound for a binary-order prefix range:
 * [prefix] included, successor excluded. Null when the prefix is empty or
 * already all maximum code points (the query then omits its upper bound).
 */
fun exclusivePrefixUpperBound(prefix: String): String? {
    if (prefix.isEmpty()) return null
    val codePoints = mutableListOf<Int>()
    var index = 0
    while (index < prefix.length) {
        val codePoint = prefix.codePointAt(index)
        codePoints += codePoint
        index += Character.charCount(codePoint)
    }
    for (position in codePoints.indices.reversed()) {
        if (codePoints[position] < Character.MAX_CODE_POINT) {
            val builder = StringBuilder()
            for (before in 0 until position) builder.appendCodePoint(codePoints[before])
            builder.appendCodePoint(codePoints[position] + 1)
            return builder.toString()
        }
    }
    return null
}

/**
 * Combines the DAO's five read-only projections (tracks, lyric lines, lexemes,
 * imported dictionary heads and user notes/tags) into ranked results.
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
        // Imported dictionary headword prefixes query each language through its
        // indexed folded searchKey range (binary order, exclusive successor).
        val enPrefix = vocabularySearchKey(SupportedLanguage.ENGLISH, normalized)
        val jaPrefix = vocabularySearchKey(SupportedLanguage.JAPANESE, normalized)
        val enUpper = exclusivePrefixUpperBound(enPrefix)
        val jaUpper = exclusivePrefixUpperBound(jaPrefix)

        return combine(
            searchDao.observeTrackHits(pattern),
            searchDao.observeLyricLineHits(pattern),
            searchDao.observeLexemeHits(pattern, foldedPattern),
            searchDao.observeDictionaryHits(
                enPrefix = enPrefix,
                enUpper = enUpper,
                jaPrefix = jaPrefix,
                jaUpper = jaUpper,
                pattern = pattern,
                foldedPattern = foldedPattern,
            ),
            searchDao.observeUserContentHits(pattern),
        ) { tracks, lines, lexemes, dictionary, userContent ->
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
                    // Combine lexeme and imported dictionary hits by K. A
                    // lexeme-backed hit wins so its learning record, controls
                    // and navigation stay intact; a dictionary row whose K is
                    // not in this lexeme result still becomes lexeme-backed when
                    // the LEFT JOIN found one (for example when only the
                    // imported meaning matched the query).
                    val lexemesByKey = LinkedHashMap<VocabularyKey, LexemeHit>()
                    lexemes.forEach { hit ->
                        lexemesByKey.putIfAbsent(VocabularyKey(hit.language, hit.lemma), hit)
                    }
                    lexemesByKey.values.forEach { hit ->
                        add(
                            score(
                                queryKey,
                                vocabularyResultFromLexeme(hit),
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
                    dictionary.forEach { hit ->
                        val key = VocabularyKey(hit.language, hit.normalizedForm)
                        if (lexemesByKey.containsKey(key)) return@forEach
                        val result = when {
                            hit.lexemeId != null -> vocabularyResultFromDictionaryLexeme(hit)
                            else -> dictionaryOnlyResult(hit)
                        }
                        add(
                            score(
                                queryKey,
                                result,
                                listOfNotNull(
                                    hit.normalizedForm,
                                    hit.displayForm,
                                    hit.reading,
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

private data class VocabularyKey(
    val language: String,
    val normalizedForm: String,
)

private fun vocabularyResultFromLexeme(hit: LexemeHit): SearchResult {
    val reading = hit.reading?.takeIf(String::isNotBlank)
    val title = hit.lemma.ifBlank { hit.displayForm } +
        reading?.let { "（$it）" }.orEmpty()
    val detail = listOfNotNull(
        hit.surface.takeIf(String::isNotBlank),
        hit.meaning?.takeIf(String::isNotBlank),
    ).ifEmpty { listOf("词条") }.joinToString(" · ")
    return SearchResult(
        kind = LEXEME,
        title = title,
        detail = detail,
        trackId = hit.trackId,
        // 0 is the "no active occurrence" sentinel: no real line.
        lyricLineId = hit.lyricLineId.takeIf { it > 0L },
        lexemeId = hit.lexemeId,
        language = hit.language,
        normalizedForm = hit.lemma,
        displayForm = hit.displayForm,
        songCount = if (hit.trackId > 0L) hit.songCount.coerceAtLeast(1) else 0,
    )
}

private fun vocabularyResultFromDictionaryLexeme(hit: DictionaryHit): SearchResult {
    val reading = hit.reading?.takeIf(String::isNotBlank)
    val title = hit.normalizedForm.ifBlank { hit.displayForm } +
        reading?.let { "（$it）" }.orEmpty()
    val detail = listOfNotNull(
        hit.surface.takeIf(String::isNotBlank),
        hit.meaning?.takeIf(String::isNotBlank),
    ).ifEmpty { listOf("词条") }.joinToString(" · ")
    return SearchResult(
        kind = LEXEME,
        title = title,
        detail = detail,
        trackId = hit.trackId,
        lyricLineId = hit.lyricLineId.takeIf { it > 0L },
        lexemeId = hit.lexemeId,
        language = hit.language,
        normalizedForm = hit.normalizedForm,
        displayForm = hit.displayForm,
        songCount = if (hit.trackId > 0L) hit.songCount.coerceAtLeast(1) else 0,
    )
}

private fun dictionaryOnlyResult(hit: DictionaryHit): SearchResult {
    val reading = hit.reading?.takeIf(String::isNotBlank)
    val title = hit.displayForm.ifBlank { hit.normalizedForm } +
        reading?.let { "（$it）" }.orEmpty()
    return SearchResult(
        kind = LEXEME,
        title = title,
        detail = hit.meaning?.takeIf(String::isNotBlank) ?: "词条",
        trackId = 0L,
        lyricLineId = null,
        lexemeId = null,
        language = hit.language,
        normalizedForm = hit.normalizedForm,
        displayForm = hit.displayForm,
        songCount = 0,
    )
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
