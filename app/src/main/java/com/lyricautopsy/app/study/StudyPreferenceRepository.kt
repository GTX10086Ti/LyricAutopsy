package com.lyricautopsy.app.study

import androidx.room.withTransaction
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** Observed detail explanation for one learning record at a fixed reference instant. */
data class LexemeStudyDetail(
    val row: StudyScopeRow,
    val groups: List<LexemeGroupMembership>,
    val selectedGroups: List<LexemeGroupMembership>,
    val scopeMode: ScopeMode,
    val explanation: StudyEligibilityExplanation,
) {
    val preference: StudyPreference get() = StudyPreference.fromStorageKey(row.preference)
    val familiarity: Familiarity get() = Familiarity.fromStorageKey(row.familiarity)
}

sealed interface StudyPreferenceOutcome {
    data class Saved(
        val lexemeId: Long,
        val preference: StudyPreference,
    ) : StudyPreferenceOutcome

    data class Failed(val reason: String) : StudyPreferenceOutcome
}

/**
 * Ticket 14 · Database guide §1 (`lexeme_study_preferences`) and §4.
 *
 * A sparse, per-Lexeme study exception beside the language scope. The write
 * seam touches only `lexeme_study_preferences`: FORCE/IGNORE upsert one row
 * keyed by the lexeme id, and returning to FOLLOW deletes that row alone.
 * Familiarity, hidden flag, notes, tags, corrections, due dates, review
 * state/events and lyrics are never part of this write.
 */
interface StudyPreferenceRepository {
    /**
     * The live projection row plus its member groups and language selection,
     * explained for the detail view. Emits null for an unknown lexeme and
     * re-emits whenever preference, familiarity, scope, groups or review state
     * move.
     */
    fun observeLexemeDetail(lexemeId: Long, now: Long): Flow<LexemeStudyDetail?>

    suspend fun setPreference(lexemeId: Long, preference: StudyPreference): StudyPreferenceOutcome
}

/**
 * Room implementation over the single shared study projection. [failureHook]
 * runs inside the preference transaction after the write and before returning
 * so tests can throw to prove the write is rolled back with no partial state.
 */
class RoomStudyPreferenceRepository(
    private val database: LyricAutopsyDatabase,
    private val failureHook: () -> Unit = {},
) : StudyPreferenceRepository {
    private val dao get() = database.studyScopeDao()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeLexemeDetail(lexemeId: Long, now: Long): Flow<LexemeStudyDetail?> =
        dao.observeLexemeScope(lexemeId, now).flatMapLatest { row ->
            if (row == null) {
                flowOf(null)
            } else {
                combine(
                    dao.observeLexemeGroups(row.language, row.normalizedForm),
                    dao.observeSelectedGroups(row.language),
                    dao.observeScopeMode(row.language),
                ) { groups, selectedGroups, mode ->
                    val scopeMode = ScopeMode.fromStorageKey(mode)
                    LexemeStudyDetail(
                        row = row,
                        groups = groups,
                        selectedGroups = selectedGroups,
                        scopeMode = scopeMode,
                        explanation = StudyEligibilityReason.explain(
                            row = row,
                            memberGroups = groups,
                            selectedGroups = selectedGroups,
                            scopeMode = scopeMode,
                        ),
                    )
                }
            }
        }

    override suspend fun setPreference(
        lexemeId: Long,
        preference: StudyPreference,
    ): StudyPreferenceOutcome {
        return try {
            database.withTransaction {
                if (!dao.lexemeExists(lexemeId)) {
                    return@withTransaction StudyPreferenceOutcome.Failed(
                        "词条不存在，无法保存学习偏好",
                    )
                }
                when (preference) {
                    StudyPreference.FOLLOW -> {
                        // Return to follow: delete this lexeme's row alone; never
                        // touch another lexeme, familiarity, visibility or schedule.
                        dao.deletePreference(lexemeId)
                    }
                    StudyPreference.FORCE, StudyPreference.IGNORE -> {
                        dao.upsertPreference(lexemeId, preference.storageKey)
                    }
                }
                failureHook()
                StudyPreferenceOutcome.Saved(lexemeId, preference)
            }
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            StudyPreferenceOutcome.Failed(
                "保存学习偏好失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }
}
