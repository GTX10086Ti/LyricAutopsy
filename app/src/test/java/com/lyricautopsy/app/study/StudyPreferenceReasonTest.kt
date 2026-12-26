package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.Familiarity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 14 pure reason/display policy: inclusion by group or force, exclusion
 * by group or ignore, group badges, mastery effect on new cards and the
 * `inNextQueue` summary for every eligibility row.
 */
class StudyPreferenceReasonTest {
    private val ielts = LexemeGroupMembership("ielts", "IELTS", selected = true)
    private val cet4 = LexemeGroupMembership("cet-4", "CET-4", selected = false)
    private val cet6 = LexemeGroupMembership("cet-6", "CET-6", selected = false)
    private val selectedIelts = listOf(ielts)

    private fun row(
        preference: StudyPreference = StudyPreference.FOLLOW,
        familiarity: Familiarity = Familiarity.UNKNOWN,
        inScope: Boolean = true,
        marked: Boolean = true,
        isNew: Boolean = false,
        isDue: Boolean = false,
        dueAt: Long? = null,
    ) = StudyScopeRow(
        lexemeId = 1L,
        language = "en",
        normalizedForm = "rain",
        preference = preference.storageKey,
        familiarity = familiarity.storageKey,
        dueAt = dueAt,
        inScope = if (inScope) 1 else 0,
        marked = if (marked) 1 else 0,
        isNew = if (isNew) 1 else 0,
        isDue = if (isDue) 1 else 0,
    )

    @Test
    fun `follow uses all or selected group membership and force ignore win first`() {
        assertTrue(StudyEligibilityReason.effectiveInScope(StudyPreference.FOLLOW, ScopeMode.ALL, false))
        assertTrue(StudyEligibilityReason.effectiveInScope(StudyPreference.FOLLOW, ScopeMode.SELECTED, true))
        assertFalse(StudyEligibilityReason.effectiveInScope(StudyPreference.FOLLOW, ScopeMode.SELECTED, false))
        assertTrue(StudyEligibilityReason.effectiveInScope(StudyPreference.FORCE, ScopeMode.SELECTED, false))
        assertTrue(StudyEligibilityReason.effectiveInScope(StudyPreference.FORCE, ScopeMode.ALL, false))
        assertFalse(StudyEligibilityReason.effectiveInScope(StudyPreference.IGNORE, ScopeMode.ALL, true))
        assertFalse(StudyEligibilityReason.effectiveInScope(StudyPreference.IGNORE, ScopeMode.SELECTED, true))
    }

    @Test
    fun `follow reason names the matched selected group or explains the skip`() {
        val included = StudyEligibilityReason.preferenceReason(
            StudyPreference.FOLLOW, ScopeMode.SELECTED, listOf(ielts, cet4), selectedIelts,
        )
        assertTrue(included.contains("跟随分组"))
        assertTrue(included.contains("IELTS"))
        assertTrue(included.contains("已纳入学习范围"))

        val excluded = StudyEligibilityReason.preferenceReason(
            StudyPreference.FOLLOW, ScopeMode.SELECTED, listOf(cet4), selectedIelts,
        )
        assertTrue(excluded.contains("不属于已选分组"))
        assertTrue(excluded.contains("IELTS"))
        assertTrue(excluded.contains("未纳入学习范围"))

        val emptySelection = StudyEligibilityReason.preferenceReason(
            StudyPreference.FOLLOW, ScopeMode.SELECTED, listOf(cet4), emptyList(),
        )
        assertTrue(emptySelection.contains("未选择任何分组"))

        val all = StudyEligibilityReason.preferenceReason(
            StudyPreference.FOLLOW, ScopeMode.ALL, emptyList(), selectedIelts,
        )
        assertTrue(all.contains("全部词条"))
        assertTrue(all.contains("已纳入学习范围"))
    }

    @Test
    fun `force and ignore reasons explain inclusion and retained access`() {
        val force = StudyEligibilityReason.preferenceReason(
            StudyPreference.FORCE, ScopeMode.SELECTED, listOf(cet4), selectedIelts,
        )
        assertTrue(force.contains("强制学习"))
        assertTrue(force.contains("已纳入学习范围"))
        assertTrue(force.contains("已掌握"))

        val ignore = StudyEligibilityReason.preferenceReason(
            StudyPreference.IGNORE, ScopeMode.SELECTED, listOf(ielts), selectedIelts,
        )
        assertTrue(ignore.contains("忽略"))
        assertTrue(ignore.contains("移出学习范围"))
        assertTrue(ignore.contains("保留查询、听力与学习历史"))
        assertTrue(ignore.contains("到期日不变"))
    }

    @Test
    fun `group badges dedupe display names and fall back to no group`() {
        assertEquals(listOf("IELTS", "CET-4"), StudyEligibilityReason.groupBadges(listOf(ielts, cet4, ielts)))
        assertEquals("IELTS、CET-4", StudyEligibilityReason.groupBadgeText(listOf(ielts, cet4)))
        assertEquals("暂无分组", StudyEligibilityReason.groupBadgeText(emptyList()))
        assertEquals(emptyList<String>(), StudyEligibilityReason.groupBadges(listOf(cet4.copy(displayName = " "))))
    }

