package com.lyricautopsy.app.vocabulary

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import kotlinx.coroutines.CancellationException

/**
 * Ticket 08: group-membership import and explicit group clearing seam.
 *
 * [plan] reads the relevant prior group definitions and membership presence
 * and produces a pure [VocabularyMembershipPlan]. [apply] commits exactly the
 * accepted plan in one Room transaction: it rechecks the snapshot first
 * (stale → zero writes), ensures groups without rewriting their definitions,
 * inserts only missing memberships in chunked bound lists and rolls the whole
 * transaction back on any failure. [clearGroup] deletes only the named group's
 * memberships and leaves its definition intact.
 *
 * Writes touch only `vocabulary_groups` and `vocabulary_memberships`: never
 * `vocabulary_entries`/`vocabulary_senses`, `vocabulary_language_state`
 * (including `dictionaryRevision`), lexemes, occurrences, learning records,
 * review states or personal tags.
 */
interface VocabularyMembershipRepository {
    suspend fun plan(validRows: List<VocabularyValidRow>): VocabularyMembershipPlan

    suspend fun apply(plan: VocabularyMembershipPlan): VocabularyMembershipApplyOutcome

    suspend fun clearGroup(language: String, groupKey: String): VocabularyGroupClearOutcome
}

/**
 * Room-backed implementation. [failureHook] runs inside the write transaction
 * after the row writes and before returning, so tests can throw from it to prove
 * a failed import or clear rolls back completely. Production leaves it as a
 * no-op.
 */
class RoomVocabularyMembershipRepository(
    private val database: LyricAutopsyDatabase,
    private val failureHook: () -> Unit = {},
) : VocabularyMembershipRepository {
    private val dao get() = database.vocabularyMembershipDao()

    override suspend fun plan(validRows: List<VocabularyValidRow>): VocabularyMembershipPlan {
        val plannedFormsByTarget = LinkedHashMap<VocabularyMembershipTargetKey, MutableSet<String>>()
        for (row in validRows) {
            val groupKey = row.groupKey?.takeIf { it.isNotBlank() } ?: continue
            val key = VocabularyMembershipTargetKey(row.language.tag, groupKey)
            plannedFormsByTarget.getOrPut(key) { LinkedHashSet() } += row.normalizedForm
        }
        val snapshots = LinkedHashMap<VocabularyMembershipTargetKey, VocabularyMembershipTargetSnapshot>()
        for ((key, forms) in plannedFormsByTarget) {
            snapshots[key] = readTargetSnapshot(key, forms)
        }
        return buildVocabularyMembershipPlan(validRows, VocabularyMembershipSnapshot(snapshots))
    }

    override suspend fun apply(plan: VocabularyMembershipPlan): VocabularyMembershipApplyOutcome {
        if (plan.targets.isEmpty()) {
            return VocabularyMembershipApplyOutcome.Applied(plan.summary())
        }
        return try {
            database.withTransaction {
                if (isStale(plan)) {
                    return@withTransaction VocabularyMembershipApplyOutcome.Stale(STALE_REASON)
                }
                writeChanges(plan)
                // Failure injection point: groups and memberships are written.
                // Throwing rolls back every write in this transaction.
                failureHook()
                VocabularyMembershipApplyOutcome.Applied(plan.summary())
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            VocabularyMembershipApplyOutcome.Failed(
                "保存分组词表失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    /**
     * Ticket 09 shared primitive: true when any target group definition or
     * planned membership differs from the plan's snapshot. Call inside the
     * write transaction before writing anything.
     */
    internal suspend fun isStale(plan: VocabularyMembershipPlan): Boolean {
        if (plan.targets.isEmpty()) return false
        val liveTargets = LinkedHashMap<VocabularyMembershipTargetKey, VocabularyMembershipTargetSnapshot>()
        for (target in plan.targets) {
            liveTargets[target.key] = readTargetSnapshot(
                key = target.key,
                plannedForms = target.members.map { it.normalizedForm }.toSet(),
            )
        }
        return vocabularyMembershipPlanIsStale(plan, VocabularyMembershipSnapshot(liveTargets))
    }

    /**
     * Ticket 09 shared primitive: persists missing groups on first use without
     * rewriting existing definitions and inserts only missing memberships in
     * chunked bound lists. Call inside the caller's transaction.
     */
    internal suspend fun writeChanges(plan: VocabularyMembershipPlan) {
        for (target in plan.targets) {
            // A new group is persisted on first use; an existing
            // definition (display name and selected flag) is never
            // rewritten. Staleness guarantees existence matches the plan.
            if (!target.groupExistedBefore) {
                dao.insertGroupIfAbsent(target.language, target.groupKey, target.displayName)
            }
            val additions = target.additions
            if (additions.isNotEmpty()) {
                additions
                    .map { member ->
                        VocabularyMembershipEntity(
                            language = target.language,
                            groupKey = target.groupKey,
                            normalizedForm = member.normalizedForm,
                        )
                    }
                    .chunked(MEMBERSHIP_CHUNK_SIZE)
                    .forEach { chunk -> dao.insertMemberships(chunk) }
            }
        }
    }

    override suspend fun clearGroup(language: String, groupKey: String): VocabularyGroupClearOutcome {
        return try {
            database.withTransaction {
                val group = dao.group(language, groupKey)
                    ?: return@withTransaction VocabularyGroupClearOutcome.Failed(
                        "分组不存在，未修改任何成员。",
                    )
                val removed = dao.deleteMembershipsForGroup(language, groupKey)
                // Failure injection point: memberships are deleted, the group
                // definition is kept. Throwing restores every deleted member.
                failureHook()
                VocabularyGroupClearOutcome.Cleared(
                    language = language,
                    groupKey = groupKey,
                    displayName = group.displayName,
                    removedMembers = removed,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            VocabularyGroupClearOutcome.Failed(
                "清空分组失败，未修改任何成员：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    private suspend fun readTargetSnapshot(
        key: VocabularyMembershipTargetKey,
        plannedForms: Set<String>,
    ): VocabularyMembershipTargetSnapshot {
        val storedGroup = dao.group(key.language, key.groupKey)?.let { group ->
            VocabularyStoredGroup(
                language = group.language,
                groupKey = group.groupKey,
                displayName = group.displayName,
                selected = group.selected,
            )
        }
        val existingForms = if (storedGroup == null) {
            emptySet()
        } else {
            dao.membershipForms(key.language, key.groupKey)
                .asSequence()
                .filter { it in plannedForms }
                .toSet()
        }
        return VocabularyMembershipTargetSnapshot(
            group = storedGroup,
            existingMemberForms = existingForms,
        )
    }

    private companion object {
        const val STALE_REASON = "分组或成员在预览后已发生变化，请刷新预览后重试。"
        const val MEMBERSHIP_CHUNK_SIZE = 200
    }
}
