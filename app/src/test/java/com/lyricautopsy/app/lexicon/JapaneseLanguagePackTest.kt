package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Japanese pack is the only thing that decides how Japanese lyrics split,
 * normalize, lemmatize and read. Lyrics are written without spaces, so every
 * assertion here is about segmentation that does not assume whitespace.
 */
class JapaneseLanguagePackTest {
    private val pack = JapaneseLanguagePack.INSTANCE

    @Test
    fun `pack declares japanese and a core version`() {
        assertEquals(SupportedLanguage.JAPANESE, pack.language)
        assertEquals(JapaneseLanguagePack.CORE_VERSION, pack.version)
        assertTrue(pack.phrases.contains("心の中"))
        assertTrue(pack.stopWords.contains("に"))
    }

    @Test
    fun `tokenization does not depend on whitespace`() {
        // No space anywhere: segmentation comes from the pack's own vocabulary.
        val line = LexemeExtractor.extract(pack, "君の声がまだ心に残っている。")

        assertEquals(listOf("君", "声", "心", "残る"), line.lexemes.map { it.normalizedForm })
        assertEquals(
            listOf("君", "声", "心", "残っている"),
            line.lexemes.map { it.displayForm },
        )
        // The inflected surface keeps its exact span on the verb lexeme.
        val nokoru = line.lexemes.single { it.normalizedForm == "残る" }
        val occurrence = nokoru.occurrences.single()
        assertEquals(8, occurrence.utf16Start)
        assertEquals(13, occurrence.utf16End)
        assertEquals(
            "残っている",
            line.text.substring(occurrence.utf16Start, occurrence.utf16End),
        )
        assertEquals(SupportedLanguage.JAPANESE, line.language)
    }

    @Test
    fun `two japanese songs share the same nokoru lexeme`() {
        val first = LexemeExtractor.extract(pack, "君の声がまだ心に残っている。")
        val second = LexemeExtractor.extract(pack, "昨日の約束が胸に残っている。")

        assertTrue(first.lexemes.any { it.normalizedForm == "残る" })
        assertTrue(second.lexemes.any { it.normalizedForm == "残る" })
    }

    @Test
    fun `surfaces and utf16 offsets stay exact for every token`() {
        val text = "昨日の約束が胸に残っている。"
        val spans = pack.tokenize(text)
        // Every token must be a real slice of the input, in order, no overlap.
        var cursor = 0
        for (span in spans) {
            assertTrue(span.utf16Start >= cursor)
            assertEquals(
                span.surface,
                text.substring(span.utf16Start, span.utf16End),
            )
            cursor = span.utf16End
        }
        assertEquals(
            listOf("昨日", "の", "約束", "が", "胸", "に", "残っている"),
            spans.map { it.surface },
        )
    }

    @Test
    fun `conjugated forms resolve to the dictionary head`() {
        // 五段動詞 残る: the prototype's AC case is 残って -> 残る.
        assertEquals("残る", pack.lemmatize("残って"))
        assertEquals("残る", pack.lemmatize("残っている"))
        assertEquals("残る", pack.lemmatize("残っていた"))
        assertEquals("残る", pack.lemmatize("残った"))
        assertEquals("残る", pack.lemmatize("残らない"))
        assertEquals("残る", pack.lemmatize("残ります"))
        assertEquals("残る", pack.lemmatize("残れば"))
        // …and through tokenization, the path production takes.
        val span = pack.tokenize("胸に残っている。").single { it.surface == "残っている" }
        assertEquals("残る", span.lemma)

        // Other godan rows and the other verb classes.
        assertEquals("歩く", pack.lemmatize("歩いて"))
        assertEquals("歩く", pack.lemmatize("歩いた"))
        assertEquals("待つ", pack.lemmatize("待って"))
        assertEquals("歌う", pack.lemmatize("歌った"))
        assertEquals("見る", pack.lemmatize("見て"))
        assertEquals("見る", pack.lemmatize("見ている"))
        assertEquals("消える", pack.lemmatize("消えた"))
        assertEquals("来る", pack.lemmatize("来て"))
        assertEquals("来る", pack.lemmatize("来ている"))
        // A head form stays its own lemma and an unknown word is not invented.
        assertEquals("約束", pack.lemmatize("約束"))
        assertEquals("よみかた", pack.lemmatize("ヨミカタ"))
    }

