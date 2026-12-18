package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 06 pure planning: additions/matches/updated/retained classification,
 * partial blank-vs-omitted updates, sense tuple dedupe and pairing, identity
 * isolation and stale-plan detection. No Room, no Android.
 */
class VocabularyDictionaryPlanTest {
    private fun validRows(
        source: String,
        mapping: VocabularyColumnMapping,
        hasHeaders: Boolean = true,
        delimiter: VocabularyImportDelimiter = VocabularyImportDelimiter.CSV,
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> = previewVocabularyImport(
        source,
        VocabularyImportConfiguration(
            delimiter = delimiter,
            hasHeaders = hasHeaders,
            uses = VocabularyImportUses(dictionary = true, membership = false),
            mapping = mapping,
            defaultLanguage = defaultLanguage,
        ),
    ).validRows

    private fun entry(
        language: String,
        normalized: String,
        display: String = normalized,
        vararg senses: VocabularySenseTuple,
    ): Pair<VocabularyHeadIdentity, VocabularyStoredEntry> =
        VocabularyHeadIdentity(language, normalized) to VocabularyStoredEntry.of(
            language = language,
            normalizedForm = normalized,
            displayForm = display,
            senses = senses.toList(),
        )

    private fun snapshot(
        revisions: Map<String, Long>,
        entries: List<Pair<VocabularyHeadIdentity, VocabularyStoredEntry>>,
    ): VocabularyDictionarySnapshot = VocabularyDictionarySnapshot(
        entries = entries.toMap(),
        revisions = revisions,
    )

    private fun sense(
        pos: String? = null,
        meaning: String? = null,
        ipa: String? = null,
        reading: String? = null,
    ) = VocabularySenseTuple.normalized(pos, meaning, ipa, reading)

    private val dictionaryMapping = VocabularyColumnMapping(
        headword = 0,
        language = 1,
        partOfSpeech = 2,
        meaning = 3,
        ipa = 4,
        kana = 5,
    )

    @Test
    fun `classifies additions matches updated and retained values per language`() {
        val rows = validRows(
            "headword,language,pos,meaning,ipa,kana\n" +
                "saw,en,noun,锯,/sɔː/,\n" +
                "rain,en,noun,雨水,/reɪn/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n" +
                "habit,en,noun,习惯,/ˈhæbɪt/,\n" +
                "saw,ja,名詞,锯,,のこぎり\n",
            dictionaryMapping,
        )
        val prior = snapshot(
            revisions = mapOf("en" to 4L, "ja" to 0L),
            entries = listOf(
                entry("en", "saw", senses = arrayOf(sense("noun", "锯", "/sɔː/"))),
                entry("en", "rain", senses = arrayOf(sense("noun", "雨", "/reɪn/"))),
            ),
        )
        val plan = buildVocabularyDictionaryPlan(rows, prior)

        assertEquals(listOf("en", "ja"), plan.languages.map { it.language })
        val en = plan.languages.first { it.language == "en" }
        assertEquals(2, en.additions.size)
        assertEquals(2, en.matches.size)
        assertEquals(1, en.updated.size)
        assertEquals(1, en.retained.size)
        assertEquals(listOf("happy", "habit"), en.additions.map { it.normalizedForm })
        assertEquals(listOf("saw", "rain"), en.matches.map { it.normalizedForm })

        val saw = en.heads.single { it.normalizedForm == "saw" && it.language == "en" }
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, saw.status)
        assertFalse(saw.hasChanges)
        assertTrue(saw.fieldChanges.isEmpty())
        assertEquals(saw.priorSenses, saw.proposedSenses)
        assertEquals(3, saw.retainedValues.size)

        val rain = en.heads.single { it.normalizedForm == "rain" }
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, rain.status)
        assertTrue(rain.hasChanges)
        assertEquals(
            listOf(
                VocabularyDictionaryFieldChange(
                    senseIndex = 0,
                    field = VocabularyDictionaryField.MEANING,
                    from = "雨",
                    to = "雨水",
                ),
            ),
            rain.fieldChanges,
        )
        assertEquals(listOf(sense("noun", "雨水", "/reɪn/")), rain.proposedSenses)
        // Unchanged fields of a changed head are still reported as retained.
        assertEquals(
            setOf(
                VocabularyDictionaryField.PART_OF_SPEECH,
                VocabularyDictionaryField.IPA,
            ),
            rain.retainedValues.map { it.field }.toSet(),
        )

