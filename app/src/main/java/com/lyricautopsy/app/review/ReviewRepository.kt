package com.lyricautopsy.app.review

import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

/** Read-only data seam for the review home; no Composable queries the database. */
interface ReviewLexemeDataSource {
    /**
     * The raw "how many lexemes exist" count per language. Not what the home
     * shows since T11.7 — see [observeDueCounts] and [observeNewCounts].
     */
    fun observeLexemeCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>

    /** Lexemes whose stored Review State is due at [now]. */
    fun observeDueCounts(languages: List<String>, now: Long): Flow<List<LexemeCountByLanguage>>

    /** Lexemes that have never been reviewed (no Review State row yet). */
    fun observeNewCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>
    fun observeLexemeEntries(languages: List<String>, now: Long): Flow<List<ReviewLexemeEntry>>

    /**
     * Cross-song occurrence contexts of one Lexeme in one language.
     *
     * The default keeps read-only fakes and one-shot tools (which have no
     * occurrence table) usable; production overrides it in [LexemeDao].
     */
    fun observeLexemeContexts(
        lexemeId: Long,
        languageTag: String,
    ): Flow<List<ReviewLexemeContext>> = flowOf(emptyList())
}

/** Pure-language presentation of the lexeme table, shared by counts and queues. */
interface ReviewRepository {
    /**
     * One summary per supported language, as of [now].
     *
     * [now] is a parameter, not a clock read inside the implementation: the due
     * count is "how many states have `dueAt <= now`", so the caller decides the
     * instant. The home re-supplies it whenever it becomes visible again; a Flow
     * created once per process would freeze the count for as long as the screen
     * stayed alive. The default keeps one-shot reads (tests, tools) one-argument.
     */
    fun observeLanguageSummaries(
        now: Long = System.currentTimeMillis(),
    ): Flow<List<ReviewLanguageSummary>>

    fun observeLexemeEntries(now: Long = System.currentTimeMillis()): Flow<List<ReviewLexemeEntry>>

    /**
     * T12 detail source: all contexts for [lexemeId] in [languageTag].
     *
     * Default empty so existing one-shot callers and UI fakes are unaffected;
     * callers that can supply occurrences override it.
     */
    fun observeLexemeContexts(
        lexemeId: Long,
        languageTag: String,
    ): Flow<List<ReviewLexemeContext>> = flowOf(emptyList())
}

@Singleton
class ReviewRepositoryImpl @Inject constructor(
    private val dataSource: ReviewLexemeDataSource,
) : ReviewRepository {
    /**
     * The two honest numbers per language: due (a Review State exists and its
     * `dueAt` has passed) and new (no Review State at all).
     *
     * Both are computed in SQL and combined here, so a lexeme that was reviewed
     * and is not yet due — the normal case right after a session — is counted as
     * neither, exactly as the prototype's home does. [now] is *not* captured
     * here: the value is decided by the caller and only passed down to the due
     * query, so the home can recompute the count when the user enters or returns
     * to it instead of freezing it for the life of the screen.
     */
    override fun observeLanguageSummaries(now: Long): Flow<List<ReviewLanguageSummary>> {
        return combine(
            dataSource.observeDueCounts(SUPPORTED_TAGS, now),
            dataSource.observeNewCounts(SUPPORTED_TAGS),
            dataSource.observeLexemeCounts(SUPPORTED_TAGS),
        ) { dueCounts, newCounts, totals ->
            val dueByTag = dueCounts.associateBy { it.languageTag }
            val newByTag = newCounts.associateBy { it.languageTag }
            val totalByTag = totals.associateBy { it.languageTag }
            SupportedLanguage.entries.map { language ->
                ReviewLanguageSummary(
                    tag = language.tag,
                    due = dueByTag[language.tag]?.count ?: 0,
                    newCount = newByTag[language.tag]?.count ?: 0,
                    inScope = totalByTag[language.tag]?.count ?: 0,
                )
            }
        }
    }

    override fun observeLexemeEntries(now: Long): Flow<List<ReviewLexemeEntry>> =
        dataSource.observeLexemeEntries(SUPPORTED_TAGS, now)

    override fun observeLexemeContexts(
        lexemeId: Long,
        languageTag: String,
    ): Flow<List<ReviewLexemeContext>> =
        dataSource.observeLexemeContexts(lexemeId, languageTag)

    private companion object {
        val SUPPORTED_TAGS: List<String> = SupportedLanguage.entries.map { it.tag }
    }
}
