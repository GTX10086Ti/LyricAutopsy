package com.lyricautopsy.app.library

import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.ImportedLexemeSense
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 06 pure rules: sense ordering and prefill from the second dictionary
 * sense, confirmed edited values with deliberate blanks, snapshot independence
 * from later dictionary order/refresh/removal, reset over the creation snapshot
 * and unchanged extracted correction → built-in → imported precedence.
 */
class DictionarySenseCreationTest {
    private val builtInTomorrow = BuiltInLexemeFields(
        meaning = "明天",
        ipa = null,
        reading = "あした",
        partOfSpeech = "名詞",
    )

    private val importedTomorrow = ImportedLexemeFields(
        meaning = "明天",
        reading = "あす",
        partOfSpeech = "名詞",
        senses = listOf(
            ImportedLexemeSense(partOfSpeech = "名詞", meaning = "明天", reading = "あす"),
            ImportedLexemeSense(partOfSpeech = "副詞", meaning = "将来", reading = "あした"),
        ),
    )

    @Test
    fun `sense options keep built-in first and imported senses in stored order`() {
        val options = dictionarySenseOptions(builtInTomorrow, importedTomorrow)

        assertEquals(3, options.size)
        assertEquals(LexemeSenseSource.BUILT_IN, options[0].source)
        assertEquals("明天", options[0].meaning)
        assertEquals("あした", options[0].reading)
        assertEquals(LexemeSenseSource.IMPORTED, options[1].source)
        assertEquals(0, options[1].index)
        assertEquals("名詞", options[1].partOfSpeech)
        assertEquals("明天", options[1].meaning)
        assertEquals("あす", options[1].reading)
        assertEquals(LexemeSenseSource.IMPORTED, options[2].source)
        assertEquals(1, options[2].index)
        assertEquals("副詞", options[2].partOfSpeech)
        assertEquals("将来", options[2].meaning)
        assertEquals("あした", options[2].reading)

        // Blank built-in values and absent imported senses offer nothing.
        assertTrue(
            dictionarySenseOptions(
                BuiltInLexemeFields(null, null, null, null),
                imported = null,
            ).isEmpty(),
        )
        // A head-only imported entry (no senses) adds nothing.
        assertTrue(
            dictionarySenseOptions(
                BuiltInLexemeFields(null, null, null, null),
                ImportedLexemeFields(meaning = "无义项"),
            ).isEmpty(),
        )
    }

    @Test
    fun `second sense prefill carries headword meaning pos and reading`() {
        val secondSense = dictionarySenseOptions(builtInTomorrow, importedTomorrow)
            .single { it.source == LexemeSenseSource.IMPORTED && it.index == 1 }

        val prefill = secondSense.prefill(language = "ja", headword = " 明日 ")
        assertEquals("ja", prefill.language)
        assertEquals("明日", prefill.headword)
        assertEquals("将来", prefill.meaning)
        assertEquals("副詞", prefill.partOfSpeech)
        assertEquals("あした", prefill.writtenReading)
        assertEquals("", prefill.recallCue)

        val draft = prefill.toDraft()
        assertTrue(draft.includeInStudyScope)
        val values = LexemeCreationPolicy.confirmedValues(draft)
        assertEquals("ja", values.language)
        assertEquals("明日", values.displayForm)
        assertEquals("明日", values.normalizedForm)
        assertEquals("副詞", values.partOfSpeech)
        assertEquals("将来", values.baseMeaning)
        assertEquals("あした", values.reading)
        assertNull(values.ipa)
        assertNull(values.recallCue)
    }

    @Test
    fun `english sense prefill puts ipa into the single written reading field`() {
        val secondSense = DictionarySenseOption(
            source = LexemeSenseSource.IMPORTED,
            index = 1,
            partOfSpeech = "noun",
            meaning = "河岸",
            ipa = "/bæŋk/",
        )

        val values = LexemeCreationPolicy.confirmedValues(
            secondSense.prefill(language = "en", headword = "bank").toDraft(),
        )
        assertEquals("en", values.language)
        assertEquals("bank", values.displayForm)
        assertEquals("bank", values.normalizedForm)
        assertEquals("河岸", values.baseMeaning)
        assertEquals("noun", values.partOfSpeech)
        assertEquals("/bæŋk/", values.ipa)
        assertNull(values.reading)
    }

    @Test
    fun `only confirmed edited values are written and cleared fields stay blank`() {
        val prefill = DictionarySenseOption(
            source = LexemeSenseSource.IMPORTED,
            index = 1,
            partOfSpeech = "noun",
            meaning = "河岸",
            ipa = "/bæŋk/",
        ).prefill(language = "en", headword = "bank")

        val draft = prefill.toDraft().copy(
            meaning = " 河岸（确认） ",
            partOfSpeech = "   ",
            writtenReading = "",
            recallCue = "  ",
            includeInStudyScope = false,
        )
        val values = LexemeCreationPolicy.confirmedValues(draft)
        assertEquals("河岸（确认）", values.baseMeaning)
        assertNull(values.partOfSpeech)
        assertNull(values.ipa)
        assertNull(values.recallCue)
        assertEquals(
            StudyPreference.IGNORE,
            LexemeCreationPolicy.studyPreferenceFor(draft.includeInStudyScope),
        )

        val row = LexemeCreationPolicy.buildLexeme(
            draft = draft,
            recognitionDefault = LexemeCreationPolicy.recognitionDefaultFor(groupHasPeers = false),
            createdAt = 42L,
            externalUuid = "uuid-sense",
        )
        assertTrue(row.learnerCreated)
        assertEquals("uuid-sense", row.externalUuid)
        assertEquals("bank", row.displayForm)
        assertEquals("bank", row.normalizedForm)
        assertEquals("河岸（确认）", row.baseMeaning)
        assertNull(row.partOfSpeech)
        assertNull(row.ipa)
        assertNull(row.reading)
        assertNull(row.recallCue)
        assertNull(row.meaningSource)
        assertEquals(1, row.recognitionDefault)
    }

