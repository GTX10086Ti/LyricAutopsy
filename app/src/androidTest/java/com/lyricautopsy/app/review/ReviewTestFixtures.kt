package com.lyricautopsy.app.review

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * The review entries every UI test judges against: three English lexemes in
 * head-form order plus two Japanese ones.
 *
 * Kept in one place so progress ("第 1 / 3 词条") and the `apple`/`残る` heads
 * cannot drift between the home, recall, rating and re-rating contracts.
 */
val ENTRIES = listOf(
    ReviewLexemeEntry(1L, "en", "memory"),
    ReviewLexemeEntry(2L, "en", "linger"),
    ReviewLexemeEntry(3L, "en", "apple"),
    ReviewLexemeEntry(4L, "ja", "残る"),
    ReviewLexemeEntry(5L, "ja", "消える"),
)

/**
 * The review counts the fake offers by default: nothing reviewed yet, so every
 * seeded lexeme is new and none is due. The production numbers are computed from
 * `review_states` (T11.7) and are asserted against the real database in
 * `ReviewEventRecordingUiTest`; this fake only feeds the UI contract tests.
 */
private val DEFAULT_SUMMARIES = listOf(
    ReviewLanguageSummary("en", due = 0, newCount = 3, inScope = 3),
    ReviewLanguageSummary("ja", due = 0, newCount = 2, inScope = 2),
)

/**
 * In-memory [ReviewRepository] for the review UI tests: no Hilt, no Room.
 *
 * [summaries] and [entries] are exposed as public `MutableStateFlow`s so a test
 * can push a new emission and prove a session is not rebuilt by it.
 * [entriesNeverEmit] simulates entries that are still loading: the Flow then
 * stays open and never emits, while the counts already have.
 */
class FakeReviewRepository(
    summaries: List<ReviewLanguageSummary> = DEFAULT_SUMMARIES,
    entries: List<ReviewLexemeEntry> = ENTRIES,
    private val entriesNeverEmit: Boolean = false,
    private val summariesNeverEmit: Boolean = false,
) : ReviewRepository {
    val summaries = MutableStateFlow(summaries)
    val entries = MutableStateFlow(entries)
    /** T12 seam: tests can feed cross-song contexts without a Room database. */
    val contexts = MutableStateFlow<List<ReviewLexemeContext>>(emptyList())

    override fun observeLanguageSummaries(now: Long): Flow<List<ReviewLanguageSummary>> =
        if (summariesNeverEmit) flow { awaitCancellation() } else summaries

    override fun observeLexemeEntries(now: Long): Flow<List<ReviewLexemeEntry>> =
        if (entriesNeverEmit) flow { awaitCancellation() } else entries

    override fun observeLexemeContexts(
        lexemeId: Long,
        languageTag: String,
    ): Flow<List<ReviewLexemeContext>> = contexts.map { rows ->
        rows.filter { it.lexemeId == lexemeId && it.languageTag == languageTag }
    }
}
