package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 09 · pure combined planning: accepted rows feed both uses, rejected
 * rows feed neither, the combined summary distinguishes input rows, new or
 * matched heads, field conflicts and membership additions, and changing the
 * file/purpose/mapping invalidates acknowledgment.
 */
class VocabularyCombinedImportPlanTest {
    private val groupName = "通勤词汇"
    private val groupKey = VocabularyGroupPolicy.normalizeKey(groupName)
    private val mapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
    )
    private val configuration = VocabularyImportConfiguration(
        delimiter = VocabularyImportDelimiter.CSV,
        hasHeaders = true,
        uses = VocabularyImportUses(dictionary = true, membership = true),
        mapping = mapping,
        defaultLanguage = SupportedLanguage.ENGLISH,
        destinationGroup = groupName,
    )
    private val commuteCsv = "headword,language,pos,meaning,ipa\n" +
        "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
        "happy,en,adjective,快乐,\n" +
        "habit,en,noun,旧习,\n" +
        "rain,en,noun,雨,\n" +
        ",en,noun,缺少,\n"

    @Test
    fun combinedPlanDistinguishesInputRowsHeadsConflictsAndMembershipAdditions() {
        val preview = previewVocabularyImport(commuteCsv, configuration)
        assertTrue(preview.blockers.isEmpty())
        assertEquals(4, preview.validRowCount)
        assertEquals(1, preview.rejectedRowCount)
        assertEquals(6, preview.rejectedRows.single().sourceRowNumber)
        assertFalse(preview.canConfirm(errorsAcknowledged = false))
        assertTrue(preview.canConfirm(errorsAcknowledged = true))

        val dictionarySnapshot = VocabularyDictionarySnapshot(
            entries = mapOf(
                VocabularyHeadIdentity("en", "happy") to VocabularyStoredEntry(
                    "en", "happy", "happy",
                    listOf(VocabularySenseTuple.normalized("adjective", "高兴", "/ˈhæpi/", null)),
                ),
                VocabularyHeadIdentity("en", "habit") to VocabularyStoredEntry(
                    "en", "habit", "habit",
                    listOf(VocabularySenseTuple.normalized("noun", "习惯", "/ˈhæbɪt/", null)),
                ),
                VocabularyHeadIdentity("en", "rain") to VocabularyStoredEntry(
                    "en", "rain", "rain",
                    listOf(VocabularySenseTuple.normalized("noun", "雨", null, null)),
                ),
            ),
            revisions = mapOf("en" to 2L),
        )
        val membershipSnapshot = VocabularyMembershipSnapshot(
            targets = mapOf(
                VocabularyMembershipTargetKey("en", groupKey) to VocabularyMembershipTargetSnapshot(
                    group = VocabularyStoredGroup("en", groupKey, groupName, selected = true),
                ),
            ),
        )
        val plan = VocabularyCombinedImportPlan(
            dictionaryPlan = buildVocabularyDictionaryPlan(
                validRows = preview.validRows,
                snapshot = dictionarySnapshot,
            ),
            membershipPlan = buildVocabularyMembershipPlan(
                validRows = preview.validRows,
                snapshot = membershipSnapshot,
            ),
        )

        assertEquals(4, plan.validRowCount)
        assertEquals(1, plan.newHeads)
        assertEquals(3, plan.matchedHeads)
        assertEquals(2, plan.updatedHeads)
        assertEquals(1, plan.retainedHeads)
        assertEquals(2, plan.fieldConflicts)
        assertEquals(1, plan.membershipTargetCount)
        assertEquals(4, plan.membershipAdditions)
        assertEquals(0, plan.membershipUnchanged)
        assertTrue(plan.hasChanges)

        // The rejected row 6 is absent from both sub-plans.
        val allSourceRows = plan.dictionaryPlan.languages.flatMap { language ->
            language.heads.flatMap { it.sourceRowNumbers }
        } + plan.membershipPlan.targets.flatMap { target ->
            target.members.flatMap { it.sourceRowNumbers }
        }
        assertFalse(allSourceRows.contains(6))

        val summary = plan.summary()
        assertEquals(4, summary.validRowCount)
        assertEquals(1, summary.newHeads)
        assertEquals(3, summary.matchedHeads)
        assertEquals(2, summary.fieldConflicts)
        assertEquals(4, summary.membershipAdditions)
        assertEquals(0, summary.membershipUnchanged)
        assertEquals(1, summary.dictionary.languages.single().additions)
        assertEquals(4, summary.membership.targets.single().added)
    }

    @Test
    fun changingFilePurposeOrMappingResetsAcknowledgmentAndPreview() {
        val acknowledged = VocabularyImportDraft()
            .withFile("commute.csv", commuteCsv)
            .withConfiguration(configuration)
            .acknowledgeErrors(true)
        assertTrue(acknowledged.errorsAcknowledged)
        assertEquals(4, acknowledged.preview()!!.validRowCount)

        assertFalse(
            acknowledged.withConfiguration(
                configuration.copy(uses = VocabularyImportUses(dictionary = true, membership = false)),
            ).errorsAcknowledged,
        )
        assertFalse(
            acknowledged.withConfiguration(
                configuration.copy(mapping = mapping.copy(meaning = null)),
            ).errorsAcknowledged,
        )
        val changedFile = acknowledged.withFile("other.csv", "headword\nharmony\n")
        assertFalse(changedFile.errorsAcknowledged)
        assertEquals("other.csv", changedFile.fileName)
        assertFalse(changedFile.preview()!!.requiresErrorAcknowledgment)
    }
}
