package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The English pack is the only thing that decides how English lyrics split,
 * normalize, lemmatize and read — these tests are the language-pack-driven proof.
 */
class EnglishLanguagePackTest {
    private val pack = EnglishLanguagePack.INSTANCE

    @Test
    fun `pack declares english and a core version`() {
        assertEquals(SupportedLanguage.ENGLISH, pack.language)
        assertEquals(EnglishLanguagePack.CORE_VERSION, pack.version)
        assertTrue(pack.phrases.contains("in the dark"))
        assertTrue(pack.stopWords.contains("the"))
    }

    @Test
    fun `tokenization reports utf16 offsets and keeps phrases whole`() {
        val spans = pack.tokenize("Every memory seems to linger in the dark.")

        assertEquals(
            listOf("Every", "memory", "seems", "to", "linger", "in the dark"),
            spans.map { it.surface },
        )
        // A phrase covers the whole expression and skips its inner words, so the
        // inner tokens never highlight twice.
        assertFalse(spans.any { it.surface == "dark" })

        val phrase = spans.single { it.surface == "in the dark" }
        assertEquals(29, phrase.utf16Start)
        assertEquals(40, phrase.utf16End)
        assertEquals("in the dark", phrase.normalized)
        assertTrue(phrase.isPhrase)
        // Offsets index the exact input string.
        assertEquals("in the dark", "Every memory seems to linger in the dark."
            .substring(phrase.utf16Start, phrase.utf16End))

        val linger = spans.single { it.surface == "linger" }
        assertEquals(22, linger.utf16Start)
        assertEquals(28, linger.utf16End)
        assertEquals("linger", linger.lemma)

        val memory = spans.single { it.surface == "memory" }
        assertEquals(6, memory.utf16Start)
        assertEquals(12, memory.utf16End)
        assertFalse(memory.isPhrase)
    }

    @Test
    fun `internal apostrophes stay inside one token`() {
        val ascii = pack.tokenize("Don't you stay")
        assertEquals(listOf("Don't", "you", "stay"), ascii.map { it.surface })
        assertEquals(0, ascii.first().utf16Start)
        assertEquals(5, ascii.first().utf16End)
        assertEquals("don't", ascii.first().normalized)

        // Typographic apostrophes must not split the word either.
        val curly = pack.tokenize("Don’t you stay")
        assertEquals("Don’t", curly.first().surface)
        assertEquals(5, curly.first().utf16End)
        assertEquals("don't", curly.first().normalized)
    }

    @Test
    fun `normalization folds case and unifies apostrophes`() {
        assertEquals("linger", pack.normalize("LINGER"))
        assertEquals("don't", pack.normalize("Don’t"))
        assertEquals("every", pack.normalize("  Every  "))
    }

    @Test
    fun `lemmatization covers irregular and regular forms`() {
        assertEquals("linger", pack.lemmatize("lingered"))
        assertEquals("linger", pack.lemmatize("lingering"))
        assertEquals("memory", pack.lemmatize("memories"))
        assertEquals("note", pack.lemmatize("notes"))
        assertEquals("note", pack.lemmatize("noted"))
        assertEquals("seem", pack.lemmatize("seems"))
        assertEquals("study", pack.lemmatize("studied"))
        // Irregular table wins over suffix rules.
        assertEquals("be", pack.lemmatize("was"))
        assertEquals("be", pack.lemmatize("were"))
        assertEquals("go", pack.lemmatize("gone"))
        assertEquals("run", pack.lemmatize("running"))
        assertEquals("stop", pack.lemmatize("stopped"))
        assertEquals("lie", pack.lemmatize("lies"))
        assertEquals("die", pack.lemmatize("died"))
        // Unknown words are returned normalized, never invented.
        assertEquals("flibbertigibbet", pack.lemmatize("Flibbertigibbet"))
    }

    /**
     * Word-form repair, asserted through [EnglishLanguagePack.tokenize] — the
     * path production uses — so a lemmatizer bug that only shows up after
     * normalization/tokenization cannot hide behind a direct `ipa()` lookup.
     */
    @Test
    fun `tokenize keeps base forms and fragments intact`() {
        val expected = linkedMapOf(
            "sing" to "sing",
            "bring" to "bring",
            "thing" to "thing",
            "nothing" to "nothing",
            "morning" to "morning",
            "need" to "need",
            "feed" to "feed",
            "seed" to "seed",
            "adding" to "add",
            "always" to "always",
            "yes" to "yes",
            "closes" to "close",
            "roses" to "rose",
            "boxes" to "box",
            "watches" to "watch",
            "dances" to "dance",
            "memories" to "memory",
            "lingered" to "linger",
            "seems" to "seem",
        )
        val actual = expected.keys.associateWith { word -> pack.tokenize(word).single().lemma }
        assertEquals(expected, actual)
    }

    @Test
    fun `dictionary heads are never rewritten by a suffix rule`() {
        val heads = listOf(
            "sing", "still", "last", "ghost", "chance", "voice", "silence", "dark",
            "light", "note", "memory", "linger", "seem", "breathe", "change", "dream",
            "night", "day", "home", "cold",
        )
        val rewritten = heads.filter { head -> pack.tokenize(head).single().lemma != head }
        assertEquals(emptyList<String>(), rewritten)
    }

    @Test
    fun `stop words are recognized regardless of case`() {
        assertTrue(pack.isStopWord("The"))
        assertTrue(pack.isStopWord("you"))
        assertTrue(pack.isStopWord("were"))
        assertFalse(pack.isStopWord("linger"))
        assertFalse(pack.isStopWord("dark"))
    }

    @Test
    fun `english ipa is available for core words and phrases`() {
        assertEquals("/ˈlɪŋɡər/", pack.ipa("linger"))
        assertNotNull(pack.ipa("memory"))
        assertNotNull(pack.ipa("dark"))
        assertNotNull(pack.ipa("In the Dark"))
        assertNull(pack.ipa("flibbertigibbet"))
    }

    @Test
    fun `core dictionary covers at least forty lemmas`() {
        val lemmas = listOf(
            "linger", "seem", "memory", "note", "dark", "light", "silence", "voice",
            "heart", "still", "go", "last", "after", "every", "world", "night",
            "day", "love", "time", "lose", "fall", "call", "stay", "wait",
            "hold", "break", "dream", "sing", "song", "alone", "home", "cold",
            "rain", "wake", "breathe", "chance", "change", "ghost", "shadow",
            "whisper", "echo", "be", "have", "do", "make", "know", "feel",
            "think", "walk", "street", "window", "fire", "water", "city",
        )
        assertTrue(lemmas.size >= 40)
        val missing = lemmas.filter { pack.ipa(it) == null }
        assertEquals(emptyList<String>(), missing)
        assertTrue(pack.meaning("linger")!!.contains("萦绕"))
        assertEquals("verb", pack.partOfSpeech("linger"))
        assertEquals("PHRASE", pack.partOfSpeech("in the dark"))
    }
}
