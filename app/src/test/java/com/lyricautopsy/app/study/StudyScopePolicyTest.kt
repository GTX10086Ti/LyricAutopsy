package com.lyricautopsy.app.study

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 13 pure policy: proposal math, union/dedup, mode transitions and staleness. */
class StudyScopePolicyTest {
    private val afterTheRain = listOf(
        ScopeLexemeCandidate(1L, "happy"),
        ScopeLexemeCandidate(2L, "harbor"),
        ScopeLexemeCandidate(3L, "fade"),
        ScopeLexemeCandidate(4L, "quiet"),
        ScopeLexemeCandidate(5L, "rain"),
        ScopeLexemeCandidate(6L, "light"),
        ScopeLexemeCandidate(7L, "dream"),
        ScopeLexemeCandidate(8L, "silver"),
    )
    private val memberships = mapOf(
        "ielts" to setOf("happy", "harbor", "fade", "quiet"),
        "cet-4" to setOf("happy", "rain", "light", "dream"),
        "cet-6" to setOf("harbor", "silver"),
    )

    @Test
    fun `ielts plus cet-4 previews seven with happy counted once`() {
        val ieltsOnly = StudyScopePolicy.proposedScopeCount(
            afterTheRain, ScopeMode.SELECTED, setOf("ielts"), memberships,
        )
        val combined = StudyScopePolicy.proposedScopeCount(
            afterTheRain, ScopeMode.SELECTED, setOf("ielts", "cet-4"), memberships,
        )
        val ids = StudyScopePolicy.proposedInScopeLexemeIds(
            afterTheRain, ScopeMode.SELECTED, setOf("ielts", "cet-4"), memberships,
        )

        assertEquals(4, ieltsOnly)
        assertEquals(7, combined)
        assertEquals(7, ids.size)
        assertTrue(1L in ids) // happy appears in both groups, still one card
        assertFalse(8L in ids) // silver belongs to CET-6 only; membership is never inferred
    }

    @Test
    fun `union deduplicates overlapping group forms and ignores unselected groups`() {
        val forms = StudyScopePolicy.unionMemberForms(setOf("ielts", "cet-4"), memberships)
        assertEquals(7, forms.size)
        assertTrue("happy" in forms)
        assertFalse("silver" in forms)
        assertEquals(emptySet<String>(), StudyScopePolicy.unionMemberForms(emptySet(), memberships))
    }

    @Test
    fun `mode transitions keep prior selected groups and empty selection is explicit`() {
        val draft = ScopeDraftSelection(mode = ScopeMode.SELECTED, selectedKeys = setOf("ielts", "cet-4"))
        val all = StudyScopePolicy.switchMode(draft, ScopeMode.ALL)

        assertEquals(ScopeMode.ALL, all.mode)
        assertEquals(setOf("ielts", "cet-4"), all.selectedKeys)
        assertEquals(8, StudyScopePolicy.proposedScopeCount(afterTheRain, all.mode, all.selectedKeys, memberships))

        val back = StudyScopePolicy.switchMode(all, ScopeMode.SELECTED)
        assertEquals(7, StudyScopePolicy.proposedScopeCount(afterTheRain, back.mode, back.selectedKeys, memberships))

        val empty = ScopeDraftSelection(mode = ScopeMode.SELECTED, selectedKeys = emptySet())
        assertEquals(0, StudyScopePolicy.proposedScopeCount(afterTheRain, empty.mode, empty.selectedKeys, memberships))
        assertEquals(8, StudyScopePolicy.proposedScopeCount(afterTheRain, ScopeMode.ALL, empty.selectedKeys, memberships))
    }

    @Test
    fun `toggle adds and removes one group key without touching the mode`() {
        val start = ScopeDraftSelection(mode = ScopeMode.ALL)
        val added = StudyScopePolicy.toggleGroup(start, "ielts")
        val both = StudyScopePolicy.toggleGroup(added, "cet-4")
        val removed = StudyScopePolicy.toggleGroup(both, "ielts")

        assertEquals(ScopeMode.ALL, both.mode)
        assertEquals(setOf("ielts", "cet-4"), both.selectedKeys)
        assertEquals(setOf("cet-4"), removed.selectedKeys)
    }

