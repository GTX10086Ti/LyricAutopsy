package com.lyricautopsy.app.study

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.StudyScopeDao
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyGroupPolicy
import kotlinx.coroutines.CancellationException

/** Saved state loaded for one language when the scope editor opens. */
data class ScopeLoaded(
    val language: String,
    val savedMode: ScopeMode,
    val savedSelectedKeys: Set<String>,
    val savedTotal: Int,
    val groups: List<ScopeGroupRow>,
    val snapshot: ScopeSnapshot,
)

/** A preview proposal for the draft; [snapshot] is what Apply revalidates. */
data class ScopeProposal(
    val language: String,
    val mode: ScopeMode,
    val selectedKeys: Set<String>,
    val savedTotal: Int,
    val proposedTotal: Int,
    val groups: List<ScopeGroupRow>,
    val snapshot: ScopeSnapshot,
)

sealed interface ScopeApplyOutcome {
    data class Applied(
        val language: String,
        val mode: ScopeMode,
        val selectedKeys: Set<String>,
        val total: Int,
    ) : ScopeApplyOutcome

    data class Stale(val reason: String) : ScopeApplyOutcome

    data class Failed(val reason: String) : ScopeApplyOutcome
}

/**
 * Ticket 13: choose `ALL` encountered Lexemes or a union of groups for one
 * language and preview the proposed total before persisting.
 *
 * Read paths observe live group/membership state through [ScopeSnapshot], while
 * [apply] rechecks that snapshot and persists mode + selected flags in one
 * transaction (creating a preset group definition on first selection). Cancel,
 * Back and language switches never write; a stale proposal writes nothing.
 */
interface LearningScopeRepository {
    suspend fun load(language: String): ScopeLoaded

    suspend fun preview(
        language: String,
        mode: ScopeMode,
        selectedKeys: Set<String>,
    ): ScopeProposal

    suspend fun apply(proposal: ScopeProposal): ScopeApplyOutcome
}

/**
 * Room implementation. [failureHook] runs inside the apply transaction after
 * the writes and before returning so tests can throw to prove full rollback.
 */
