package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.lexicon.EnglishLanguagePack
import com.lyricautopsy.app.lexicon.JapaneseLanguagePack
import com.lyricautopsy.app.lexicon.LexemeExtractor
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 04 pure rules: creation validation, checked 加入学习范围 → FORCE and
 * unchecked → IGNORE, fresh UUID even for duplicates, first-vs-later recognition
 * default, edit/reset over creation snapshots including blanks, and learner
 * headwords as future recognition candidates.
 */
class LexemeCreationPolicyTest {
    @Test
    fun `language and nonblank headword are required`() {
        val missingBoth = LexemeCreationPolicy.validate(NewLexemeDraft())
        assertFalse(missingBoth.isValid)
        assertEquals(LexemeCreationPolicy.LANGUAGE_REQUIRED, missingBoth.languageError)
        assertEquals(LexemeCreationPolicy.HEADWORD_REQUIRED, missingBoth.headwordError)

        val blankHeadword = LexemeCreationPolicy.validate(
            NewLexemeDraft(language = "ja", headword = "   "),
        )
        assertNull(blankHeadword.languageError)
        assertEquals(LexemeCreationPolicy.HEADWORD_REQUIRED, blankHeadword.headwordError)

        val unsupportedLanguage = LexemeCreationPolicy.validate(
            NewLexemeDraft(language = "fr", headword = "bonjour"),
        )
        assertEquals(LexemeCreationPolicy.LANGUAGE_REQUIRED, unsupportedLanguage.languageError)
        assertNull(unsupportedLanguage.headwordError)

        assertTrue(LexemeCreationPolicy.validate(NewLexemeDraft("ja", "残って")).isValid)
        assertTrue(LexemeCreationPolicy.validate(NewLexemeDraft("en", "paper moon")).isValid)
    }

    @Test
    fun `checked join scope saves FORCE and unchecked saves IGNORE`() {
        assertEquals(StudyPreference.FORCE, LexemeCreationPolicy.studyPreferenceFor(true))
        assertEquals(StudyPreference.IGNORE, LexemeCreationPolicy.studyPreferenceFor(false))
        assertTrue(NewLexemeDraft().includeInStudyScope)
    }

    @Test
    fun `only the first entry of a headword group is the recognition default`() {
        assertEquals(1, LexemeCreationPolicy.recognitionDefaultFor(groupHasPeers = false))
        assertNull(LexemeCreationPolicy.recognitionDefaultFor(groupHasPeers = true))
    }

    @Test
    fun `japanese creation stores literal display form and kana reading only`() {
        val draft = NewLexemeDraft(
            language = "ja",
            headword = "  残って ",
            meaning = " 留下（て形） ",
            partOfSpeech = " 动词 ",
            writtenReading = " のこって ",
            recallCue = " 歌词里的て形 ",
        )
        val entity = LexemeCreationPolicy.buildLexeme(
            draft = draft,
            recognitionDefault = 1,
            createdAt = 1_000L,
            externalUuid = "uuid-ja",
        )

        assertEquals("uuid-ja", entity.externalUuid)
        assertEquals("ja", entity.language)
        assertEquals("残って", entity.displayForm)
        assertEquals("残って", entity.normalizedForm)
        assertEquals("留下（て形）", entity.baseMeaning)
        assertEquals("动词", entity.partOfSpeech)
        assertEquals("のこって", entity.reading)
        assertNull(entity.ipa)
        assertEquals("歌词里的て形", entity.recallCue)
        assertTrue(entity.learnerCreated)
        assertEquals(1, entity.recognitionDefault)
        assertEquals(1_000L, entity.createdAt)
        assertNull(entity.meaningSource)
    }

    @Test
    fun `english creation lowercases identity and keeps blanks as null`() {
        val entity = LexemeCreationPolicy.buildLexeme(
            draft = NewLexemeDraft(
                language = "en",
                headword = "  Paper   Moon ",
                writtenReading = " /ˈpeɪpər muːn/ ",
            ),
            recognitionDefault = null,
            createdAt = 2_000L,
            externalUuid = "uuid-en",
        )

        // The literal typed form is preserved; identity collapses phrase spaces.
        assertEquals("Paper   Moon", entity.displayForm)
        assertEquals("paper moon", entity.normalizedForm)
        assertEquals("/ˈpeɪpər muːn/", entity.ipa)
        assertNull(entity.reading)
        assertNull(entity.baseMeaning)
        assertNull(entity.partOfSpeech)
        assertNull(entity.recallCue)
        assertNull(entity.meaningSource)
        assertNull(entity.recognitionDefault)
        assertTrue(entity.learnerCreated)
    }

    @Test
    fun `exact duplicate creation still produces a distinct fresh identity`() {
        val draft = NewLexemeDraft(language = "ja", headword = "生", meaning = "生命")
        val first = LexemeCreationPolicy.buildLexeme(draft, 1, 10L, "uuid-a")
        val second = LexemeCreationPolicy.buildLexeme(draft, null, 11L, "uuid-b")

        assertEquals(first.normalizedForm, second.normalizedForm)
        assertNotEquals(first.externalUuid, second.externalUuid)
        assertEquals(1, first.recognitionDefault)
        assertNull(second.recognitionDefault)
    }

    @Test
    fun `learner created entry resolves corrections over snapshot including blanks`() {
        val imported = ImportedLexemeFields(
            meaning = "导入释义",
            ipa = "/ɪmˈpɔːrtɪd/",
            partOfSpeech = "noun",
        )
        // Original blank creation values stay missing, even with imported data.
        val blank = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
            learnerCreated = true,
        )
        assertTrue(blank.meaning.isMissing)
        assertTrue(blank.pronunciation.isMissing)
        assertTrue(blank.partOfSpeech.isMissing)