    @Test
    fun `force includes outside selection ignore excludes inside and follow uses selection`() {
        val lexemes = listOf(
            ScopeLexemeCandidate(1L, "happy", StudyPreference.FOLLOW),
            ScopeLexemeCandidate(2L, "rain", StudyPreference.FORCE),
            ScopeLexemeCandidate(3L, "harbor", StudyPreference.IGNORE),
            ScopeLexemeCandidate(4L, "fade", StudyPreference.FOLLOW),
        )
        val map = mapOf("ielts" to setOf("happy", "harbor", "fade"))

        val selected = StudyScopePolicy.proposedInScopeLexemeIds(
            lexemes, ScopeMode.SELECTED, setOf("ielts"), map,
        )
        assertEquals(setOf(1L, 2L, 4L), selected)

        val empty = StudyScopePolicy.proposedInScopeLexemeIds(
            lexemes, ScopeMode.SELECTED, emptySet(), map,
        )
        assertEquals(setOf(2L), empty) // only the FORCE exception remains

        val all = StudyScopePolicy.proposedInScopeLexemeIds(
            lexemes, ScopeMode.ALL, emptySet(), map,
        )
        assertEquals(setOf(1L, 2L, 4L), all) // IGNORE still excludes in ALL
    }

    @Test
    fun `snapshot comparison detects group membership and mode changes`() {
        val base = ScopeSnapshot(
            language = "en",
            mode = ScopeMode.SELECTED,
            groups = listOf(
                ScopeGroupSnapshot("cet-4", "CET-4", selected = false),
                ScopeGroupSnapshot("ielts", "IELTS", selected = true),
            ),
            memberships = listOf(
                ScopeMembershipSnapshot("ielts", "happy"),
                ScopeMembershipSnapshot("ielts", "rain"),
            ),
        )
        assertFalse(StudyScopePolicy.proposalIsStale(base, base.copy()))
        assertTrue(
            StudyScopePolicy.proposalIsStale(
                base,
                base.copy(memberships = base.memberships + ScopeMembershipSnapshot("ielts", "light")),
            ),
        )
        assertTrue(
            StudyScopePolicy.proposalIsStale(
                base,
                base.copy(groups = base.groups.map { it.copy(selected = !it.selected) }),
            ),
        )
        assertTrue(
            StudyScopePolicy.proposalIsStale(base, base.copy(mode = ScopeMode.ALL)),
        )
    }

    @Test
    fun `same headword peers inherit group membership but keep individual preferences`() {
        val memberships = mapOf("n5" to setOf("生"))
        val lexemes = listOf(
            ScopeLexemeCandidate(1L, "生", StudyPreference.FOLLOW),
            ScopeLexemeCandidate(2L, "生", StudyPreference.IGNORE),
            ScopeLexemeCandidate(3L, "生", StudyPreference.FORCE),
        )

        assertEquals(
            setOf(1L, 3L),
            StudyScopePolicy.proposedInScopeLexemeIds(
                lexemes, ScopeMode.SELECTED, setOf("n5"), memberships,
            ),
        )
        // Without the selected group only the FORCE peer remains eligible.
        assertEquals(
            setOf(3L),
            StudyScopePolicy.proposedInScopeLexemeIds(
                lexemes, ScopeMode.SELECTED, emptySet(), memberships,
            ),
        )
        // Swapping preferences swaps the eligible peers; the headword is not the identity.
        val swapped = listOf(
            ScopeLexemeCandidate(1L, "生", StudyPreference.IGNORE),
            ScopeLexemeCandidate(2L, "生", StudyPreference.FORCE),
            ScopeLexemeCandidate(3L, "生", StudyPreference.FOLLOW),
        )
        assertEquals(
            setOf(2L, 3L),
            StudyScopePolicy.proposedInScopeLexemeIds(
                swapped, ScopeMode.SELECTED, setOf("n5"), memberships,
            ),
        )
    }

    @Test
    fun `language normalization falls back to English for unsupported tags`() {
        assertEquals(SupportedLanguage.JAPANESE, StudyScopePolicy.normalizeLanguage("ja"))
        assertEquals(SupportedLanguage.ENGLISH, StudyScopePolicy.normalizeLanguage("en"))
        assertEquals(SupportedLanguage.ENGLISH, StudyScopePolicy.normalizeLanguage(null))
        assertEquals(SupportedLanguage.ENGLISH, StudyScopePolicy.normalizeLanguage("fr"))
    }
}
