package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.UserOverrideField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 10: each field resolves independently through correction → built-in →
 * imported → missing, and language-incompatible corrections are never applied.
 */
class LexemeFieldResolutionTest {
    @Test
    fun `correction wins only for its own field and built-in values survive beside it`() {
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = "逗留",
            builtInIpa = "/ˈlɪŋɡər/",
            builtInReading = null,
            builtInPartOfSpeech = "verb",
            meaningOverride = "久久不散",
            ipaOverride = "/ˈlɪŋɡə/",
            readingOverride = null,
        )

        assertEquals("久久不散", resolved.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.meaning.origin)
        assertEquals("/ˈlɪŋɡə/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.pronunciation.origin)
        assertEquals("verb", resolved.partOfSpeech.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.partOfSpeech.origin)
    }

    @Test
    fun `a meaning-only correction leaves the built-in pronunciation and source intact`() {
        val resolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = "残る",
            builtInIpa = null,
            builtInReading = "のこる",
            builtInPartOfSpeech = "五段動詞",
            meaningOverride = "留下",
            ipaOverride = null,
            readingOverride = null,
        )

        assertEquals("留下", resolved.meaning.value)
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.meaning.origin)
        assertEquals("のこる", resolved.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.pronunciation.origin)
    }

    @Test
    fun `imported fallback fills only missing fields after built-in values`() {
        val imported = ImportedLexemeFields(
            meaning = "导入释义",
            ipa = "/ˈhæpi/",
            partOfSpeech = "adjective",
        )
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = "adj.",
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
        )

        assertEquals("导入释义", resolved.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.meaning.origin)
        assertEquals("/ˈhæpi/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.pronunciation.origin)
        assertEquals("adj.", resolved.partOfSpeech.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.partOfSpeech.origin)
    }

    @Test
    fun `missing fields are explicit and a changed fallback is read live`() {
        val missing = resolveLexemeFields(
            language = "en",
            builtInMeaning = null,
            builtInIpa = null,
            builtInReading = null,
            builtInPartOfSpeech = null,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
        )
        assertTrue(missing.meaning.isMissing)
        assertNull(missing.meaning.value)
        assertTrue(missing.pronunciation.isMissing)
        assertNull(missing.pronunciation.value)

        val refreshed = resolveLexemeFields(
            language = "en",
            builtInMeaning = "新内置释义",
            builtInIpa = "/njuː/",
            builtInReading = null,
            builtInPartOfSpeech = "noun",
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
        )
        assertEquals("新内置释义", refreshed.meaning.value)
        assertEquals(FieldOrigin.BUILT_IN, refreshed.meaning.origin)
        assertEquals("/njuː/", refreshed.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, refreshed.pronunciation.origin)
    }

    @Test
    fun `language-incompatible corrections are ignored even if a row exists`() {
        val english = resolveLexemeFields(
            language = "en",
            builtInMeaning = "逗留",
            builtInIpa = "/ˈlɪŋɡər/",
            builtInReading = null,
            builtInPartOfSpeech = "verb",
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = "よみかた",
        )
        assertEquals("/ˈlɪŋɡər/", english.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, english.pronunciation.origin)

        val japanese = resolveLexemeFields(
            language = "ja",
            builtInMeaning = "残る",
            builtInIpa = null,
            builtInReading = "のこる",
            builtInPartOfSpeech = "五段動詞",
            meaningOverride = null,
            ipaOverride = "/nokoɾɯ/",
            readingOverride = null,
        )
        assertEquals("のこる", japanese.pronunciation.value)
        assertEquals(FieldOrigin.BUILT_IN, japanese.pronunciation.origin)
    }

    @Test
    fun `field language compatibility matches en IPA and ja READING only`() {
        assertTrue(UserOverrideField.MEANING.compatibleWith("en"))
        assertTrue(UserOverrideField.MEANING.compatibleWith("ja"))
        assertTrue(UserOverrideField.IPA.compatibleWith("en"))
        assertFalse(UserOverrideField.IPA.compatibleWith("ja"))
        assertTrue(UserOverrideField.READING.compatibleWith("ja"))
        assertFalse(UserOverrideField.READING.compatibleWith("en"))
        assertFalse(UserOverrideField.READING.compatibleWith(null))
        assertNull(UserOverrideField.fromStorageKey(""))
    }

    @Test
    fun `blank corrections are not corrections`() {
        val resolved = resolveLexemeField(correction = "   ", builtIn = "逗留", imported = null)
        assertEquals("逗留", resolved.value)
        assertEquals(FieldOrigin.BUILT_IN, resolved.origin)
    }
}
