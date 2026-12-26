package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 08 · pure group-membership planning: matched and unmatched heads,
 * actual additions per target group, duplicate rows, shared words across
 * groups, language isolation, group-name normalization, definition
 * preservation and stale-plan detection.
 */
class VocabularyMembershipPlanTest {
    private fun membershipRows(
        source: String,
        mapping: VocabularyColumnMapping,
        destinationGroup: String? = null,
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = false, membership = true),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
                destinationGroup = destinationGroup,
            ),
        )
        assertTrue("unexpected blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private fun storedGroup(
        language: String,
        key: String,
        displayName: String,
        selected: Boolean = false,
    ): VocabularyStoredGroup = VocabularyStoredGroup(language, key, displayName, selected)

    @Test
    fun classifiesAdditionsMatchesDuplicatesAndTargetsWithoutMixingLanguages() {
        val rows = membershipRows(
            "headword,language,group\n" +
                "happy,en,IELTS\n" +
                "Happy,en,ielts\n" +
                "rain,en,IELTS\n" +
                "saw,en,IELTS\n" +
                "saw,en,CET-4\n" +
                "saw,ja,IELTS\n",
            VocabularyColumnMapping(headword = 0, language = 1, group = 2),
        )
        val enIelts = VocabularyMembershipTargetKey("en", "ielts")
        val enCet4 = VocabularyMembershipTargetKey("en", "cet-4")
        val jaIelts = VocabularyMembershipTargetKey("ja", "ielts")
        val snapshot = VocabularyMembershipSnapshot(
            targets = mapOf(
                enIelts to VocabularyMembershipTargetSnapshot(
                    group = storedGroup("en", "ielts", "IELTS 词汇", selected = true),
                    existingMemberForms = setOf("happy", "rain"),
                ),
                enCet4 to VocabularyMembershipTargetSnapshot(
                    group = storedGroup("en", "cet-4", "CET-4"),
                    existingMemberForms = emptySet(),
                ),
            ),
        )

        val plan = buildVocabularyMembershipPlan(rows, snapshot)
        assertEquals(3, plan.targetCount)
        assertEquals(2, plan.existingGroupCount)
        assertEquals(1, plan.groupCreationCount)
        assertEquals(3, plan.additions)
        assertEquals(2, plan.unchanged)
        assertEquals(1, plan.duplicateRows)
        assertEquals(5, plan.distinctMembers)
        assertEquals(6, plan.totalValidRows)
        assertTrue(plan.hasChanges)
        assertEquals(listOf(enIelts, enCet4, jaIelts), plan.targets.map { it.key })

        // Existing definition wins over the file's spelling; the file keeps the
        // duplicate source row numbers for reporting.
        val ielts = plan.targets[0]
        assertEquals("IELTS 词汇", ielts.displayName)
        assertTrue(ielts.groupExistedBefore)
        assertTrue(ielts.priorSelected)
        assertEquals(listOf("happy", "rain", "saw"), ielts.members.map { it.normalizedForm })
        val happy = ielts.members.first()
        assertTrue(happy.alreadyMember)
        assertEquals(listOf(2, 3), happy.sourceRowNumbers)
        assertEquals(listOf("saw"), ielts.additions.map { it.normalizedForm })
        assertEquals(listOf("happy", "rain"), ielts.unchanged.map { it.normalizedForm })

        // Shared word across groups stays one member per group.
        val cet4 = plan.targets[1]
        assertEquals("CET-4", cet4.displayName)
        assertEquals(listOf("saw"), cet4.additions.map { it.normalizedForm })
        assertEquals(0, cet4.unchanged.size)

        // Identical spelling in Japanese is a separate target and new group.
        val ja = plan.targets[2]
        assertEquals("ja", ja.language)
        assertEquals("ielts", ja.groupKey)
        assertEquals("IELTS", ja.displayName)
        assertFalse(ja.groupExistedBefore)
        assertNull(ja.priorDisplayName)
        assertFalse(ja.priorSelected)
        assertEquals(listOf("saw"), ja.additions.map { it.normalizedForm })

        val summary = plan.summary()
        assertEquals(3, summary.targetCount)
        assertEquals(1, summary.groupCreationCount)
        assertEquals(3, summary.additions)
        assertEquals(2, summary.unchanged)
        assertEquals(1, summary.duplicateRows)
        assertEquals(
            listOf(
                VocabularyMembershipTargetAppliedSummary("en", "ielts", "IELTS 词汇", false, 1, 2, 1),
                VocabularyMembershipTargetAppliedSummary("en", "cet-4", "CET-4", false, 1, 0, 0),
                VocabularyMembershipTargetAppliedSummary("ja", "ielts", "IELTS", true, 1, 0, 0),
            ),
            summary.targets,
        )
    }

    @Test
    fun normalizesGroupNamesAndFallsBackToDestinationForBlankGroupCells() {
        val rows = membershipRows(
            "headword,group\nhappy,  My   Daily Words \nrain,\nSaw,  my   daily words \n",
            VocabularyColumnMapping(headword = 0, group = 1),
            destinationGroup = "  Custom   Pack ",
        )
        val plan = buildVocabularyMembershipPlan(rows, VocabularyMembershipSnapshot.EMPTY)
        assertEquals(2, plan.targetCount)
        val first = plan.targets[0]
        assertEquals("my daily words", first.groupKey)
        assertEquals("My Daily Words", first.displayName)
        assertEquals(listOf("happy", "saw"), first.members.map { it.normalizedForm })
        assertEquals(0, first.duplicateRows)
        val fallback = plan.targets[1]
        assertEquals("custom pack", fallback.groupKey)
        assertEquals("Custom Pack", fallback.displayName)
        assertEquals(listOf("rain"), fallback.additions.map { it.normalizedForm })
        assertTrue(plan.groupCreationCount == 2)
        assertEquals(
            "cet-4",
            VocabularyGroupPolicy.normalizeKey("  CET-4 "),
        )

        val headwordOnly = membershipRows(
            "headword\nHappy\nRain\n",
            VocabularyColumnMapping(headword = 0),
            destinationGroup = "  IELTS  ",
        )
        val headwordPlan = buildVocabularyMembershipPlan(headwordOnly, VocabularyMembershipSnapshot.EMPTY)
        assertEquals(1, headwordPlan.targetCount)
        assertEquals("ielts", headwordPlan.targets.single().groupKey)
        assertEquals("IELTS", headwordPlan.targets.single().displayName)
        assertEquals(2, headwordPlan.additions)
        assertEquals(0, headwordPlan.unchanged)

        // Shared headword conventions: noun *saw* never lemmatizes to *see*,
        // and Japanese width variants keep the canonical head form.
        val conventions = buildVocabularyMembershipPlan(
            membershipRows(
                "headword,language,group\nSaw,en,IELTS\nﾌｨﾙﾑ,ja,N5\n",
                VocabularyColumnMapping(headword = 0, language = 1, group = 2),
            ),
            VocabularyMembershipSnapshot.EMPTY,
        )
        val enTarget = conventions.targets.single { it.language == "en" }
        val jaTarget = conventions.targets.single { it.language == "ja" }
        assertEquals("saw", enTarget.members.single().normalizedForm)
        assertEquals("フィルム", jaTarget.members.single().normalizedForm)
    }

    @Test
    fun staleWhenRelevantGroupDefinitionOrMembershipChangesButNotUnrelatedTargets() {
        val rows = membershipRows(
            "headword\nRain\nHappy\n",
            VocabularyColumnMapping(headword = 0),
            destinationGroup = "IELTS",
        )
        val key = VocabularyMembershipTargetKey("en", "ielts")
        val prior = VocabularyMembershipTargetSnapshot(
            group = storedGroup("en", "ielts", "IELTS", selected = false),
            existingMemberForms = setOf("rain"),
        )
        val plan = buildVocabularyMembershipPlan(
            rows,
            VocabularyMembershipSnapshot(mapOf(key to prior)),
        )
        assertEquals(1, plan.additions)
        assertEquals(1, plan.unchanged)

        val liveSame = VocabularyMembershipSnapshot(
            mapOf(
                key to prior.copy(existingMemberForms = setOf("rain")),
                VocabularyMembershipTargetKey("en", "cet-4") to VocabularyMembershipTargetSnapshot(
                    group = storedGroup("en", "cet-4", "CET-4"),
                    existingMemberForms = emptySet(),
                ),
            ),
        )
        assertFalse(vocabularyMembershipPlanIsStale(plan, liveSame))

        // Planned member became a member after preview: additions count would lie.
        assertTrue(
            vocabularyMembershipPlanIsStale(
                plan,
                VocabularyMembershipSnapshot(
                    mapOf(key to prior.copy(existingMemberForms = setOf("rain", "happy"))),
                ),
            ),
        )
        // Group cleared after preview: existing member was removed.
        assertTrue(
            vocabularyMembershipPlanIsStale(
                plan,
                VocabularyMembershipSnapshot(
                    mapOf(key to prior.copy(existingMemberForms = emptySet())),
                ),
            ),
        )
        // Group definition changed (selected flag or display name).
        assertTrue(
            vocabularyMembershipPlanIsStale(
                plan,
                VocabularyMembershipSnapshot(
                    mapOf(key to prior.copy(group = storedGroup("en", "ielts", "IELTS", selected = true))),
                ),
            ),
        )
        assertTrue(
            vocabularyMembershipPlanIsStale(
                plan,
                VocabularyMembershipSnapshot(
                    mapOf(key to prior.copy(group = storedGroup("en", "ielts", "Other"))),
                ),
            ),
        )
        // Group disappeared after preview.
        assertTrue(
            vocabularyMembershipPlanIsStale(
                plan,
                VocabularyMembershipSnapshot(mapOf(key to prior.copy(group = null, existingMemberForms = emptySet()))),
            ),
        )

        // A new planned group invalidates as soon as it appears or is cleared.
        val newPlan = buildVocabularyMembershipPlan(rows, VocabularyMembershipSnapshot.EMPTY)
        assertFalse(vocabularyMembershipPlanIsStale(newPlan, VocabularyMembershipSnapshot.EMPTY))
        assertTrue(
            vocabularyMembershipPlanIsStale(
                newPlan,
                VocabularyMembershipSnapshot(
                    mapOf(key to VocabularyMembershipTargetSnapshot(storedGroup("en", "ielts", "IELTS"))),
                ),
            ),
        )
    }

    @Test
    fun repeatedPlanIsANoOpAndEmptyInputsProduceEmptySummary() {
        val rows = membershipRows(
            "headword\nHappy\nRain\nRain\n",
            VocabularyColumnMapping(headword = 0),
            destinationGroup = "IELTS",
        )
        val key = VocabularyMembershipTargetKey("en", "ielts")
        val snapshot = VocabularyMembershipSnapshot(
            mapOf(
                key to VocabularyMembershipTargetSnapshot(
                    group = storedGroup("en", "ielts", "IELTS"),
                    existingMemberForms = setOf("happy", "rain"),
                ),
            ),
        )
        val repeated = buildVocabularyMembershipPlan(rows, snapshot)
        assertEquals(0, repeated.additions)
        assertEquals(2, repeated.unchanged)
        assertEquals(1, repeated.duplicateRows)
        assertFalse(repeated.hasChanges)
        assertEquals(0, repeated.summary().additions)
        assertEquals(2, repeated.summary().unchanged)

        val empty = buildVocabularyMembershipPlan(emptyList(), VocabularyMembershipSnapshot.EMPTY)
        assertEquals(0, empty.targetCount)
        assertEquals(0, empty.additions)
        assertFalse(empty.hasChanges)
        assertTrue(empty.summary().targets.isEmpty())
        assertFalse(vocabularyMembershipPlanIsStale(empty, VocabularyMembershipSnapshot.EMPTY))
    }
}
