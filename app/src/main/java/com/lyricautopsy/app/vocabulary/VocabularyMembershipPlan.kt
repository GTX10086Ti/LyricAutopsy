package com.lyricautopsy.app.vocabulary

/**
 * Ticket 08 · Database guide §1, §3
 *
 * Pure, read-only group-membership planning. Given the valid rows of a
 * Ticket 05 preview plus a snapshot of the relevant prior groups and
 * memberships, classify every `(language, groupKey, normalizedForm)` as an
 * addition or an unchanged member and compute what a confirmed import would
 * commit. Nothing in this file reads or writes Room.
 *
 * Rules implemented here:
 * - Identity is `(language, groupKey, normalizedForm)`; the group identity is
 *   `(language, groupKey)` normalized by [VocabularyGroupPolicy] (trim, collapse
 *   whitespace, lowercase with `Locale.ROOT`). Identical spellings in another
 *   language stay separate.
 * - Membership is a union: absent members and other groups are never deleted,
 *   an already present member is kept once and duplicate source rows collapse.
 * - An existing group definition (display name and selected flag) is preserved;
 *   a preset or custom group is persisted on first use with its display name.
 * - Unencountered headwords are valid members; no dictionary entry or learning
 *   record is implied.
 */

/** Prior group definition as stored in `vocabulary_groups`. */
data class VocabularyStoredGroup(
    val language: String,
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
)

/** One target group before the planned import. */
data class VocabularyMembershipTargetSnapshot(
    /** Null when the group has not been persisted yet. */
    val group: VocabularyStoredGroup? = null,
    /** Planned normalized forms that were already members of this group. */
    val existingMemberForms: Set<String> = emptySet(),
)

data class VocabularyMembershipSnapshot(
    val targets: Map<VocabularyMembershipTargetKey, VocabularyMembershipTargetSnapshot> = emptyMap(),
) {
    companion object {
        val EMPTY = VocabularyMembershipSnapshot()
    }
}

data class VocabularyMembershipTargetKey(
    val language: String,
    val groupKey: String,
)

/** One distinct headword member of a target group. */
data class VocabularyMembershipMemberPlan(
    val normalizedForm: String,
    val displayForm: String,
    val alreadyMember: Boolean,
    val sourceRowNumbers: List<Int>,
)

/** Planned outcome for one `(language, groupKey)` target group. */
data class VocabularyMembershipTargetPlan(
    val language: String,
    val groupKey: String,
    val displayName: String,
    val groupExistedBefore: Boolean,
    val priorDisplayName: String?,
    val priorSelected: Boolean,
    val members: List<VocabularyMembershipMemberPlan>,
) {
    val key: VocabularyMembershipTargetKey
        get() = VocabularyMembershipTargetKey(language, groupKey)

    val additions: List<VocabularyMembershipMemberPlan>
        get() = members.filter { !it.alreadyMember }

    val unchanged: List<VocabularyMembershipMemberPlan>
        get() = members.filter { it.alreadyMember }

    /** Source rows that collapse into an existing member row. */
    val duplicateRows: Int
        get() = members.sumOf { (it.sourceRowNumbers.size - 1).coerceAtLeast(0) }

    val hasChanges: Boolean
        get() = !groupExistedBefore || additions.isNotEmpty()
}

/** Complete accepted snapshot for one membership-only import. */
data class VocabularyMembershipPlan(
    val targets: List<VocabularyMembershipTargetPlan>,
    val priorSnapshot: VocabularyMembershipSnapshot,
    val totalValidRows: Int,
) {
    val targetCount: Int get() = targets.size
    val groupCreationCount: Int get() = targets.count { !it.groupExistedBefore }
    val existingGroupCount: Int get() = targets.count { it.groupExistedBefore }
    val additions: Int get() = targets.sumOf { it.additions.size }
    val unchanged: Int get() = targets.sumOf { it.unchanged.size }
    val distinctMembers: Int get() = additions + unchanged
    val duplicateRows: Int get() = targets.sumOf { it.duplicateRows }
    val hasChanges: Boolean get() = targets.any { it.hasChanges }

    fun summary(): VocabularyMembershipAppliedSummary =
        VocabularyMembershipAppliedSummary(
            targets = targets.map { target ->
                VocabularyMembershipTargetAppliedSummary(
                    language = target.language,
                    groupKey = target.groupKey,
                    displayName = target.displayName,
                    groupCreated = !target.groupExistedBefore,
                    added = target.additions.size,
                    unchanged = target.unchanged.size,
                    duplicateRows = target.duplicateRows,
                )
            },
        )
}

data class VocabularyMembershipTargetAppliedSummary(
    val language: String,
    val groupKey: String,
    val displayName: String,
    val groupCreated: Boolean,
    val added: Int,
    val unchanged: Int,
    val duplicateRows: Int,
)

