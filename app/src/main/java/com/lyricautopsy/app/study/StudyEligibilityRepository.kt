package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Ticket 13 · Database guide §4 shared consumer seam.
 *
 * Read-only eligibility views built from the same [StudyProjection] rows used
 * by review counts and queue selection. Ticket 15 consumes [observeTrackScope]
 * and [observeLexemeScope] for markers and the Lexeme tab status without
 * re-deriving any scope rule; Ticket 17 can reuse the same in-scope rows for
 * annotation targeting.
 */
interface StudyEligibilityRepository {
    fun observeScopeRows(languages: List<String>, now: Long): Flow<List<StudyScopeRow>>

    fun observeTrackScope(trackId: Long, now: Long): Flow<TrackScopeSummary>

    fun observeLexemeScope(lexemeId: Long, now: Long): Flow<StudyScopeRow?>
}

class RoomStudyEligibilityRepository(
    private val database: LyricAutopsyDatabase,
) : StudyEligibilityRepository {
    private val dao get() = database.studyScopeDao()

    override fun observeScopeRows(
        languages: List<String>,
        now: Long,
    ): Flow<List<StudyScopeRow>> = dao.observeScopeRows(languages, now)

    override fun observeTrackScope(
        trackId: Long,
        now: Long,
    ): Flow<TrackScopeSummary> = combine(
        dao.observeTrackLexemeIds(trackId),
        dao.observeScopeRows(SUPPORTED_TAGS, now),
    ) { trackLexemeIds, rows ->
        val byId = rows.associateBy { it.lexemeId }
        var inScope = 0
        var marked = 0
        for (id in trackLexemeIds) {
            val row = byId[id] ?: continue
            if (row.isInScope) {
                inScope += 1
                if (row.isMarked) marked += 1
            }
        }
        TrackScopeSummary(
            totalLexemes = trackLexemeIds.size,
            inScopeLexemes = inScope,
            markedLexemes = marked,
        )
    }

    override fun observeLexemeScope(
        lexemeId: Long,
        now: Long,
    ): Flow<StudyScopeRow?> = dao.observeLexemeScope(lexemeId, now)

    private companion object {
        val SUPPORTED_TAGS: List<String> = SupportedLanguage.entries.map { it.tag }
    }
}