class RoomLearningScopeRepository(
    private val database: LyricAutopsyDatabase,
    private val failureHook: () -> Unit = {},
) : LearningScopeRepository {
    private val dao: StudyScopeDao get() = database.studyScopeDao()

    override suspend fun load(language: String): ScopeLoaded = database.withTransaction {
        val snapshot = readSnapshot(language)
        val groups = mergedGroups(language, dao.scopeGroups(language), snapshot)
        ScopeLoaded(
            language = language,
            savedMode = snapshot.mode,
            savedSelectedKeys = snapshot.groups.filter { it.selected }
                .mapTo(LinkedHashSet()) { it.groupKey },
            savedTotal = dao.savedScopeCount(language),
            groups = groups,
            snapshot = snapshot,
        )
    }

    override suspend fun preview(
        language: String,
        mode: ScopeMode,
        selectedKeys: Set<String>,
    ): ScopeProposal = database.withTransaction {
        val snapshot = readSnapshot(language)
        val groups = mergedGroups(language, dao.scopeGroups(language), snapshot)
        val keys = selectedKeys.toSortedSet()
        val queryKeys = keys.ifEmpty { setOf(StudyProjection.EMPTY_SELECTION_KEY) }.toList()
        ScopeProposal(
            language = language,
            mode = mode,
            selectedKeys = selectedKeys,
            savedTotal = dao.savedScopeCount(language),
            proposedTotal = dao.proposedScopeCount(
                language = language,
                mode = mode.storageKey,
                selectedCount = keys.size,
                selectedKeys = queryKeys,
            ),
            groups = groups,
            snapshot = snapshot,
        )
    }

    override suspend fun apply(proposal: ScopeProposal): ScopeApplyOutcome {
        return try {
            database.withTransaction {
                val live = readSnapshot(proposal.language)
                if (StudyScopePolicy.proposalIsStale(proposal.snapshot, live)) {
                    return@withTransaction ScopeApplyOutcome.Stale(STALE_REASON)
                }
                val storedKeys = live.groups.mapTo(LinkedHashSet()) { it.groupKey }
                val presetNames = presetDisplayNames(proposal.language)
                if (proposal.selectedKeys.any { it !in storedKeys && it !in presetNames }) {
                    return@withTransaction ScopeApplyOutcome.Stale(STALE_REASON)
                }
                // Mode and selected flags are persisted together; an absent
                // language row is created with revision 0 and an existing row
                // keeps its dictionaryRevision untouched.
                dao.ensureLanguageState(proposal.language)
                dao.updateScopeMode(proposal.language, proposal.mode.storageKey)
                dao.clearGroupSelections(proposal.language)
                // Selecting a preset before its first import persists the
                // definition, matching the management preset behavior.
                proposal.selectedKeys.sorted()
                    .filter { it !in storedKeys }
                    .forEach { key ->
                        dao.insertGroupIfAbsent(
                            language = proposal.language,
                            groupKey = key,
                            displayName = presetNames.getValue(key),
                        )
                    }
                proposal.selectedKeys.sorted().chunked(SELECTION_CHUNK_SIZE).forEach { chunk ->
                    dao.selectGroups(proposal.language, chunk)
                }
                failureHook()
                ScopeApplyOutcome.Applied(
                    language = proposal.language,
                    mode = proposal.mode,
                    selectedKeys = proposal.selectedKeys,
                    total = proposal.proposedTotal,
                )
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            ScopeApplyOutcome.Failed(
                "保存学习范围失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    private suspend fun readSnapshot(language: String): ScopeSnapshot {
        val groups = dao.groupsForLanguage(language).map { group ->
            ScopeGroupSnapshot(
                groupKey = group.groupKey,
                displayName = group.displayName,
                selected = group.selected,
            )
        }
        val memberships = dao.membershipsForLanguage(language).map { row ->
            ScopeMembershipSnapshot(row.groupKey, row.normalizedForm)
        }
        return ScopeSnapshot(
            language = language,
            mode = ScopeMode.fromStorageKey(dao.scopeModeFor(language)),
            groups = groups,
            memberships = memberships,
        )
    }

    /**
     * Preset names are offered even before any import persisted them; stored
     * groups keep their own display name and selection flag. Custom groups sort
     * after presets by normalized key.
     */
    private fun mergedGroups(
        language: String,
        stored: List<ScopeGroupRow>,
        snapshot: ScopeSnapshot,
    ): List<ScopeGroupRow> {
        val storedByKey = stored.associateBy { it.groupKey }
        val ordered = LinkedHashMap<String, ScopeGroupRow>()
        val presets = presetDisplayNames(language)
        for ((key, name) in presets) {
            ordered[key] = storedByKey[key] ?: ScopeGroupRow(
                groupKey = key,
                displayName = name,
                selected = false,
                memberCount = 0,
                encounteredCount = 0,
            )
        }
        stored.filter { it.groupKey !in ordered }
            .sortedBy { it.groupKey }
            .forEach { ordered[it.groupKey] = it }
        // Snapshot groups always exist in stored rows, so the merged set is in
        // sync with the snapshot used for staleness checks.
        snapshot.groups.forEach { group ->
            if (group.groupKey !in ordered) {
                ordered[group.groupKey] = storedByKey[group.groupKey] ?: ScopeGroupRow(
                    groupKey = group.groupKey,
                    displayName = group.displayName,
                    selected = group.selected,
                    memberCount = 0,
                    encounteredCount = 0,
                )
            }
        }
        return ordered.values.toList()
    }

    private fun presetDisplayNames(language: String): Map<String, String> {
        val supported = SupportedLanguage.fromTag(language) ?: SupportedLanguage.ENGLISH
        return VocabularyGroupPolicy.presetsFor(supported).associateBy {
            VocabularyGroupPolicy.normalizeKey(it)
        }
    }

    private companion object {
        const val STALE_REASON = "分组或成员在预览后已发生变化，已刷新预览，请确认后重新应用。"
        const val SELECTION_CHUNK_SIZE = 200
    }
}
