package com.lyricautopsy.app.vocabulary

/**
 * Ticket 09 · Database guide §3
 *
 * Pure, read-only combined import plan: one accepted file applied to both the
 * reference dictionary and group memberships from the same valid rows. Both
 * sub-plans carry their own prior snapshot so the single write transaction can
 * recheck dictionary revisions/entries and group definitions/memberships
 * before committing either use.
 */
data class VocabularyCombinedImportPlan(
    val dictionaryPlan: VocabularyDictionaryPlan,
    val membershipPlan: VocabularyMembershipPlan,
) {
    /** Accepted input rows shared by both uses (rejected rows are excluded). */
    val validRowCount: Int get() = membershipPlan.totalValidRows

    /** Distinct new dictionary heads. */
    val newHeads: Int get() = dictionaryPlan.additions

    /** Distinct heads already present in the dictionary. */
    val matchedHeads: Int get() = dictionaryPlan.matches

    val updatedHeads: Int get() = dictionaryPlan.updated
    val retainedHeads: Int get() = dictionaryPlan.retained

    /** Existing fields whose proposed value conflicts with the stored value. */
    val fieldConflicts: Int get() = dictionaryPlan.changedFields

    val membershipTargetCount: Int get() = membershipPlan.targetCount
    val membershipAdditions: Int get() = membershipPlan.additions
    val membershipUnchanged: Int get() = membershipPlan.unchanged
    val hasChanges: Boolean get() = dictionaryPlan.hasChanges || membershipPlan.hasChanges

    fun summary(): VocabularyCombinedAppliedSummary = VocabularyCombinedAppliedSummary(
        dictionary = dictionaryPlan.summary(),
        membership = membershipPlan.summary(),
        validRowCount = validRowCount,
    )
}

/** Applied counts for a committed combined import across both uses. */
data class VocabularyCombinedAppliedSummary(
    val dictionary: VocabularyDictionaryAppliedSummary,
    val membership: VocabularyMembershipAppliedSummary,
    val validRowCount: Int,
) {
    val newHeads: Int get() = dictionary.additions
    val matchedHeads: Int get() = dictionary.matches
    val updatedHeads: Int get() = dictionary.updated
    val retainedHeads: Int get() = dictionary.retained
    val fieldConflicts: Int get() = dictionary.changedFields
    val membershipTargetCount: Int get() = membership.targetCount
    val membershipAdditions: Int get() = membership.additions
    val membershipUnchanged: Int get() = membership.unchanged
}

/** Result of confirming a combined plan against the live database. */
sealed interface VocabularyCombinedApplyOutcome {
    data class Applied(val summary: VocabularyCombinedAppliedSummary) :
        VocabularyCombinedApplyOutcome

    data class Stale(val reason: String) : VocabularyCombinedApplyOutcome

    data class Failed(val reason: String) : VocabularyCombinedApplyOutcome
}
