package com.lyricautopsy.app.search

import com.lyricautopsy.app.pronunciation.DetachedPronunciationResolutionPolicy
import com.lyricautopsy.app.pronunciation.FlaggedPronunciationEntry

/**
 * Maps one flagged target into a global-search row. A learned owner keeps its
 * exact [FlaggedPronunciationEntry.lexemeId] (so two `生` peers never collapse);
 * a dictionary-only owner keeps `lexemeId = null` and routes to read-only
 * dictionary detail — or, when [FlaggedPronunciationEntry.sourceRemoved] is true,
 * carries `原词典已移除` and opens detached recovery instead.
 */
fun FlaggedPronunciationEntry.toFlaggedSearchResult(): SearchResult {
    val note = readingNote?.takeIf { it.isNotBlank() } ?: "尚未填写备注"
    val parts = listOfNotNull(
        if (sourceRemoved) DetachedPronunciationResolutionPolicy.SOURCE_REMOVED_LABEL else null,
        reading?.takeIf { it.isNotBlank() },
        meaning?.takeIf { it.isNotBlank() },
    ) + listOf("备注：$note")
    return SearchResult(
        kind = SearchResultKind.LEXEME,
        title = displayForm.ifBlank { normalizedForm },
        detail = parts.joinToString(" · "),
        trackId = 0L,
        lexemeId = lexemeId,
        language = language,
        normalizedForm = normalizedForm,
        displayForm = displayForm,
        reading = reading,
        sourceRemoved = sourceRemoved,
    )
}