    @Test
    fun `mastery explains new card effect and due review survival`() {
        val masteredUnrated = StudyEligibilityReason.masteryReason(
            Familiarity.KNOWN, inScope = true, isDue = false, isNew = false,
        )
        assertTrue(masteredUnrated.contains("已掌握"))
        assertTrue(masteredUnrated.contains("不会作为新词"))

        val masteredDue = StudyEligibilityReason.masteryReason(
            Familiarity.KNOWN, inScope = true, isDue = true, isNew = false,
        )
        assertTrue(masteredDue.contains("已掌握"))
        assertTrue(masteredDue.contains("已到期的复习仍会进入复习队列"))

        val newCard = StudyEligibilityReason.masteryReason(
            Familiarity.UNKNOWN, inScope = true, isDue = false, isNew = true,
        )
        assertTrue(newCard.contains("未知"))
        assertTrue(newCard.contains("新词"))
        assertTrue(newCard.contains("下一轮复习"))

        val future = StudyEligibilityReason.masteryReason(
            Familiarity.LEARNING, inScope = true, isDue = false, isNew = false,
        )
        assertTrue(future.contains("学习中"))
        assertTrue(future.contains("尚未到期"))

        val outOfScope = StudyEligibilityReason.masteryReason(
            Familiarity.UNKNOWN, inScope = false, isDue = false, isNew = false,
        )
        assertTrue(outOfScope.contains("不在当前学习范围内"))
    }

    @Test
    fun `explain mirrors the projection for in-scope new due future mastered and ignored rows`() {
        val newCard = StudyEligibilityReason.explain(
            row = row(inScope = false, isNew = false),
            memberGroups = listOf(cet4),
            selectedGroups = selectedIelts,
            scopeMode = ScopeMode.SELECTED,
        )
        assertFalse(newCard.inScope)
        assertFalse(newCard.inNextQueue)
        assertEquals("CET-4", newCard.groupBadgeText)
        assertTrue(newCard.masteryReason.contains("不在当前学习范围内"))

        val forcedNew = StudyEligibilityReason.explain(
            row = row(preference = StudyPreference.FORCE, inScope = true, isNew = true),
            memberGroups = listOf(cet4),
            selectedGroups = emptyList(),
            scopeMode = ScopeMode.SELECTED,
        )
        assertTrue(forcedNew.inScope)
        assertTrue(forcedNew.inNextQueue)
        assertTrue(forcedNew.preferenceReason.contains("强制学习"))
        assertTrue(forcedNew.masteryReason.contains("新词"))

        val forcedFuture = StudyEligibilityReason.explain(
            row = row(preference = StudyPreference.FORCE, inScope = true),
            memberGroups = listOf(cet4),
            selectedGroups = emptyList(),
            scopeMode = ScopeMode.SELECTED,
        )
        assertTrue(forcedFuture.inScope)
        assertFalse(forcedFuture.inNextQueue) // in range but never made due
        assertTrue(forcedFuture.masteryReason.contains("尚未到期"))

        val forcedMastered = StudyEligibilityReason.explain(
            row = row(preference = StudyPreference.FORCE, familiarity = Familiarity.KNOWN, inScope = true),
            memberGroups = listOf(cet4),
            selectedGroups = emptyList(),
            scopeMode = ScopeMode.SELECTED,
        )
        assertTrue(forcedMastered.inScope)
        assertFalse(forcedMastered.inNextQueue) // unrated mastered is never new
        assertTrue(forcedMastered.masteryReason.contains("不会作为新词"))

        val masteredDue = StudyEligibilityReason.explain(
            row = row(familiarity = Familiarity.KNOWN, inScope = true, marked = false, isDue = true, dueAt = 1_700_000_000_000L),
            memberGroups = listOf(ielts),
            selectedGroups = selectedIelts,
            scopeMode = ScopeMode.SELECTED,
        )
        assertTrue(masteredDue.inScope)
        assertTrue(masteredDue.inNextQueue) // due at the reference instant still reviews
        assertTrue(masteredDue.masteryReason.contains("已到期的复习仍会进入复习队列"))
        assertTrue(masteredDue.preferenceReason.contains("属于已选分组 IELTS"))

        val ignoredDue = StudyEligibilityReason.explain(
            row = row(preference = StudyPreference.IGNORE, inScope = false, isDue = false),
            memberGroups = listOf(ielts),
            selectedGroups = selectedIelts,
            scopeMode = ScopeMode.SELECTED,
        )
        assertFalse(ignoredDue.inScope)
        assertFalse(ignoredDue.inNextQueue)
        assertTrue(ignoredDue.preferenceReason.contains("忽略"))
        assertEquals("暂无分组", StudyEligibilityReason.groupBadgeText(emptyList()))
    }
}
