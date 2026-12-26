package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.Familiarity

/**
 * One group membership badge for a learning record: the membership join of
 * `vocabulary_memberships` and its `vocabulary_groups` definition. [selected]
 * is the group's persisted selection flag for its language.
 */
data class LexemeGroupMembership(
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
)

/**
 * Ticket 14 · the effective explanation shown below the separate **学习偏好**
 * and **熟悉度** controls on a Lexeme's detail view.
 *
 * Every field derives from the shared [StudyScopeRow] projection plus the
 * observed memberships/scope mode; nothing here re-derives eligibility with a
 * competing rule. [inScope] mirrors the projection's trust in preferences,
 * [preferenceReason] explains inclusion by group/force or exclusion by
 * group/ignore, and [masteryReason] explains the effect of mastery on new cards
 * (a mastered card never becomes new; a due review still reviews).
 */
data class StudyEligibilityExplanation(
    val inScope: Boolean,
    val groupBadges: List<String>,
    val groupBadgeText: String,
    val preferenceReason: String,
    val masteryReason: String,
    /** True when the card is in scope and currently new or due at the reference instant. */
    val inNextQueue: Boolean,
)

/**
 * Pure reason/display policy for Ticket 14. Shared by the detail view and JVM
 * tests; never writes or queries anything.
 */
object StudyEligibilityReason {
    const val NO_GROUP_LABEL: String = "暂无分组"

    /**
     * Preferences win first: IGNORE excludes, FORCE includes outside selected
     * groups, FOLLOW uses the language scope (ALL or a selected-group membership).
     */
    fun effectiveInScope(
        preference: StudyPreference,
        scopeMode: ScopeMode,
        memberOfSelectedGroup: Boolean,
    ): Boolean = when (preference) {
        StudyPreference.IGNORE -> false
        StudyPreference.FORCE -> true
        StudyPreference.FOLLOW -> scopeMode == ScopeMode.ALL || memberOfSelectedGroup
    }

    fun groupBadges(groups: List<LexemeGroupMembership>): List<String> =
        groups.asSequence()
            .map { it.displayName.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    fun groupBadgeText(groups: List<LexemeGroupMembership>): String =
        groupBadges(groups).joinToString("、").ifEmpty { NO_GROUP_LABEL }

    fun preferenceReason(
        preference: StudyPreference,
        scopeMode: ScopeMode,
        memberGroups: List<LexemeGroupMembership>,
        selectedGroups: List<LexemeGroupMembership>,
    ): String {
        val selectedMemberNames = memberGroups
            .filter { it.selected }
            .asSequence()
            .map { it.displayName.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        val selectedGroupNames = selectedGroups.asSequence()
            .map { it.displayName.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        return when (preference) {
            StudyPreference.FORCE ->
                "强制学习：不受已选分组限制，已纳入学习范围；不会提前到期，也不会把已掌握词变为新词"
            StudyPreference.IGNORE ->
                "忽略：不参与自动学习，已移出学习范围；保留查询、听力与学习历史，到期日不变"
            StudyPreference.FOLLOW -> when {
                scopeMode == ScopeMode.ALL ->
                    "跟随分组：当前范围为全部词条，已纳入学习范围"
                selectedMemberNames.isNotEmpty() ->
                    "跟随分组：属于已选分组 ${selectedMemberNames.joinToString("、")}，已纳入学习范围"
                selectedGroupNames.isNotEmpty() ->
                    "跟随分组：不属于已选分组 ${selectedGroupNames.joinToString("、")}，未纳入学习范围"
                else ->
                    "跟随分组：当前未选择任何分组，未纳入学习范围"
            }
        }
    }

    fun masteryReason(
        familiarity: Familiarity,
        inScope: Boolean,
        isDue: Boolean,
        isNew: Boolean,
    ): String {
        val label = when (familiarity) {
            Familiarity.UNKNOWN -> "未知"
            Familiarity.LEARNING -> "学习中"
            Familiarity.KNOWN -> "已掌握"
        }
        return when {
            familiarity == Familiarity.KNOWN && isDue ->
                "已掌握：不会作为新词引入；已到期的复习仍会进入复习队列"
            familiarity == Familiarity.KNOWN && inScope ->
                "已掌握：不会作为新词引入；有到期复习时仍会进入复习队列"
            familiarity == Familiarity.KNOWN ->
                "已掌握：不在当前学习范围内，不会作为新词引入"
            !inScope ->
                "$label：不在当前学习范围内，不会进入下一轮复习"
            isDue ->
                "$label：已有复习记录且已到期，会进入下一轮复习"
            isNew ->
                "$label：新词，会在下一轮复习中引入"
            else ->
                "$label：已有复习记录且尚未到期，暂不进入下一轮复习"
        }
    }

    /**
     * Explains the observed projection row. [row] already carries the SQL
     * `inScope`/`isDue`/`isNew` decisions at the same reference instant.
     */
    fun explain(
        row: StudyScopeRow,
        memberGroups: List<LexemeGroupMembership>,
        selectedGroups: List<LexemeGroupMembership>,
        scopeMode: ScopeMode,
    ): StudyEligibilityExplanation {
        val preference = StudyPreference.fromStorageKey(row.preference)
        val familiarity = Familiarity.fromStorageKey(row.familiarity)
        val badges = groupBadges(memberGroups)
        return StudyEligibilityExplanation(
            inScope = row.isInScope,
            groupBadges = badges,
            groupBadgeText = badges.joinToString("、").ifEmpty { NO_GROUP_LABEL },
            preferenceReason = preferenceReason(
                preference = preference,
                scopeMode = scopeMode,
                memberGroups = memberGroups,
                selectedGroups = selectedGroups,
            ),
            masteryReason = masteryReason(
                familiarity = familiarity,
                inScope = row.isInScope,
                isDue = row.isDueCard,
                isNew = row.isNewCard,
            ),
            inNextQueue = row.isInScope && (row.isNewCard || row.isDueCard),
        )
    }
}
