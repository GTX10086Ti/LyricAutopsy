package com.lyricautopsy.app.review

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T11.7 home counts: the two SQL streams are combined into one summary per
 * supported language.
 *
 * The data source is a fake here, so these tests pin the *mapping* (which tag
 * gets which number, missing tags are 0, the raw "words that exist" count is not
 * used as "new") and the fact that the caller's `now` is what the due query is
 * asked about. The SQL semantics — due vs. not-due-yet vs. never reviewed — are
 * proved against an in-memory database in `ReviewStateDaoTest`.
 */
class ReviewRepositorySummariesTest {
    private val source = FakeReviewLexemeDataSource()
    private val repository = ReviewRepositoryImpl(source)

    @Test
    fun `due and new counts are reported per supported language with zero for silence`() = runBlocking {
        source.due.value = listOf(LexemeCountByLanguage("en", 2))
        source.new.value = listOf(LexemeCountByLanguage("en", 1), LexemeCountByLanguage("ja", 4))

        val summaries = repository.observeLanguageSummaries(now = FIXED_NOW).first()

        assertEquals(listOf("en", "ja"), summaries.map { it.tag })
        assertEquals(ReviewLanguageSummary("en", due = 2, newCount = 1), summaries.first())
        assertEquals(ReviewLanguageSummary("ja", due = 0, newCount = 4), summaries.last())
    }

    @Test
    fun `a reviewed lexeme that is not due yet is counted as neither`() = runBlocking {
        // en has 3 lexemes in total, one reviewed and scheduled into the future:
        // due says nothing about it and it is no longer new. The raw lexeme count
        // (3) must not leak into either number.
        source.rawCounts.value = listOf(LexemeCountByLanguage("en", 3))
        source.due.value = emptyList()
        source.new.value = listOf(LexemeCountByLanguage("en", 2))

        val summary = repository.observeLanguageSummaries(now = FIXED_NOW).first().first()

        assertEquals(0, summary.due)
        assertEquals(2, summary.newCount)
    }

    @Test
    fun `the due query is asked for supported languages at the requested instant`() = runBlocking {
        repository.observeLanguageSummaries(now = FIXED_NOW).first()

        assertEquals(listOf("en", "ja"), source.requestedLanguages)
        assertEquals(FIXED_NOW, source.dueQueryNow)
    }

    /**
     * The instant is the caller's, not something the repository captures once:
     * a state whose `dueAt` sits between two instants is not due at the earlier
     * one and due at the later one, through the *same* repository instance.
     *
     * This is what makes the home's "到期" number recomputable when the user
     * returns to it, instead of frozen for the life of the screen.
     */
    @Test
    fun `the same repository counts a state differently at two instants`() = runBlocking {
        val stateDueAt = FIXED_NOW + 1_000L
        val scheduled = ReviewRepositoryImpl(DueByInstantDataSource(listOf("en" to stateDueAt)))

        val before = scheduled.observeLanguageSummaries(now = FIXED_NOW)
            .first()
            .first { it.tag == "en" }
        val after = scheduled.observeLanguageSummaries(now = FIXED_NOW + 2_000L)
            .first()
            .first { it.tag == "en" }

        // Before its dueAt the reviewed lexeme is neither due nor new.
        assertEquals(0, before.due)
        assertEquals(0, before.newCount)
        assertEquals(1, after.due)
    }

    @Test
    fun `entries still come straight from the data source`() = runBlocking {
        source.entries.value = listOf(ReviewLexemeEntry(5L, "ja", "残る"))

        val entries = repository.observeLexemeEntries().first()

        assertEquals(listOf("ja"), entries.map { it.languageTag })
        // Reading the queue does not ask for counts at all.
        assertEquals(null, source.dueQueryNow)
    }

    /** In-memory data source: each count stream is independently pushable. */
    private class FakeReviewLexemeDataSource : ReviewLexemeDataSource {
        val rawCounts = MutableStateFlow<List<LexemeCountByLanguage>>(emptyList())
        val due = MutableStateFlow<List<LexemeCountByLanguage>>(emptyList())
        val new = MutableStateFlow<List<LexemeCountByLanguage>>(emptyList())
        val entries = MutableStateFlow<List<ReviewLexemeEntry>>(emptyList())
        var dueQueryNow: Long? = null
        var requestedLanguages: List<String>? = null

        override fun observeLexemeCounts(
            languages: List<String>,
        ): Flow<List<LexemeCountByLanguage>> = rawCounts

        override fun observeDueCounts(
            languages: List<String>,
            now: Long,
        ): Flow<List<LexemeCountByLanguage>> {
            requestedLanguages = languages
            dueQueryNow = now
            return due
        }

        override fun observeNewCounts(
            languages: List<String>,
        ): Flow<List<LexemeCountByLanguage>> = new

        override fun observeLexemeEntries(
            languages: List<String>,
            now: Long,
        ): Flow<List<ReviewLexemeEntry>> = entries
    }

    /**
     * Answers "which states are due?" as a real function of the instant: each
     * seeded `(language, dueAt)` counts only when `dueAt <= now`, like the
     * `WHERE s.dueAt <= :now` in [com.lyricautopsy.app.data.LexemeDao]. Nothing
     * has a state row unless it was seeded here, so "new" stays 0.
     */
    private class DueByInstantDataSource(
        private val states: List<Pair<String, Long>>,
    ) : ReviewLexemeDataSource {
        override fun observeLexemeCounts(
            languages: List<String>,
        ): Flow<List<LexemeCountByLanguage>> = flowOf(emptyList())

        override fun observeDueCounts(
            languages: List<String>,
            now: Long,
        ): Flow<List<LexemeCountByLanguage>> = flowOf(
            states
                .filter { it.first in languages && it.second <= now }
                .groupingBy { it.first }
                .eachCount()
                .map { (tag, count) -> LexemeCountByLanguage(tag, count) },
        )

        override fun observeNewCounts(
            languages: List<String>,
        ): Flow<List<LexemeCountByLanguage>> = flowOf(emptyList())

        override fun observeLexemeEntries(
            languages: List<String>,
            now: Long,
        ): Flow<List<ReviewLexemeEntry>> = flowOf(emptyList())
    }

    private companion object {
        const val FIXED_NOW = 1_700_000_000_000L
    }
}
