package com.lyricautopsy.app.review

import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** Read-only data seam for the review home; no Composable queries the database. */
interface ReviewLexemeDataSource {
    fun observeLexemeCounts(languages: List<String>): Flow<List<LexemeCountByLanguage>>
    fun observeLexemeEntries(languages: List<String>): Flow<List<ReviewLexemeEntry>>
}

/** Pure-language presentation of the lexeme table, shared by counts and queues. */
interface ReviewRepository {
    fun observeLanguageSummaries(): Flow<List<ReviewLanguageSummary>>
    fun observeLexemeEntries(): Flow<List<ReviewLexemeEntry>>
}

@Singleton
class ReviewRepositoryImpl @Inject constructor(
    private val dataSource: ReviewLexemeDataSource,
) : ReviewRepository {
    override fun observeLanguageSummaries(): Flow<List<ReviewLanguageSummary>> =
        dataSource.observeLexemeCounts(SUPPORTED_TAGS).map { counts ->
            val byTag = counts.associateBy { it.languageTag }
            SupportedLanguage.entries.map { language ->
                ReviewLanguageSummary(
                    tag = language.tag,
                    // Honest zero: no Review State table exists until T11.7.
                    due = 0,
                    newCount = byTag[language.tag]?.count ?: 0,
                )
            }
        }

    override fun observeLexemeEntries(): Flow<List<ReviewLexemeEntry>> =
        dataSource.observeLexemeEntries(SUPPORTED_TAGS)

    private companion object {
        val SUPPORTED_TAGS: List<String> = SupportedLanguage.entries.map { it.tag }
    }
}