    @Test
    fun `snapshot survives reorder refresh and removal and reset restores blanks`() {
        // Confirm the second sense while deliberately clearing part of speech.
        val draft = dictionarySenseOptions(builtInTomorrow, importedTomorrow)
            .single { it.source == LexemeSenseSource.IMPORTED && it.index == 1 }
            .prefill(language = "ja", headword = "明日")
            .toDraft()
            .copy(partOfSpeech = "")
        val row = LexemeCreationPolicy.buildLexeme(
            draft = draft,
            recognitionDefault = 1,
            createdAt = 7L,
            externalUuid = "uuid-created",
        )

        // Reordered and refreshed imported senses plus a different built-in value.
        val refreshed = ImportedLexemeFields(
            meaning = "刷新后的释义",
            reading = "あらた",
            partOfSpeech = "動詞",
            senses = listOf(
                ImportedLexemeSense(partOfSpeech = "動詞", meaning = "刷新后的释义", reading = "あらた"),
                ImportedLexemeSense(partOfSpeech = "名詞", meaning = "新的义项", reading = "あたら"),
            ),
        )

        fun resolve(
            imported: ImportedLexemeFields?,
            meaningOverride: String? = null,
            readingOverride: String? = null,
        ) = resolveLexemeFields(
            language = "ja",
            builtInMeaning = row.baseMeaning,
            builtInIpa = row.ipa,
            builtInReading = row.reading,
            builtInPartOfSpeech = row.partOfSpeech,
            meaningOverride = meaningOverride,
            ipaOverride = null,
            readingOverride = readingOverride,
            imported = imported,
            learnerCreated = row.learnerCreated,
        )

        val snapshot = resolve(refreshed)
        assertEquals("将来", snapshot.meaning.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, snapshot.meaning.origin)
        assertEquals("あした", snapshot.pronunciation.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, snapshot.pronunciation.origin)
        // The deliberate POS blank is not filled from the refreshed dictionary.
        assertTrue(snapshot.partOfSpeech.isMissing)
        assertNull(snapshot.partOfSpeech.value)

        // Edit overrides, then reset: only the overrides are gone.
        val edited = resolve(
            refreshed,
            meaningOverride = "编辑后的释义",
            readingOverride = "あした（改）",
        )
        assertEquals("编辑后的释义", edited.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, edited.meaning.origin)
        assertEquals("あした（改）", edited.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, edited.pronunciation.origin)

        val reset = resolve(refreshed)
        assertEquals("将来", reset.meaning.value)
        assertEquals("あした", reset.pronunciation.value)
        assertTrue(reset.partOfSpeech.isMissing)

        // Removing the dictionary (no imported data) changes nothing.
        val removed = resolve(imported = null)
        assertEquals("将来", removed.meaning.value)
        assertEquals("あした", removed.pronunciation.value)
        assertTrue(removed.partOfSpeech.isMissing)
    }

    @Test
    fun `extracted entries keep correction then built-in then imported precedence`() {
        val imported = ImportedLexemeFields(
            meaning = "导入释义",
            reading = "いんぽーと",
            partOfSpeech = "名詞",
        )

        val corrected = resolveLexemeFields(
            language = "ja",
            builtInMeaning = "内置释义",
            builtInIpa = null,
            builtInReading = "ないち",
            builtInPartOfSpeech = "名詞",
            meaningOverride = "我的纠正",
            ipaOverride = null,
            readingOverride = "わたしのよみ",
            imported = imported,
            learnerCreated = false,
        )
        assertEquals("我的纠正", corrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.meaning.origin)
        assertEquals("わたしのよみ", corrected.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.pronunciation.origin)
        assertEquals("名詞", corrected.partOfSpeech.value)
        assertEquals(FieldOrigin.BUILT_IN, corrected.partOfSpeech.origin)

        val builtInWins = resolveLexemeFields(
            language = "ja",
            builtInMeaning = "内置释义",
            builtInIpa = null,
            builtInReading = "ないち",
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
            learnerCreated = false,
        )
        assertEquals("内置释义", builtInWins.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, builtInWins.meaning.origin)
        assertEquals("ないち", builtInWins.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, builtInWins.pronunciation.origin)
        assertEquals("名詞", builtInWins.partOfSpeech.value)
        assertEquals(FieldOrigin.IMPORTED, builtInWins.partOfSpeech.origin)

        val importedWins = resolveLexemeFields(
            language = "ja",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
            learnerCreated = false,
        )
        assertEquals("导入释义", importedWins.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, importedWins.meaning.origin)
        assertEquals("いんぽーと", importedWins.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, importedWins.pronunciation.origin)
        assertEquals("名詞", importedWins.partOfSpeech.value)
        assertEquals(FieldOrigin.IMPORTED, importedWins.partOfSpeech.origin)
    }
}