        // A correction shows over the blank and reset returns to the blank snapshot.
        val corrected = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = "后加的释义",
            ipaOverride = "/ˈleɪtər/",
            readingOverride = null,
            imported = imported,
            learnerCreated = true,
        )
        assertEquals("后加的释义", corrected.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.meaning.origin)
        assertEquals("/ˈleɪtər/", corrected.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, corrected.pronunciation.origin)

        val reset = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
            learnerCreated = true,
        )
        assertTrue(reset.meaning.isMissing)
        assertTrue(reset.pronunciation.isMissing)

        // Saved creation values resolve with the learner-created origin.
        val saved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = "生命",
            builtInIpa = null,
            builtInReading = "せい",
            builtInPartOfSpeech = "名词",
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = ImportedLexemeFields(meaning = "导入", reading = "しょう"),
            learnerCreated = true,
        )
        assertEquals("生命", saved.meaning.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, saved.meaning.origin)
        assertEquals("せい", saved.pronunciation.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, saved.pronunciation.origin)
        assertEquals("名词", saved.partOfSpeech.value)
        assertEquals(FieldOrigin.LEARNER_CREATED, saved.partOfSpeech.origin)
    }

    @Test
    fun `extracted entry keeps correction built-in imported precedence`() {
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = ImportedLexemeFields(meaning = "导入释义", ipa = "/ɪm/"),
        )
        assertEquals("导入释义", resolved.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.meaning.origin)
        assertEquals("/ɪm/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.pronunciation.origin)
    }

    @Test
    fun `learner literal headword wins over inferred built-in lemma at the same range`() {
        val pack = JapaneseLanguagePack.INSTANCE
        val line = LexemeExtractor.extract(
            pack = pack,
            text = "残って待つ",
            learnerHeadwords = listOf("残って"),
        )

        val saved = line.lexemes.single { it.normalizedForm == "残って" }
        assertEquals(listOf(0 to 3), saved.occurrences.map { it.utf16Start to it.utf16End })
        assertEquals("残って", saved.occurrences.single().surface)
        assertTrue(line.lexemes.none { it.normalizedForm == "残る" })
        assertTrue(line.lexemes.any { it.normalizedForm == "待つ" })
        assertTrue(line.unresolved.isEmpty())
    }

    @Test
    fun `learner phrase longer than built-in spans replaces them`() {
        val pack = JapaneseLanguagePack.INSTANCE
        val line = LexemeExtractor.extract(
            pack = pack,
            text = "君の声がまだ心に残っている",
            learnerHeadwords = listOf("心に残っている"),
        )

        val saved = line.lexemes.single { it.normalizedForm == "心に残っている" }
        assertEquals(6 to 13, saved.occurrences.single().let { it.utf16Start to it.utf16End })
        assertTrue(line.lexemes.none { it.normalizedForm == "心" })
        assertTrue(line.lexemes.none { it.normalizedForm == "残る" })
    }

    @Test
    fun `imported equal-range conflict still stays unresolved without learner priority`() {
        val pack = JapaneseLanguagePack.INSTANCE
        val line = LexemeExtractor.extract(
            pack = pack,
            text = "残って待つ",
            importedHeadwords = listOf("残って"),
        )

        assertTrue(line.lexemes.any { it.normalizedForm == "残る" })
        assertTrue(line.lexemes.none { it.normalizedForm == "残って" })
        assertTrue(line.unresolved.any { it.reason == com.lyricautopsy.app.lexicon.UnresolvedMatchReason.EQUAL_RANGE_CONFLICT })
    }

    @Test
    fun `learner english phrase is found as one span with original casing`() {
        val line = LexemeExtractor.extract(
            pack = EnglishLanguagePack.INSTANCE,
            text = "Under the Paper Moon tonight",
            learnerHeadwords = listOf("paper moon"),
        )

        val saved = line.lexemes.single { it.normalizedForm == "paper moon" }
        assertEquals("Paper Moon", saved.occurrences.single().surface)
        assertEquals(10 to 20, saved.occurrences.single().let { it.utf16Start to it.utf16End })
    }

    @Test
    fun `learner duplicate of a built-in head resolves to the same identity`() {
        val line = LexemeExtractor.extract(
            pack = JapaneseLanguagePack.INSTANCE,
            text = "心に残る",
            learnerHeadwords = listOf("残る"),
        )

        val saved = line.lexemes.single { it.normalizedForm == "残る" }
        assertEquals(2 to 4, saved.occurrences.single().let { it.utf16Start to it.utf16End })
        assertTrue(line.unresolved.isEmpty())
    }

    @Test
    fun `created entry with blank meaning never borrows an occurrence dictionary gloss`() {
        val grouped = groupTrackLexemes(
            listOf(
                LineLexeme(
                    occurrenceId = 1L,
                    lexemeId = 7L,
                    lyricLineId = 1L,
                    lineOrder = 1,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 0,
                    utf16End = 3,
                    normalizedForm = "残って",
                    displayForm = "残って",
                    partOfSpeech = null,
                    ipa = null,
                    reading = null,
                    baseMeaning = null,
                    meaningSource = null,
                    contextualMeaning = "留下；残留",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    learnerCreated = true,
                ),
            ),
        ).single()

        assertTrue(grouped.learnerCreated)
        assertNull(grouped.dictionaryMeaning)
        assertNull(grouped.meaning)
        assertEquals(LexemeMeaningSource.NONE, grouped.meaningSource)
    }
}