        val happy = en.heads.single { it.normalizedForm == "happy" }
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, happy.status)
        assertFalse(happy.existedBefore)
        assertEquals(listOf(sense("adjective", "高兴", "/ˈhæpi/")), happy.proposedSenses)
        assertEquals(1, happy.sourceRowNumbers.size)

        val ja = plan.languages.first { it.language == "ja" }
        assertEquals(1, ja.additions.size)
        assertEquals("saw", ja.additions.single().normalizedForm)
        assertEquals(0, ja.matches.size)
        assertEquals(listOf(sense("名詞", "锯", null, "のこぎり")), ja.additions.single().proposedSenses)

        val summary = plan.summary()
        assertEquals(3, summary.additions)
        assertEquals(2, summary.matches)
        assertEquals(1, summary.updated)
        assertEquals(1, summary.retained)
        assertEquals(1, summary.changedFields)
        assertEquals(listOf("en", "ja"), plan.affectedLanguages)
        assertTrue(plan.hasChanges)
    }

    @Test
    fun `blank or omitted ipa keeps prior value while supplied value updates`() {
        val prior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry("en", "habit", senses = arrayOf(sense("noun", "习惯", "/ˈhæbɪt/"))),
            ),
        )
        // Blank IPA cell: mapped column is present in the file but empty.
        val blankIpaRows = validRows(
            "headword,pos,meaning,ipa\nhabit,noun,嗜好,\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, ipa = 3),
        )
        val blankPlan = buildVocabularyDictionaryPlan(blankIpaRows, prior)
        val blankHead = blankPlan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, blankHead.status)
        assertEquals(listOf(sense("noun", "嗜好", "/ˈhæbɪt/")), blankHead.proposedSenses)
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "习惯", "嗜好")),
            blankHead.fieldChanges,
        )
        assertTrue(blankHead.retainedValues.any { it.field == VocabularyDictionaryField.IPA && it.value == "/ˈhæbɪt/" })

        // Omitted IPA column entirely: identical result, prior IPA stays.
        val omittedRows = validRows(
            "headword,pos,meaning\nhabit,noun,嗜好\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2),
        )
        val omittedHead = buildVocabularyDictionaryPlan(omittedRows, prior).languages.single().heads.single()
        assertEquals(listOf(sense("noun", "嗜好", "/ˈhæbɪt/")), omittedHead.proposedSenses)

        // A supplied different IPA updates only that field.
        val suppliedRows = validRows(
            "headword,pos,meaning,ipa\nhabit,noun,习惯,/ˈhæbɪts/\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, ipa = 3),
        )
        val suppliedHead = buildVocabularyDictionaryPlan(suppliedRows, prior).languages.single().heads.single()
        assertEquals(listOf(sense("noun", "习惯", "/ˈhæbɪts/")), suppliedHead.proposedSenses)
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.IPA, "/ˈhæbɪt/", "/ˈhæbɪts/")),
            suppliedHead.fieldChanges,
        )
    }

    @Test
    fun `head only row preserves existing senses and adds a head only entry for a new head`() {
        val prior = snapshot(
            revisions = mapOf("en" to 2L),
            entries = listOf(
                entry(
                    "en",
                    "rain",
                    senses = arrayOf(
                        sense("noun", "雨", "/reɪn/"),
                        sense("verb", "下雨"),
                    ),
                ),
            ),
        )
        val rows = validRows(
            "headword\nrain\nhaven\n",
            VocabularyColumnMapping(headword = 0),
        )
        val plan = buildVocabularyDictionaryPlan(rows, prior)
        val heads = plan.languages.single().heads
        val rain = heads.single { it.normalizedForm == "rain" }
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, rain.status)
        assertFalse(rain.hasChanges)
        assertEquals(prior.entries.getValue(VocabularyHeadIdentity("en", "rain")).senses, rain.proposedSenses)
        val haven = heads.single { it.normalizedForm == "haven" }
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, haven.status)
        assertTrue(haven.hasChanges)
        assertTrue(haven.proposedSenses.isEmpty())
        assertTrue(haven.addedSenses.isEmpty())
    }

    @Test
    fun `deduplicates exact incoming sense tuples and keeps distinct senses`() {
        val rows = validRows(
            "headword,pos,meaning\n" +
                "bank,noun,银行\n" +
                "bank,noun,银行\n" +
                "bank,noun,河岸\n" +
                "  bank  ,noun,银行\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2),
        )
        val plan = buildVocabularyDictionaryPlan(rows, VocabularyDictionarySnapshot.EMPTY)
        val bank = plan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, bank.status)
        assertEquals(
            listOf(sense("noun", "银行"), sense("noun", "河岸")),
            bank.proposedSenses,
        )
        assertEquals(4, bank.sourceRowNumbers.size)
    }

    @Test
    fun `one existing sense is patched and multi sense matches by pos meaning and reading`() {
        // One existing sense: supplied nonblank fields patch, omitted stay.
        val singlePrior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry("en", "saw", senses = arrayOf(sense("noun", "锯", "/sɔː/"))),
            ),
        )
        val singleRows = validRows(
            "headword,pos,meaning,ipa\nsaw,,锯切,\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, ipa = 3),
        )
        val singleHead = buildVocabularyDictionaryPlan(singleRows, singlePrior).languages.single().heads.single()
        assertEquals(listOf(sense("noun", "锯切", "/sɔː/")), singleHead.proposedSenses)
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "锯", "锯切")),
            singleHead.fieldChanges,
        )

        // Two senses of bank: each incoming tuple patches its own sense by
        // unique meaning tie-break and never swaps paired values.
        val multiPrior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry(
                    "en",
                    "bank",
                    senses = arrayOf(
                        sense("noun", "银行"),
                        sense("noun", "河岸"),
                    ),
                ),
            ),
        )
        val multiRows = validRows(
            "headword,pos,meaning,ipa\n" +
                "bank,noun,银行,/bæŋk/\n" +
                "bank,noun,河岸,/bæŋk/\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, ipa = 3),
        )
        val multiHead = buildVocabularyDictionaryPlan(multiRows, multiPrior).languages.single().heads.single()
        assertEquals(
            listOf(
                sense("noun", "银行", "/bæŋk/"),
                sense("noun", "河岸", "/bæŋk/"),
            ),
            multiHead.proposedSenses,
        )
        assertEquals(
            listOf(
                VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.IPA, null, "/bæŋk/"),
                VocabularyDictionaryFieldChange(1, VocabularyDictionaryField.IPA, null, "/bæŋk/"),
            ),
            multiHead.fieldChanges,
        )
        assertTrue(multiHead.unresolvedReasons.isEmpty())
    }

    @Test
    fun `multi sense conflict is deferred and never pairs a meaning with a different reading`() {
        val ambiguousPrior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry(
                    "en",
                    "bank",
                    senses = arrayOf(sense("noun", "银行"), sense("noun", "河岸")),
                ),
            ),
        )
        val ambiguousRows = validRows(
            "headword,pos,meaning\nbank,noun,储蓄\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2),
        )
        val ambiguousHead = buildVocabularyDictionaryPlan(ambiguousRows, ambiguousPrior).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, ambiguousHead.status)
        assertFalse(ambiguousHead.hasChanges)
        assertEquals(ambiguousPrior.entries.values.single().senses, ambiguousHead.proposedSenses)
        assertTrue(ambiguousHead.unresolvedReasons.isNotEmpty())
        assertTrue(ambiguousHead.hasUnresolved)

        // Reordering exact tuples is a no-op.
        val japanesePrior = snapshot(
            revisions = mapOf("ja" to 3L),
            entries = listOf(
                entry(
                    "ja",
                    "明日",
                    senses = arrayOf(
                        sense("名詞", "明天", null, "あす"),
                        sense("副詞", "将来", null, "あした"),
                    ),
                ),
            ),
        )
        val reorderedRows = validRows(
            "headword,pos,meaning,kana\n" +
                "明日,副詞,将来,あした\n" +
                "明日,名詞,明天,あす\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, kana = 3),
            defaultLanguage = SupportedLanguage.JAPANESE,
        )
        val reordered = buildVocabularyDictionaryPlan(reorderedRows, japanesePrior).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, reordered.status)
        assertFalse(reordered.hasChanges)
        assertTrue(reordered.unresolvedReasons.isEmpty())
        assertEquals(
            listOf(
                sense("名詞", "明天", null, "あす"),
                sense("副詞", "将来", null, "あした"),
            ),
            reordered.proposedSenses,
        )

        // Patching one reading updates only that sense's meaning.
        val patchRows = validRows(
            "headword,pos,meaning,kana\n明日,名詞,明天的,あす\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, kana = 3),
            defaultLanguage = SupportedLanguage.JAPANESE,
        )
        val patched = buildVocabularyDictionaryPlan(patchRows, japanesePrior).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, patched.status)
        assertEquals(
            listOf(
                sense("名詞", "明天的", null, "あす"),
                sense("副詞", "将来", null, "あした"),
            ),
            patched.proposedSenses,
        )
        assertEquals(
            listOf(VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, "明天", "明天的")),
            patched.fieldChanges,
        )

        // A meaning supplied with a reading that conflicts with both senses is
        // kept as its own distinct tuple, never paired with the other reading.
        val newPairingRows = validRows(
            "headword,pos,meaning,kana\n明日,名詞,明天,あした\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, kana = 3),
            defaultLanguage = SupportedLanguage.JAPANESE,
        )
        val newPairing = buildVocabularyDictionaryPlan(newPairingRows, japanesePrior).languages.single().heads.single()
        assertEquals(
            listOf(
                sense("名詞", "明天", null, "あす"),
                sense("副詞", "将来", null, "あした"),
                sense("名詞", "明天", null, "あした"),
            ),
            newPairing.proposedSenses,
        )
        assertEquals(
            listOf(sense("名詞", "明天", null, "あした")),
            newPairing.addedSenses,
        )
        assertTrue(newPairing.unresolvedReasons.isEmpty())
    }

    @Test
    fun `identity keeps saw distinct from see separates languages and normalizes japanese width`() {
        val rows = validRows(
            "headword,language,meaning\n" +
                "Saw,en,锯\n" +
                "see,en,看见\n" +
                "saw,ja,锯\n" +
                "ﾌｨﾙﾑ,ja,胶卷\n",
            VocabularyColumnMapping(headword = 0, language = 1, meaning = 2),
        )
        val prior = snapshot(
            revisions = mapOf("en" to 1L, "ja" to 5L),
            entries = listOf(
                entry("en", "saw", display = "Saw", senses = arrayOf(sense(meaning = "锯"))),
                entry("ja", "フィルム", senses = arrayOf(sense(meaning = "胶卷"))),
            ),
        )
        val plan = buildVocabularyDictionaryPlan(rows, prior)
        val identities = plan.languages.flatMap { plan ->
            plan.heads.map { it.language to it.normalizedForm }
        }.toSet()
        assertEquals(
            setOf("en" to "saw", "en" to "see", "ja" to "saw", "ja" to "フィルム"),
            identities,
        )
        assertEquals(
            listOf("see"),
            plan.languages.single { it.language == "en" }.additions.map { it.normalizedForm },
        )
        val enSaw = plan.languages.single { it.language == "en" }
            .heads.single { it.normalizedForm == "saw" }
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, enSaw.status)
        val jaSaw = plan.languages.single { it.language == "ja" }
            .heads.single { it.normalizedForm == "saw" }
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, jaSaw.status)
        val jaFilm = plan.languages.single { it.language == "ja" }
            .heads.single { it.normalizedForm == "フィルム" }
        // Width-variant spelling binds to the existing canonical head (no new
        // identity); only the supplied display spelling changes.
        assertTrue(jaFilm.existedBefore)
        assertTrue(jaFilm.fieldChanges.isEmpty())
        assertTrue(jaFilm.displayFormChanged)
        assertEquals("フィルム", jaFilm.normalizedForm)
        assertEquals("ﾌｨﾙﾑ", jaFilm.proposedDisplayForm)
    }

    @Test
    fun `display form change updates the head and replaying the same file is a no-op`() {
        val prior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry("en", "saw", display = "saw", senses = arrayOf(sense("noun", "锯", "/sɔː/"))),
            ),
        )
        val rows = validRows(
            "headword,pos,meaning,ipa\nSaw,noun,锯,/sɔː/\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, ipa = 3),
        )
        val first = buildVocabularyDictionaryPlan(rows, prior).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, first.status)
        assertTrue(first.displayFormChanged)
        assertTrue(first.fieldChanges.isEmpty())
        assertEquals("saw", first.priorDisplayForm)
        assertEquals("Saw", first.proposedDisplayForm)

        val afterApply = snapshot(
            revisions = mapOf("en" to 2L),
            entries = listOf(
                entry("en", "saw", display = "Saw", senses = arrayOf(sense("noun", "锯", "/sɔː/"))),
            ),
        )
        val replay = buildVocabularyDictionaryPlan(rows, afterApply).languages.single()
        val replayHead = replay.heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, replayHead.status)
        assertFalse(replayHead.hasChanges)
        assertFalse(replay.hasChanges)
        assertEquals(VocabularyDictionaryAppliedSummary(
            languages = listOf(
                VocabularyLanguageAppliedSummary(
                    language = "en",
                    additions = 0,
                    matches = 1,
                    updated = 0,
                    retained = 1,
                    addedSenses = 0,
                    changedFields = 0,
                    retainedValues = 3,
                    unresolved = 0,
                ),
            ),
        ), buildVocabularyDictionaryPlan(rows, afterApply).summary())
    }

    @Test
    fun `stale detection rejects changed revision changed entry or newly appeared head`() {
        val rows = validRows(
            "headword,meaning\nsaw,锯\nhappy,高兴\n",
            VocabularyColumnMapping(headword = 0, meaning = 1),
        )
        val prior = snapshot(
            revisions = mapOf("en" to 2L),
            entries = listOf(
                entry("en", "saw", senses = arrayOf(sense(meaning = "锯"))),
            ),
        )
        val plan = buildVocabularyDictionaryPlan(rows, prior)
        val saneEntries = prior.entries
        assertFalse(vocabularyDictionaryPlanIsStale(plan, mapOf("en" to 2L), saneEntries))
        // Absent state row and revision 0 are the same baseline.
        val zeroPlan = buildVocabularyDictionaryPlan(
            rows,
            VocabularyDictionarySnapshot(entries = prior.entries, revisions = mapOf("en" to 0L)),
        )
        assertFalse(vocabularyDictionaryPlanIsStale(zeroPlan, emptyMap(), saneEntries))

        assertTrue(vocabularyDictionaryPlanIsStale(plan, mapOf("en" to 3L), saneEntries))

        val changedEntry = mapOf(
            VocabularyHeadIdentity("en", "saw") to VocabularyStoredEntry.of(
                "en",
                "saw",
                "saw",
                listOf(sense(meaning = "锯开")),
            ),
        )
        assertTrue(vocabularyDictionaryPlanIsStale(plan, mapOf("en" to 2L), changedEntry))

        val appearedHead = saneEntries + (
            VocabularyHeadIdentity("en", "happy") to VocabularyStoredEntry.of(
                "en",
                "happy",
                "happy",
                listOf(sense(meaning = "高兴")),
            )
        )
        assertTrue(vocabularyDictionaryPlanIsStale(plan, mapOf("en" to 2L), appearedHead))
    }

    @Test
    fun `english heads normalize case spacing apostrophes and saw never lemmatizes to see`() {
        assertEquals(
            "don't stop",
            VocabularyHeadwordNormalizer.normalize(
                SupportedLanguage.ENGLISH,
                "  DON’T   STOP  ",
            ),
        )
        assertEquals(
            "saw",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, " Saw "),
        )
        assertEquals(
            "saw",
            VocabularyHeadwordNormalizer.displayAndNormalize(
                SupportedLanguage.ENGLISH,
                "Saw",
            )?.normalizedForm,
        )
        assertFalse(
            "noun saw must never silently become see",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "saw") == "see",
        )

        val rows = validRows(
            "headword,language,pos,meaning,ipa\n" +
                "Saw,en,noun,锯,/sɔː/\n" +
                "don’t,en,verb,不要,/doʊnt/\n",
            VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3, ipa = 4),
        )
        val plan = buildVocabularyDictionaryPlan(rows, VocabularyDictionarySnapshot.EMPTY)
        val heads = plan.languages.single().heads
        assertEquals(
            listOf("saw", "don't"),
            heads.map { it.normalizedForm },
        )
        assertEquals(
            listOf("Saw", "don’t"),
            heads.map { it.proposedDisplayForm },
        )
        assertTrue(heads.none { it.normalizedForm == "see" })
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, heads.first().status)
        assertEquals(listOf(sense("noun", "锯", "/sɔː/")), heads.first().proposedSenses)
    }

    @Test
    fun `japanese width variants canonicalize and folded kana only suggests candidates`() {
        assertEquals(
            "フィルム",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "ﾌｨﾙﾑ"),
        )
        assertEquals(
            "フィルム",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "フィルム"),
        )
        assertEquals(
            "ふぃるむ",
            VocabularyHeadwordNormalizer.foldedCandidateForm(
                SupportedLanguage.JAPANESE,
                "フィルム",
            ),
        )
        // A reading/kana spelling is not a kanji identity.
        assertEquals(
            "こころ",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "こころ"),
        )
        assertFalse(
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "こころ") == "心",
        )

        val jaMapping = VocabularyColumnMapping(
            headword = 0,
            language = 1,
            partOfSpeech = 2,
            meaning = 3,
            kana = 4,
        )
        val prior = snapshot(
            revisions = mapOf("ja" to 2L),
            entries = listOf(
                entry(
                    "ja",
                    "心",
                    senses = arrayOf(sense("名詞", "内心", null, "こころ")),
                ),
            ),
        )
        val kanaHeadRows = validRows(
            "headword,language,pos,meaning,kana\nこころ,ja,名詞,心,こころ\n",
            jaMapping,
        )
        val kanaHead = buildVocabularyDictionaryPlan(kanaHeadRows, prior)
            .languages.single().heads.single()
        // The reading matches 心's reading but never binds to the kanji head.
        assertEquals("こころ", kanaHead.normalizedForm)
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, kanaHead.status)
        assertTrue(kanaHead.bindingCandidates.isEmpty())
        assertFalse(kanaHead.hasUnresolved)

        // A hiragana spelling of the pack's katakana head is a folded candidate
        // only: it stays unapplied until resolved explicitly.
        val foldedRows = validRows(
            "headword,language,pos,meaning,kana\nふぃるむ,ja,名詞,胶卷,ふぃるむ\n",
            jaMapping,
        )
        val unresolvedPlan = buildVocabularyDictionaryPlan(
            foldedRows,
            VocabularyDictionarySnapshot.EMPTY,
        )
        val unresolved = unresolvedPlan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UNRESOLVED, unresolved.status)
        assertFalse(unresolved.hasChanges)
        assertTrue(unresolved.proposedSenses.isEmpty())
        assertTrue(unresolved.bindingUnresolved)
        assertTrue(unresolved.unresolvedReasons.isNotEmpty())
        assertEquals(0, unresolvedPlan.additions)
        assertEquals(1, unresolvedPlan.unresolved)
        assertEquals(
            listOf("フィルム"),
            unresolved.bindingCandidates.map { it.identity.normalizedForm },
        )
        assertEquals(
            VocabularyBindingCandidateSource.BUILT_IN,
            unresolved.bindingCandidates.single().source,
        )
        assertFalse(unresolvedPlan.hasChanges)

        val source = VocabularyHeadIdentity("ja", "ふぃるむ")
        val keepSeparate = buildVocabularyDictionaryPlan(
            foldedRows,
            VocabularyDictionarySnapshot.EMPTY,
            VocabularyImportResolutions(
                bindings = mapOf(source to VocabularyBindingResolution.KeepSeparate),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, keepSeparate.status)
        assertEquals("ふぃるむ", keepSeparate.normalizedForm)
        assertTrue(keepSeparate.hasChanges)
        assertEquals(
            listOf(sense("名詞", "胶卷", null, "ふぃるむ")),
            keepSeparate.proposedSenses,
        )

        val skipped = buildVocabularyDictionaryPlan(
            foldedRows,
            VocabularyDictionarySnapshot.EMPTY,
            VocabularyImportResolutions(
                bindings = mapOf(source to VocabularyBindingResolution.LeaveUnapplied),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.SKIPPED, skipped.status)
        assertFalse(skipped.hasChanges)
        assertFalse(skipped.hasUnresolved)

        val bound = buildVocabularyDictionaryPlan(
            foldedRows,
            VocabularyDictionarySnapshot.EMPTY,
            VocabularyImportResolutions(
                bindings = mapOf(
                    source to VocabularyBindingResolution.BindTo(
                        VocabularyHeadIdentity("ja", "フィルム"),
                    ),
                ),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, bound.status)
        assertEquals("フィルム", bound.normalizedForm)
        assertTrue(bound.hasChanges)
        assertEquals(source, bound.sourceIdentity)
        assertEquals("フィルム", bound.proposedDisplayForm)
        assertEquals(
            listOf(sense("名詞", "胶卷", null, "ふぃるむ")),
            bound.proposedSenses,
        )
    }

    @Test
    fun `multiple folded kana candidates are all reported until explicitly resolved`() {
        val rows = validRows(
            "headword,language,pos,meaning,kana\nふぃるむ,ja,名詞,胶卷,ふぃるむ\n",
            VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3, kana = 4),
        )
        val source = VocabularyHeadIdentity("ja", "ふぃるむ")
        val candidateA = VocabularyBindingCandidate(
            identity = VocabularyHeadIdentity("ja", "フィルム"),
            displayForm = "フィルム",
            source = VocabularyBindingCandidateSource.IMPORTED,
            priorSenses = listOf(sense("名詞", "胶片", null, "ふぃるむ")),
        )
        val candidateB = VocabularyBindingCandidate(
            identity = VocabularyHeadIdentity("ja", "ふいるむ"),
            displayForm = "ふいるむ",
            source = VocabularyBindingCandidateSource.IMPORTED,
            priorSenses = listOf(sense("名詞", "底片", null, "ふいるむ")),
        )
        val prior = VocabularyDictionarySnapshot(
            revisions = mapOf("ja" to 4L),
            bindingCandidates = mapOf(
                VocabularyFoldKey("ja", "ふぃるむ") to listOf(candidateA, candidateB),
            ),
        )
        val plan = buildVocabularyDictionaryPlan(rows, prior)
        val head = plan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UNRESOLVED, head.status)
        assertEquals(2, head.bindingCandidates.size)
        assertTrue(head.unresolvedReasons.single().contains("多个现有词头"))
        assertFalse(plan.hasChanges)
        assertEquals(1, plan.unresolvedBindings)

        val bound = buildVocabularyDictionaryPlan(
            rows,
            prior,
            VocabularyImportResolutions(
                bindings = mapOf(
                    source to VocabularyBindingResolution.BindTo(candidateB.identity),
                ),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, bound.status)
        assertEquals("ふいるむ", bound.normalizedForm)
        // One existing sense is patched with the supplied nonblank fields.
        assertEquals(
            listOf(sense("名詞", "胶卷", null, "ふぃるむ")),
            bound.proposedSenses,
        )
    }

    @Test
    fun `multi sense bank deduplicates exact tuples keeps paired values and replay is no-op`() {
        val rows = validRows(
            "headword,language,pos,meaning,ipa\n" +
                "bank,en,noun,银行,/bæŋk/\n" +
                "bank,en,noun,河岸,/bæŋk/\n" +
                "bank,en,noun,银行,/bæŋk/\n" +
                "bank,en,verb,存款,/bæŋk/\n",
            VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3, ipa = 4),
        )
        val addition = buildVocabularyDictionaryPlan(
            rows,
            VocabularyDictionarySnapshot.EMPTY,
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.ADDITION, addition.status)
        assertEquals(
            listOf(
                sense("noun", "银行", "/bæŋk/"),
                sense("noun", "河岸", "/bæŋk/"),
                sense("verb", "存款", "/bæŋk/"),
            ),
            addition.proposedSenses,
        )
        assertEquals(4, addition.sourceRowNumbers.size)

        val prior = snapshot(
            revisions = mapOf("en" to 3L),
            entries = listOf(
                entry(
                    "en",
                    "bank",
                    display = "bank",
                    senses = arrayOf(
                        sense("noun", "银行", "/bæŋk/"),
                        sense("noun", "河岸", "/bæŋk/"),
                        sense("verb", "存款", "/bæŋk/"),
                    ),
                ),
            ),
        )
        val replayRows = validRows(
            "headword,language,pos,meaning,ipa\n" +
                "bank,en,verb,存款,/bæŋk/\n" +
                "bank,en,noun,银行,/bæŋk/\n" +
                "bank,en,noun,河岸,/bæŋk/\n" +
                "bank,en,noun,银行,/bæŋk/\n",
            VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3, ipa = 4),
        )
        val replayPlan = buildVocabularyDictionaryPlan(replayRows, prior)
        val replayHead = replayPlan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, replayHead.status)
        assertFalse(replayHead.hasChanges)
        assertTrue(replayHead.ambiguousSenses.isEmpty())
        assertFalse(replayPlan.hasChanges)
        assertEquals(
            listOf(
                sense("noun", "银行", "/bæŋk/"),
                sense("noun", "河岸", "/bæŋk/"),
                sense("verb", "存款", "/bæŋk/"),
            ),
            replayHead.proposedSenses,
        )
    }

    @Test
    fun `ambiguous sense replacement is deferred and explicit resolutions patch add or skip`() {
        val prior = snapshot(
            revisions = mapOf("en" to 1L),
            entries = listOf(
                entry(
                    "en",
                    "bank",
                    senses = arrayOf(
                        sense("noun", "银行", "/bæŋk/"),
                        sense("noun", "河岸", "/bæŋk/"),
                    ),
                ),
            ),
        )
        val rows = validRows(
            "headword,language,pos,meaning,ipa\nbank,en,noun,储蓄,\n",
            VocabularyColumnMapping(headword = 0, language = 1, partOfSpeech = 2, meaning = 3, ipa = 4),
        )
        val identity = VocabularyHeadIdentity("en", "bank")
        val plan = buildVocabularyDictionaryPlan(rows, prior)
        val head = plan.languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, head.status)
        assertFalse(head.hasChanges)
        assertEquals(listOf(0, 1), head.ambiguousSenses.single().candidateSenseIndexes)
        assertEquals(sense("noun", "储蓄"), head.ambiguousSenses.single().incoming)
        assertTrue(head.unresolvedReasons.isNotEmpty())

        val key = VocabularySenseResolutionKey(identity, sense("noun", "储蓄"))
        val patched = buildVocabularyDictionaryPlan(
            rows,
            prior,
            VocabularyImportResolutions(
                senses = mapOf(key to VocabularySenseResolution.PatchExisting(1)),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, patched.status)
        assertTrue(patched.ambiguousSenses.isEmpty())
        assertTrue(patched.unresolvedReasons.isEmpty())
        assertEquals(
            listOf(
                sense("noun", "银行", "/bæŋk/"),
                sense("noun", "储蓄", "/bæŋk/"),
            ),
            patched.proposedSenses,
        )
        assertEquals(
            listOf(
                VocabularyDictionaryFieldChange(1, VocabularyDictionaryField.MEANING, "河岸", "储蓄"),
            ),
            patched.fieldChanges,
        )
        // Omitted IPA stays on the matched tuple and is reported retained.
        assertTrue(patched.retainedValues.any { it.senseIndex == 1 && it.field == VocabularyDictionaryField.IPA })

        val added = buildVocabularyDictionaryPlan(
            rows,
            prior,
            VocabularyImportResolutions(
                senses = mapOf(key to VocabularySenseResolution.AddNew),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.UPDATED, added.status)
        assertEquals(
            listOf(
                sense("noun", "银行", "/bæŋk/"),
                sense("noun", "河岸", "/bæŋk/"),
                sense("noun", "储蓄"),
            ),
            added.proposedSenses,
        )
        assertEquals(listOf(sense("noun", "储蓄")), added.addedSenses)

        val skipped = buildVocabularyDictionaryPlan(
            rows,
            prior,
            VocabularyImportResolutions(
                senses = mapOf(key to VocabularySenseResolution.LeaveUnapplied),
            ),
        ).languages.single().heads.single()
        assertEquals(VocabularyDictionaryHeadStatus.RETAINED, skipped.status)
        assertFalse(skipped.hasChanges)
        assertTrue(skipped.unresolvedReasons.isEmpty())
        assertTrue(skipped.ambiguousSenses.isEmpty())
    }

    @Test
    fun `blank existing sense fields are treated as absent`() {
        val prior = snapshot(
            revisions = mapOf("ja" to 1L),
            entries = listOf(
                entry(
                    "ja",
                    "心臓",
                    senses = arrayOf(sense("   ", "", null, "しんぞう")),
                ),
            ),
        )
        val rows = validRows(
            "headword,pos,meaning,kana\n心臓,名詞,心脏,しんぞう\n",
            VocabularyColumnMapping(headword = 0, partOfSpeech = 1, meaning = 2, kana = 3),
            defaultLanguage = SupportedLanguage.JAPANESE,
        )
        val head = buildVocabularyDictionaryPlan(rows, prior).languages.single().heads.single()
        assertEquals(listOf(sense("名詞", "心脏", null, "しんぞう")), head.proposedSenses)
        assertNull(prior.entries.values.single().senses.single().partOfSpeech)
        assertEquals(
            listOf(
                VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.PART_OF_SPEECH, null, "名詞"),
                VocabularyDictionaryFieldChange(0, VocabularyDictionaryField.MEANING, null, "心脏"),
            ),
            head.fieldChanges,
        )
    }
}
