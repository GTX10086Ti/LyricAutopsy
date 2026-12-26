package com.lyricautopsy.app.library

import com.lyricautopsy.app.usercontent.resolveLexemeFields
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import org.junit.Assert.assertEquals
import org.junit.Test

class BuiltInLexemeFieldsTest {
    @Test
    fun builtInPackWinsOverImportedWhenNoCorrection() {
        val builtIn = builtInLexemeFields("en", "memory")
        assertEquals("记忆；回忆", builtIn.meaning)

        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = builtIn.meaning,
            builtInIpa = builtIn.ipa,
            builtInReading = builtIn.reading,
            builtInPartOfSpeech = builtIn.partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = ImportedLexemeFields(
                meaning = "imported gloss",
                partOfSpeech = "n.",
                ipa = "/imp/",
                reading = null,
            ),
        )
        assertEquals("记忆；回忆", resolved.meaning.value)
    }
}