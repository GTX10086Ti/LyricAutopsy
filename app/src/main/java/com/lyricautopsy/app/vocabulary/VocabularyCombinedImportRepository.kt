package com.lyricautopsy.app.vocabulary

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import kotlinx.coroutines.CancellationException

/**
 * Ticket 09: combined dictionary + group-membership import seam.
 *
 * [plan] reads the prior dictionary and membership state from the same valid
 * rows and produces one pure [VocabularyCombinedImportPlan]. [apply] commits
 * both uses in ONE Room transaction: it rechecks both prior snapshots first
 * (any stale input → zero writes), writes dictionary rows, invokes the
 * failure-injection seam, writes group/membership rows and finally bumps the
 * affected dictionary revisions. Any failure rolls the whole transaction back
 * so neither use commits in any language. Confirmation never opens the picker
 * URI again.
 */
interface VocabularyCombinedImportRepository {
    suspend fun plan(
        validRows: List<VocabularyValidRow>,
        resolutions: VocabularyImportResolutions = VocabularyImportResolutions(),
    ): VocabularyCombinedImportPlan

    suspend fun apply(plan: VocabularyCombinedImportPlan): VocabularyCombinedApplyOutcome
}

/**
 * Room-backed combined implementation reusing the existing dictionary and
 * membership plan/apply primitives. [failureHook] runs inside the transaction
 * after dictionary writes and before membership writes/revision bumps; tests
 * throw from it to prove both uses roll back together. Production leaves it a
 * no-op.
 */
class RoomVocabularyCombinedImportRepository(
    database: LyricAutopsyDatabase,
    private val failureHook: () -> Unit = {},
) : VocabularyCombinedImportRepository {
    private val dictionary = RoomVocabularyDictionaryImportRepository(database)
    private val membership = RoomVocabularyMembershipRepository(database)
    private val database = database

    override suspend fun plan(
        validRows: List<VocabularyValidRow>,
        resolutions: VocabularyImportResolutions,
    ): VocabularyCombinedImportPlan = VocabularyCombinedImportPlan(
        dictionaryPlan = dictionary.plan(validRows, resolutions),
        membershipPlan = membership.plan(validRows),
    )

    override suspend fun apply(plan: VocabularyCombinedImportPlan): VocabularyCombinedApplyOutcome {
        return try {
            database.withTransaction {
                // Recheck both prior snapshots before writing anything so a
                // stale dictionary revision, changed conflict input, changed
                // group definition or membership change rejects the whole batch
                // with zero writes.
                if (dictionary.isStale(plan.dictionaryPlan)) {
                    return@withTransaction VocabularyCombinedApplyOutcome.Stale(
                        DICTIONARY_STALE_REASON,
                    )
                }
                if (membership.isStale(plan.membershipPlan)) {
                    return@withTransaction VocabularyCombinedApplyOutcome.Stale(
                        MEMBERSHIP_STALE_REASON,
                    )
                }
                dictionary.writeChanges(plan.dictionaryPlan)
                // Failure injection point: dictionary entries/senses are
                // written; memberships and revision bumps are not. Throwing
                // rolls back both uses across every row and language.
                failureHook()
                membership.writeChanges(plan.membershipPlan)
                dictionary.bumpRevisions(plan.dictionaryPlan)
                VocabularyCombinedApplyOutcome.Applied(plan.summary())
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            VocabularyCombinedApplyOutcome.Failed(
                "保存导入失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    private companion object {
        const val DICTIONARY_STALE_REASON = "词库内容在预览后已发生变化，请刷新预览后重试。"
        const val MEMBERSHIP_STALE_REASON = "分组或成员在预览后已发生变化，请刷新预览后重试。"
    }
}
