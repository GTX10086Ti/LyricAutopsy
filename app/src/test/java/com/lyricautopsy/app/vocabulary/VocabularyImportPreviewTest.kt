package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.lexicon.JapaneseLanguagePack
import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyImportPreviewTest {
    private fun dictionaryConfig(
        mapping: VocabularyColumnMapping,
        hasHeaders: Boolean = true,
        delimiter: VocabularyImportDelimiter = VocabularyImportDelimiter.CSV,
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
        uses: VocabularyImportUses = VocabularyImportUses(dictionary = true),
        destinationGroup: String? = null,
    ) = VocabularyImportConfiguration(
        delimiter = delimiter,
        hasHeaders = hasHeaders,
        uses = uses,
        mapping = mapping,
        defaultLanguage = defaultLanguage,
        destinationGroup = destinationGroup,
    )

    @Test
    fun unusableMappingNoUseAndNoValidRowsBlockThePreview() {
        val source = "headword,meaning\nsaw,cut\n"
        val fullMapping = VocabularyColumnMapping(headword = 0, meaning = 1)

        val missingHeadword = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(meaning = 1)),
        )
        assertTrue(missingHeadword.blockers.contains(VocabularyImportBlocker.HEADWORD_COLUMN_MISSING))
        assertTrue(missingHeadword.blockers.contains(VocabularyImportBlocker.NO_VALID_ROWS))
        assertTrue(missingHeadword.isBlocked)
        assertEquals(0, missingHeadword.validRowCount)
        assertEquals(1, missingHeadword.rejectedRowCount)
        assertEquals("缺少词头", missingHeadword.rejectedRows.single().reason)
        assertFalse(missingHeadword.canConfirm(errorsAcknowledged = true))

        val duplicate = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(headword = 0, meaning = 0)),
        )
        assertTrue(duplicate.blockers.contains(VocabularyImportBlocker.DUPLICATE_COLUMN_MAPPING))
        assertTrue(duplicate.isBlocked)
        assertFalse(duplicate.canConfirm(errorsAcknowledged = true))

        val outOfRange = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(headword = 4)),
        )
        assertTrue(outOfRange.blockers.contains(VocabularyImportBlocker.COLUMN_MAPPING_INVALID))
        assertTrue(outOfRange.isBlocked)

        val noUse = previewVocabularyImport(
            source,
            dictionaryConfig(
                fullMapping,
                uses = VocabularyImportUses(dictionary = false, membership = false),
            ),
        )
        assertTrue(noUse.blockers.contains(VocabularyImportBlocker.NO_USE))
        assertEquals(1, noUse.validRowCount)
        assertTrue(noUse.isBlocked)
        assertFalse(noUse.canConfirm(errorsAcknowledged = true))

        val membershipWithoutDestination = previewVocabularyImport(
            "headword\nsaw\n",
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0),
                uses = VocabularyImportUses(dictionary = false, membership = true),
            ),
        )
        assertTrue(
            membershipWithoutDestination.blockers
                .contains(VocabularyImportBlocker.GROUP_DESTINATION_MISSING),
        )
        assertTrue(membershipWithoutDestination.blockers.contains(VocabularyImportBlocker.NO_VALID_ROWS))
        assertEquals("缺少分组", membershipWithoutDestination.rejectedRows.single().reason)

        val headerOnly = previewVocabularyImport("headword\n", dictionaryConfig(VocabularyColumnMapping(headword = 0)))
        assertTrue(headerOnly.blockers.contains(VocabularyImportBlocker.NO_VALID_ROWS))
        assertEquals(0, headerOnly.validRowCount)
        assertEquals(0, headerOnly.rejectedRowCount)
        assertTrue(headerOnly.isBlocked)

        val unclosed = previewVocabularyImport(
            "headword\n\"unclosed\n",
            dictionaryConfig(VocabularyColumnMapping(headword = 0)),
        )
        assertNotNull(unclosed.parseError)
        assertTrue(unclosed.parseError!!.contains("引号未闭合"))
        assertTrue(unclosed.isBlocked)
        assertTrue(unclosed.rows.isEmpty())
        assertFalse(unclosed.canConfirm(errorsAcknowledged = true))
    }

    @Test
    fun rejectsBadExplicitLanguageMissingHeadAndIncompatiblePronunciationWithTotals() {
        val source = "headword,language,meaning,ipa,kana\n" +
            "happy,en,happy,/ˈhæpi/,\n" +
            "saw,fr,cut,/sɔː/,\n" +
            ",en,missing,,\n" +
            "走る,ja,to run,/hashi/,\n" +
            "run,en,run,,のこる\n" +
            "こころ,ja,heart,,こころ\n" +
            "saw,ja,cut,,さわ\n" +
            "Saw,en,cut,/sɔː/,\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(
                VocabularyColumnMapping(
                    headword = 0,
                    language = 1,
                    meaning = 2,
                    ipa = 3,
                    kana = 4,
                ),
            ),
        )

        assertEquals(4, preview.validRowCount)
        assertEquals(4, preview.rejectedRowCount)
        assertEquals(4, preview.distinctHeadCount)
        assertFalse(preview.isBlocked)
        assertEquals(listOf(2, 7, 8, 9), preview.validRows.map { it.sourceRowNumber })
        assertEquals(listOf(3, 4, 5, 6), preview.rejectedRows.map { it.sourceRowNumber })

        val reasons = preview.rejectedRows.associate { it.sourceRowNumber to it.reason }
        assertEquals("不支持的语言：fr", reasons.getValue(3))
        assertEquals("缺少词头", reasons.getValue(4))
        assertTrue(reasons.getValue(5).contains("读音不兼容"))
        assertTrue(reasons.getValue(5).contains("日语"))
        assertTrue(reasons.getValue(6).contains("读音不兼容"))
        assertTrue(reasons.getValue(6).contains("英语"))

        val happy = preview.validRows.single { it.sourceRowNumber == 2 }
        assertEquals(SupportedLanguage.ENGLISH, happy.language)
        assertEquals("/ˈhæpi/", happy.ipa)
        assertNull(happy.reading)
        val japanese = preview.validRows.single { it.sourceRowNumber == 7 }
        assertEquals(SupportedLanguage.JAPANESE, japanese.language)
        assertEquals("こころ", japanese.reading)
        // Same spelling in two languages stays distinct; explicit language rows
        // route independently from the English default.
        val identities = preview.distinctHeads.map { it.language to it.normalizedForm }.toSet()
        assertTrue("en" to "saw" in identities)
        assertTrue("ja" to "saw" in identities)
        assertEquals("Saw", preview.validRows.single { it.sourceRowNumber == 9 }.displayForm)
        assertEquals("saw", preview.validRows.single { it.sourceRowNumber == 9 }.normalizedForm)
        assertFalse(("en" to "see") in identities)
    }

    @Test
    fun defaultLanguageFillsOnlyMissingLanguage() {
        val source = "headword,language\nsaw,\nsaw,ja\nsaw,en\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0, language = 1),
                defaultLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertEquals(3, preview.validRowCount)
        assertEquals(0, preview.rejectedRowCount)
        assertEquals(
            listOf(SupportedLanguage.JAPANESE, SupportedLanguage.JAPANESE, SupportedLanguage.ENGLISH),
            preview.validRows.map { it.language },
        )
        assertEquals(2, preview.distinctHeadCount)
    }

    @Test
    fun incompatiblePronunciationScriptContentIsRejected() {
        val source = "headword,language,ipa,kana\n" +
            "run,en,こころ,\n" +
            "走る,ja,,abc\n" +
            "走る,ja,,\n" +
            "走る,ja,,こころ\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(headword = 0, language = 1, ipa = 2, kana = 3)),
        )
        assertEquals(2, preview.validRowCount)
        assertEquals(2, preview.rejectedRowCount)
        assertTrue(preview.rejectedRows[0].reason.contains("IPA 内容包含假名"))
        assertTrue(preview.rejectedRows[1].reason.contains("假名读音格式无效"))
        // Blank pronunciation cells are absent and stay valid.
        assertEquals(listOf(2, 3), preview.rejectedRows.map { it.sourceRowNumber })
    }

    @Test
    fun normalizesEnglishWithoutLemmatizingSawToSee() {
        val source = "headword,meaning\n" +
            "Saw,cut\n" +
            "\"  don’t   stop \",pause\n" +
            "SAW,cut again\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(headword = 0, meaning = 1)),
        )
        assertEquals(3, preview.validRowCount)
        assertEquals(0, preview.rejectedRowCount)
        assertEquals(2, preview.distinctHeadCount)
        val rows = preview.validRows
        assertEquals("Saw", rows[0].displayForm)
        assertEquals("saw", rows[0].normalizedForm)
        assertEquals("don’t   stop", rows[1].displayForm)
        assertEquals("don't stop", rows[1].normalizedForm)
        assertEquals("saw", rows[2].normalizedForm)

        assertEquals("saw", VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "Saw"))
        assertEquals(
            "see",
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "see"),
        )
        assertTrue(
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "saw") !=
                VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "see"),
        )
    }

    @Test
    fun normalizesJapaneseWidthToNfkcAndExistingCanonicalSpellingWithoutReadings() {
        val source = "ﾌｨﾙﾑ\nこころ\n心\nｶﾀｶﾅ\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0),
                hasHeaders = false,
                defaultLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertEquals(4, preview.validRowCount)
        assertEquals(
            listOf("フィルム", "こころ", "心", "カタカナ"),
            preview.validRows.map { it.normalizedForm },
        )
        assertEquals(4, preview.distinctHeadCount)
        // A kana reading is never turned into a kanji identity.
        assertEquals("こころ", preview.validRows[1].normalizedForm)
        assertEquals("フィルム", JapaneseLanguagePack.INSTANCE.canonicalHeadForm("ﾌｨﾙﾑ"))
        assertEquals("こころ", JapaneseLanguagePack.INSTANCE.canonicalHeadForm("こころ"))
    }

    @Test
    fun distinctHeadsSeparateLanguagesAndDuplicates() {
        val source = "headword,language\nsaw,en\nSaw,en\nsaw,ja\nsee,en\n"
        val preview = previewVocabularyImport(
            source,
            dictionaryConfig(VocabularyColumnMapping(headword = 0, language = 1)),
        )
        assertEquals(4, preview.validRowCount)
        assertEquals(3, preview.distinctHeadCount)
        assertEquals(
            setOf("en" to "saw", "ja" to "saw", "en" to "see"),
            preview.distinctHeads.map { it.language to it.normalizedForm }.toSet(),
        )
    }

    @Test
    fun membershipUsesDestinationOrGroupColumnAndNormalizesNames() {
        val headwordOnly = previewVocabularyImport(
            "headword\nHappy\nRain\n",
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0),
                uses = VocabularyImportUses(dictionary = false, membership = true),
                destinationGroup = "  IELTS  ",
            ),
        )
        assertTrue(headwordOnly.blockers.isEmpty())
        assertEquals(2, headwordOnly.validRowCount)
        assertEquals(0, headwordOnly.rejectedRowCount)
        assertEquals(listOf("IELTS", "IELTS"), headwordOnly.validRows.map { it.groupDisplayName })
        assertEquals(listOf("ielts", "ielts"), headwordOnly.validRows.map { it.groupKey })
        assertNull(headwordOnly.validRows[0].meaning)

        val custom = previewVocabularyImport(
            "headword\nHappy\n",
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0),
                uses = VocabularyImportUses(dictionary = false, membership = true),
                destinationGroup = "  My   Custom Group ",
            ),
        )
        assertEquals("My Custom Group", custom.validRows.single().groupDisplayName)
        assertEquals("my custom group", custom.validRows.single().groupKey)

        val groupedSource = "headword,group\nhappy,CET-4\nrain,\"  CET-4  \"\nsaw,\n"
        val grouped = previewVocabularyImport(
            groupedSource,
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0, group = 1),
                uses = VocabularyImportUses(dictionary = false, membership = true),
                destinationGroup = "通勤词汇",
            ),
        )
        assertEquals(3, grouped.validRowCount)
        assertEquals(listOf("cet-4", "cet-4", "通勤词汇"), grouped.validRows.map { it.groupKey })
        assertEquals(listOf("CET-4", "CET-4", "通勤词汇"), grouped.validRows.map { it.groupDisplayName })

        val missingGroup = previewVocabularyImport(
            groupedSource,
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0, group = 1),
                uses = VocabularyImportUses(dictionary = false, membership = true),
            ),
        )
        assertEquals(2, missingGroup.validRowCount)
        assertEquals(1, missingGroup.rejectedRowCount)
        assertEquals(4, missingGroup.rejectedRows.single().sourceRowNumber)
        assertEquals("缺少分组", missingGroup.rejectedRows.single().reason)

        // A row invalid for membership contributes to neither use.
        val combined = previewVocabularyImport(
            "headword,meaning,group\nhappy,高兴,\n",
            dictionaryConfig(
                VocabularyColumnMapping(headword = 0, meaning = 1, group = 2),
                uses = VocabularyImportUses(dictionary = true, membership = true),
            ),
        )
        assertEquals(0, combined.validRowCount)
        assertEquals(1, combined.rejectedRowCount)
        assertTrue(combined.blockers.contains(VocabularyImportBlocker.NO_VALID_ROWS))

        assertEquals("cet-4", VocabularyGroupPolicy.normalizeKey("  CET-4 "))
        assertEquals(
            listOf("IELTS", "CET-4", "CET-6", "TOEFL"),
            VocabularyGroupPolicy.presetsFor(SupportedLanguage.ENGLISH),
        )
        assertEquals(
            listOf("N5", "N4", "N3", "N2", "N1"),
            VocabularyGroupPolicy.presetsFor(SupportedLanguage.JAPANESE),
        )
    }

    @Test
    fun switchingDelimiterRecomputesPreview() {
        val raw = "headword\tmeaning\nsaw\tcut\n"
        val csvConfig = dictionaryConfig(
            VocabularyColumnMapping(headword = 0, meaning = 1),
            delimiter = VocabularyImportDelimiter.CSV,
        )
        val csvPreview = previewVocabularyImport(raw, csvConfig)
        assertTrue(csvPreview.blockers.contains(VocabularyImportBlocker.COLUMN_MAPPING_INVALID))
        assertEquals(1, csvPreview.columnCount)
        assertNull(csvPreview.validRows.single().meaning)

        val tsvPreview = previewVocabularyImport(
            raw,
            csvConfig.copy(delimiter = VocabularyImportDelimiter.TSV),
        )
        assertTrue(tsvPreview.blockers.isEmpty())
        assertEquals(listOf("headword", "meaning"), tsvPreview.header)
        assertEquals(2, tsvPreview.columnCount)
        assertEquals("cut", tsvPreview.validRows.single().meaning)
    }

    @Test
    fun acknowledgmentIsRequiredForErrorsAndResetByAnyConfigurationOrFileChange() {
        val source = "headword,meaning,ipa\n" +
            "happy,高兴,/ˈhæpi/\n" +
            "habit,习惯,/ˈhæbɪt/\n" +
            ",missing,\n" +
            "rain,雨,/reɪn/\n"
        val baseConfig = dictionaryConfig(
            VocabularyColumnMapping(headword = 0, meaning = 1, ipa = 2),
        )
        var draft = VocabularyImportDraft()
            .withFile("commute.csv", source)
            .withConfiguration(baseConfig)
        val preview = draft.preview()!!
        assertEquals(3, preview.validRowCount)
        assertEquals(1, preview.rejectedRowCount)
        assertEquals(4, preview.rejectedRows.single().sourceRowNumber)
        assertEquals("缺少词头", preview.rejectedRows.single().reason)
        assertTrue(preview.requiresErrorAcknowledgment)
        assertFalse(preview.canConfirm(errorsAcknowledged = false))
        assertTrue(preview.canConfirm(errorsAcknowledged = true))
        assertFalse(draft.canConfirm())

        draft = draft.acknowledgeErrors(true)
        assertTrue(draft.errorsAcknowledged)
        assertTrue(draft.canConfirm())

        // Re-applying an identical configuration keeps the acknowledgment.
        assertEquals(draft, draft.withConfiguration(baseConfig))

        val changedConfigurations = listOf(
            baseConfig.copy(delimiter = VocabularyImportDelimiter.TSV),
            baseConfig.copy(hasHeaders = false),
            baseConfig.copy(uses = VocabularyImportUses(dictionary = true, membership = true)),
            baseConfig.copy(mapping = baseConfig.mapping.copy(meaning = null)),
            baseConfig.copy(defaultLanguage = SupportedLanguage.JAPANESE),
            baseConfig.copy(destinationGroup = "CET-4"),
        )
        changedConfigurations.forEach { changed ->
            val next = draft.withConfiguration(changed)
            assertFalse("Acknowledgement must reset for $changed", next.errorsAcknowledged)
            assertFalse(next.canConfirm())
        }

        val newFile = draft.withFile("other.csv", source)
        assertFalse(newFile.errorsAcknowledged)
        assertFalse(newFile.canConfirm())
        assertEquals("other.csv", newFile.fileName)

        val cleared = draft.clearFile()
        assertFalse(cleared.errorsAcknowledged)
        assertNull(cleared.preview())
        assertNull(cleared.fileName)
    }

    @Test
    fun blockedPreviewCannotConfirmEvenWithAcknowledgment() {
        val draft = VocabularyImportDraft()
            .withFile("broken.csv", "headword,meaning\nsaw,cut\n")
            .withConfiguration(
                VocabularyImportConfiguration(
                    mapping = VocabularyColumnMapping(headword = 4),
                ),
            )
            .acknowledgeErrors(true)
        assertTrue(draft.errorsAcknowledged)
        assertFalse(draft.canConfirm())
        assertTrue(draft.preview()!!.isBlocked)
    }
}