data class VocabularyMembershipAppliedSummary(
    val targets: List<VocabularyMembershipTargetAppliedSummary>,
) {
    val targetCount: Int get() = targets.size
    val groupCreationCount: Int get() = targets.count { it.groupCreated }
    val additions: Int get() = targets.sumOf { it.added }
    val unchanged: Int get() = targets.sumOf { it.unchanged }
    val duplicateRows: Int get() = targets.sumOf { it.duplicateRows }
}

/** Result of confirming an accepted membership plan against the live database. */
sealed interface VocabularyMembershipApplyOutcome {
    data class Applied(val summary: VocabularyMembershipAppliedSummary) :
        VocabularyMembershipApplyOutcome

    data class Stale(val reason: String) : VocabularyMembershipApplyOutcome

    data class Failed(val reason: String) : VocabularyMembershipApplyOutcome
}

/** Result of explicitly clearing one group's memberships. */
sealed interface VocabularyGroupClearOutcome {
    data class Cleared(
        val language: String,
        val groupKey: String,
        val displayName: String,
        val removedMembers: Int,
    ) : VocabularyGroupClearOutcome

    data class Failed(val reason: String) : VocabularyGroupClearOutcome
}

/**
 * True when the live group definition or relevant membership state no longer
 * matches the snapshot the plan was built from. Any change to a planned target
 * group's definition (`displayName`, `selected`, existence) or to whether a
 * planned headword is already a member requires a fresh preview. Unrelated
 * groups and unrelated members never invalidate the plan.
 */
fun vocabularyMembershipPlanIsStale(
    plan: VocabularyMembershipPlan,
    live: VocabularyMembershipSnapshot,
): Boolean {
    for (target in plan.targets) {
        val key = target.key
        val expected = plan.priorSnapshot.targets[key] ?: VocabularyMembershipTargetSnapshot()
        val actual = live.targets[key] ?: VocabularyMembershipTargetSnapshot()
        if (actual != expected) return true
    }
    return false
}

/**
 * Builds one deterministic plan from the valid rows of a preview: groups by
 * `(language, groupKey)`, then deduplicates headwords inside each target while
 * keeping their original source row numbers for duplicate reporting.
 */
fun buildVocabularyMembershipPlan(
    validRows: List<VocabularyValidRow>,
    snapshot: VocabularyMembershipSnapshot,
): VocabularyMembershipPlan {
    val order = ArrayList<VocabularyMembershipTargetKey>()
    val incomingNames = HashMap<VocabularyMembershipTargetKey, String>()
    val membersByTarget =
        LinkedHashMap<VocabularyMembershipTargetKey, LinkedHashMap<String, MutableList<VocabularyValidRow>>>()

    for (row in validRows) {
        val groupKey = row.groupKey?.takeIf { it.isNotBlank() } ?: continue
        val key = VocabularyMembershipTargetKey(row.language.tag, groupKey)
        val members = membersByTarget.getOrPut(key) {
            order += key
            incomingNames[key] = row.groupDisplayName
                ?.let { VocabularyGroupPolicy.displayName(it) }
                ?.takeIf { it.isNotEmpty() }
                ?: groupKey
            LinkedHashMap()
        }
        members.getOrPut(row.normalizedForm) { mutableListOf() } += row
    }

    val targets = order.map { key ->
        val prior = snapshot.targets[key] ?: VocabularyMembershipTargetSnapshot()
        val stored = prior.group
        val members = membersByTarget.getValue(key).map { (normalizedForm, rows) ->
            VocabularyMembershipMemberPlan(
                normalizedForm = normalizedForm,
                displayForm = rows.first().displayForm,
                alreadyMember = normalizedForm in prior.existingMemberForms,
                sourceRowNumbers = rows.map { it.sourceRowNumber },
            )
        }
        VocabularyMembershipTargetPlan(
            language = key.language,
            groupKey = key.groupKey,
            displayName = stored?.displayName ?: incomingNames.getValue(key),
            groupExistedBefore = stored != null,
            priorDisplayName = stored?.displayName,
            priorSelected = stored?.selected ?: false,
            members = members,
        )
    }

    val priorTargets = LinkedHashMap<VocabularyMembershipTargetKey, VocabularyMembershipTargetSnapshot>()
    for (target in targets) {
        priorTargets[target.key] =
            snapshot.targets[target.key] ?: VocabularyMembershipTargetSnapshot()
    }

    return VocabularyMembershipPlan(
        targets = targets,
        priorSnapshot = VocabularyMembershipSnapshot(priorTargets),
        totalValidRows = validRows.size,
    )
}