    @Test
    fun `kanji and kana normalization is supported`() {
        // Full-width katakana, half-width katakana and hiragana fold together.
        assertEquals("ふぃるむ", pack.normalize("フィルム"))
        assertEquals("ふぃるむ", pack.normalize("ﾌｨﾙﾑ"))
        assertEquals("ふぃるむ", pack.normalize("ふぃるむ"))
        assertEquals("かたかな", pack.normalize("カタカナ"))
        // Kanji is kept as written: normalization folds kana width, not script.
        assertEquals("残る", pack.normalize("残る"))
        // Matching still reaches the same dictionary row from every spelling.
        assertEquals("フィルム", pack.lemmatize("フィルム"))
        assertEquals("フィルム", pack.lemmatize("ﾌｨﾙﾑ"))
        val spans = pack.tokenize("雨上がりのフィルム")
        assertEquals(listOf("雨上がり", "の", "フィルム"), spans.map { it.surface })
        assertEquals(listOf("雨上がり", "の", "フィルム"), spans.map { it.lemma })
        // Half-width katakana in the line still lands on the same dictionary row.
        assertEquals(
            listOf("雨上がり", "フィルム"),
            LexemeExtractor.extract(pack, "雨上がりのﾌｨﾙﾑ").lexemes.map { it.normalizedForm },
        )
    }

    @Test
    fun `readings are kana and japanese exposes no ipa`() {
        assertEquals("のこる", pack.reading("残る"))
        assertEquals("きみ", pack.reading("君"))
        assertEquals("こころ", pack.reading("心"))
        assertEquals("きのう", pack.reading("昨日"))
        assertEquals("あめあがり", pack.reading("雨上がり"))
        assertEquals("こころのなか", pack.reading("心の中"))
        // A surface resolves through its head form.
        assertEquals("のこる", pack.reading("残って"))
        assertNull(pack.reading("存在しない語"))
        // Japanese is described by kana readings, never by a guessed IPA string.
        assertNull(pack.ipa("残る"))
        assertNull(pack.ipa("君"))
    }

    @Test
    fun `a fixed expression is one lexeme and its inner words are not repeated`() {
        val line = LexemeExtractor.extract(pack, "心の中に残っている")

        val phrase = line.lexemes.single { it.normalizedForm == "心の中" }
        assertEquals("心の中", phrase.displayForm)
        assertEquals("こころのなか", phrase.reading)
        assertEquals("PHRASE", phrase.partOfSpeech)
        assertNotNull(phrase.meaning)
        assertFalse(line.lexemes.any { it.normalizedForm == "心" })
        // The phrase must not swallow the shared verb of the line.
        assertTrue(line.lexemes.any { it.normalizedForm == "残る" })
        assertTrue(pack.tokenize("心の中").single().isPhrase)
    }

    @Test
    fun `particles and auxiliaries never become lexemes`() {
        assertTrue(pack.isStopWord("に"))
        assertTrue(pack.isStopWord("から"))
        assertTrue(pack.isStopWord("まだ"))
        assertFalse(pack.isStopWord("残る"))

        val line = LexemeExtractor.extract(pack, "昨日の約束が胸に残っている。")
        assertEquals(listOf("昨日", "約束", "胸", "残る"), line.lexemes.map { it.normalizedForm })
        assertFalse(line.lexemes.any { it.normalizedForm in pack.stopWords })
    }

    @Test
    fun `unknown script runs are skipped instead of becoming junk lexemes`() {
        // Nothing here is in the core dictionary, so nothing becomes a lexeme…
        assertTrue(LexemeExtractor.extract(pack, "想不到の汉语").lexemes.isEmpty())
        assertTrue(LexemeExtractor.extract(pack, "キャベツ").lexemes.isEmpty())
        // …and an unknown run is not even reported as a token.
        assertTrue(pack.tokenize("キャベツ").isEmpty())
        // A known word inside an unknown line is still found.
        assertEquals(
            listOf("約束"),
            LexemeExtractor.extract(pack, "未知語約束未知語").lexemes.map { it.normalizedForm },
        )
    }

    @Test
    fun `core dictionary covers at least thirty lemmas with readings`() {
        val lemmas = listOf(
            "残る", "君", "声", "心", "昨日", "約束", "胸", "静けさ", "歌", "夜",
            "街", "歩く", "明日", "手紙", "午前", "四時", "雨", "上がる", "フィルム",
            "光", "闇", "記憶", "名前", "言葉", "時間", "音楽", "涙", "空", "星",
            "風", "季節", "想い", "雨上がり", "歌う", "降る", "待つ", "見る",
            "消える", "揺れる", "来る",
        )
        assertTrue(lemmas.size >= 30)
        val missing = lemmas.filter { pack.reading(it) == null }
        assertEquals(emptyList<String>(), missing)
        val withoutGloss = lemmas.filter { pack.meaning(it) == null }
        assertEquals(emptyList<String>(), withoutGloss)
        val withoutExpression = lemmas.filter { pack.partOfSpeech(it) == null }
        assertEquals(emptyList<String>(), withoutExpression)

        assertEquals("五段動詞", pack.partOfSpeech("残る"))
        assertEquals("一段動詞", pack.partOfSpeech("見る"))
        assertEquals("名詞", pack.partOfSpeech("君"))
        assertTrue(pack.meaning("残る")!!.contains("留"))
    }
}
