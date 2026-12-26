package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import java.text.Normalizer

/**
 * The built-in Japanese core pack: local rules plus a small curated dictionary.
 * No MeCab/IPADIC, no third-party dictionary bytes, no network.
 *
 * Scope of the core pack (documented so it is never mistaken for a full lexicon):
 * - **tokenization is not whitespace based.** Japanese lyrics are written without
 *   spaces, so the pack segments by longest match against its own vocabulary
 *   (dictionary surfaces, generated conjugations, phrase forms and function
 *   words). A position that cannot start a known word is skipped instead of
 *   becoming a junk lexeme — the core pack only claims the words it lists;
 * - the matcher scans for a known word *anywhere*, so a known word inside an
 *   unknown compound can still be picked up (`心臓` yields `心`). That is the
 *   honest behaviour of a ~40-word core dictionary, not full morphological
 *   analysis;
 * - **normalization** is NFKC (full-width / half-width unification) plus
 *   katakana -> hiragana, so `フィルム`, `ﾌｨﾙﾑ` and `ふぃるむ` match the same entry.
 *   The surface shown to the learner always stays as written;
 * - **lemmatization** resolves inflected forms back to the dictionary head form
 *   built from [`conjugatedForms`]: 五段動詞, 一段動詞 and the irregular 来る.
 *   `残って`, `残っている`, `残った` all resolve to `残る`;
 * - **dictionary**: [ENTRIES] holds kana reading, a Chinese base gloss and a
 *   coarse part of speech. A reading is a head-form reading (`残る` -> `のこる`),
 *   never a per-surface phonetic transcription;
 * - `ipa()` is deliberately null: Japanese is described by kana readings, not by
 *   an IPA transcription the core pack cannot guarantee;
 * - **phrases** are matched longest first, so `心に残っている` is one fixed
 *   expression span and its inner words are not extracted again.
 *
 * Known limitation: no pitch accent, no 送り仮名 variants beyond the generated
 * forms, and no kana-only spelling of a kanji head form (`のこる` is not linked
 * to `残る`). Those arrive with a real dictionary pack, not with this core pack.
 */
class JapaneseLanguagePack internal constructor() : LanguagePack {
    override val language: SupportedLanguage = SupportedLanguage.JAPANESE

    override val version: String = CORE_VERSION

    override val stopWords: Set<String> = STOP_WORDS

    override val phrases: List<String> = PHRASES

    /** Dictionary rows keyed by their normalized (hiragana) written form. */
    private val entries: Map<String, CoreEntry> = ENTRIES.associateBy { normalize(it.surface) }

    /** Every surface the pack can match, keyed by its normalized form. */
    private val vocabulary: Map<String, Vocabulary> = buildVocabulary()

    /** Longest vocabulary key, plus room for half-width dakuten folding. */
    private val maxMatchLength: Int =
        (vocabulary.keys.maxOfOrNull { it.length } ?: 1) + FOLDING_SLACK

    override fun normalize(surface: String): String = normalizeJapanese(surface)

    /**
     * Ticket 05: identity spelling of an imported Japanese headword.
     *
     * Width-normalizes with NFKC and resolves a spelling that matches an
     * existing pack head to the pack's canonical surface. Matching uses the
     * exact NFKC spelling, never the folded pronunciation/reading map, so a
     * kana-only reading can never become a kanji identity.
     */
    fun canonicalHeadForm(surface: String): String {
        val nfkc = Normalizer.normalize(surface, Normalizer.Form.NFKC).trim()
        return CANONICAL_HEADS_NFKC[nfkc] ?: nfkc
    }

    /**
     * Ticket 07: canonical pack head surfaces whose folded kana (`normalize`)
     * equals [folded]. This is a candidate lookup only: a kana spelling or
     * reading is never promoted to a kanji identity by this method.
     */
    fun headCandidatesForFoldedKana(folded: String): List<String> {
        val key = normalizeJapanese(folded)
        if (key.isEmpty()) return emptyList()
        return ENTRIES.asSequence()
            .map { it.surface }
            .filter { normalizeJapanese(it) == key }
            .distinct()
            .toList()
    }

    override fun tokenize(text: String): List<TokenSpan> {
        if (text.isEmpty()) return emptyList()
        val spans = mutableListOf<TokenSpan>()
        var index = 0
        while (index < text.length) {
            if (!isWordCharacter(text[index])) {
                index += 1
                continue
            }
            val match = longestMatch(text, index)
            if (match == null) {
                // Unknown text: skipped on purpose, so no junk lexeme is created.
                // A character-by-character advance keeps a later known word (e.g.
                // 約束 inside an unknown kanji run) findable.
                index += 1
                continue
            }
            val end = index + match.length
            val surface = text.substring(index, end)
            spans += TokenSpan(
                surface = surface,
                utf16Start = index,
                utf16End = end,
                normalized = normalizeJapanese(surface),
                lemma = match.vocabulary.lemma,
                phrase = match.vocabulary.kind == Kind.PHRASE,
            )
            index = end
        }
        return spans
    }

    /** Dictionary head form; an unmatched surface comes back normalized, never invented. */
    override fun lemmatize(surface: String): String {
        val key = normalize(surface)
        if (key.isEmpty()) return key
        return vocabulary[key]?.lemma ?: key
    }

    override fun reading(lemma: String): String? {
        val key = normalize(lemma)
        entries[key]?.let { return it.reading }
        // A surface such as 残って resolves through its head form.
        val head = vocabulary[key]?.lemma ?: return null
        return entries[normalize(head)]?.reading
    }

    /** Japanese is read by kana, so the core pack exposes no IPA. */
    override fun ipa(lemma: String): String? = null

    override fun meaning(lemma: String): String? = entries[normalize(lemma)]?.meaning

    override fun partOfSpeech(lemma: String): String? = entries[normalize(lemma)]?.partOfSpeech

    private fun longestMatch(text: String, start: Int): Match? {
        val longest = minOf(maxMatchLength, text.length - start)
        for (length in longest downTo 1) {
            val candidate = normalizeJapanese(text.substring(start, start + length))
            val matched = vocabulary[candidate] ?: continue
            return Match(length, matched)
        }
        return null
    }

    private fun buildVocabulary(): Map<String, Vocabulary> {
        val map = LinkedHashMap<String, Vocabulary>()
        // Dictionary words first: every generated conjugation points at the head.
        for (entry in ENTRIES) {
            for (form in formsFor(entry)) {
                map[normalizeJapanese(form)] = Vocabulary(entry.surface, Kind.WORD)
            }
            map[normalizeJapanese(entry.surface)] = Vocabulary(entry.surface, Kind.WORD)
        }
        // Phrases win over their own inner words by being longer, and are
        // registered after them so an equal-length collision stays a phrase.
        for (phrase in PHRASES) {
            for (form in phraseForms(phrase)) {
                map[normalizeJapanese(form)] = Vocabulary(phrase, Kind.PHRASE)
            }
        }
        // Function words last: they never displace a real dictionary word.
        for (stopWord in STOP_WORDS) {
            map.putIfAbsent(normalizeJapanese(stopWord), Vocabulary(stopWord, Kind.STOP_WORD))
        }
        return map
    }

    /** Dictionary head plus every inflected form the rules can generate. */
    private fun formsFor(entry: CoreEntry): Set<String> = when (entry.partOfSpeech) {
        GODAN -> godanForms(entry.surface)
        ICHIDAN -> ichidanForms(entry.surface)
        IRREGULAR -> IRREGULAR_FORMS[entry.surface] ?: setOf(entry.surface)
        else -> setOf(entry.surface)
    }

    /**
     * 五段動詞 forms: `残る` -> 残って / 残った / 残らない / 残ります / 残っている / 残れば / 残ろう.
     * The sound change (音便) depends on the final kana, see [GODAN_ROWS].
     */
    private fun godanForms(verb: String): Set<String> {
        val row = GODAN_ROWS[verb.last()] ?: return setOf(verb)
        val stem = verb.dropLast(1)
        return linkedSetOf(
            verb,
            stem + row.te,
            stem + row.ta,
            stem + row.a + "ない",
            stem + row.a + "なかった",
            stem + row.i,
            stem + row.i + "ます",
            stem + row.i + "ました",
            stem + row.i + "ません",
            stem + row.te + "いる",
            stem + row.te + "いた",
            stem + row.te + "います",
            stem + row.te + "いない",
            stem + row.e + "ば",
            stem + row.o + "う",
        )
    }

    /** 一段動詞 forms: `見る` -> 見て / 見た / 見ない / 見ている / 見れば / 見よう. */
    private fun ichidanForms(verb: String): Set<String> {
        val stem = verb.dropLast(1)
        return linkedSetOf(
            verb,
            stem + "て",
            stem + "た",
            stem + "ない",
            stem + "なかった",
            stem + "ます",
            stem + "ました",
            stem + "ません",
            stem + "ている",
            stem + "ていた",
            stem + "ています",
            stem + "ていました",
            stem + "れば",
            stem + "よう",
            stem + "られる",
            stem + "ろ",
        )
    }

    /**
     * A phrase is a fixed expression whose tail is a dictionary verb, so it
     * A phrase that ends in a verb inflects like that verb, e.g. a phrase ending
     * in 残る also covers 残って / 残っている. Noun phrases such as 心の中 stay fixed.
     */
    private fun phraseForms(phrase: String): Set<String> {
        val forms = linkedSetOf(phrase)
        val tail = ENTRIES
            .filter { it.partOfSpeech in VERB_POS && phrase.endsWith(it.surface) }
            .maxByOrNull { it.surface.length }
            ?: return forms
        val prefix = phrase.dropLast(tail.surface.length)
        for (form in formsFor(tail)) {
            forms += prefix + form
        }
        return forms
    }

    /**
     * True when [character] can be part of a Japanese word.
     *
     * Half-width katakana counts: it is normalized to full-width hiragana before
     * matching, so a `ﾌｨﾙﾑ` line still reaches the フィルム dictionary row.
     */
    private fun isWordCharacter(character: Char): Boolean = scriptOf(character) != Script.OTHER

    private data class Vocabulary(val lemma: String, val kind: Kind)

    private data class Match(val length: Int, val vocabulary: Vocabulary)

    /** Dictionary row: written head form, kana reading, base gloss, part of speech. */
    private data class CoreEntry(
        val surface: String,
        val reading: String,
        val meaning: String,
        val partOfSpeech: String,
    )

    /** 音便 row: て形, た形 and the 未然/連用/仮定/意志 stem vowels. */
    private data class GodanRow(
        val te: String,
        val ta: String,
        val a: String,
        val i: String,
        val e: String,
        val o: String,
    )

    private enum class Kind { WORD, PHRASE, STOP_WORD }

    private enum class Script { HAN, HIRAGANA, KATAKANA, OTHER }

    companion object {
        const val CORE_VERSION: String = "1.0.0-core"

        private const val GODAN = "五段動詞"
        private const val ICHIDAN = "一段動詞"
        private const val IRREGULAR = "不規則動詞"
        private const val PHRASE = "PHRASE"

        private val VERB_POS = setOf(GODAN, ICHIDAN, IRREGULAR)

        /** Room for half-width dakuten folding (`ｶﾞ` is two code units, `が` one). */
        private const val FOLDING_SLACK = 2

        private val GODAN_ROWS: Map<Char, GodanRow> = mapOf(
            'う' to GodanRow("って", "った", "わ", "い", "え", "お"),
            'く' to GodanRow("いて", "いた", "か", "き", "け", "こ"),
            'ぐ' to GodanRow("いで", "いだ", "が", "ぎ", "げ", "ご"),
            'す' to GodanRow("して", "した", "さ", "し", "せ", "そ"),
            'つ' to GodanRow("って", "った", "た", "ち", "て", "と"),
            'ぬ' to GodanRow("んで", "んだ", "な", "に", "ね", "の"),
            'ぶ' to GodanRow("んで", "んだ", "ば", "び", "べ", "ぼ"),
            'む' to GodanRow("んで", "んだ", "ま", "み", "め", "も"),
            'る' to GodanRow("って", "った", "ら", "り", "れ", "ろ"),
        )

        /** 不規則動詞: the forms a rule cannot derive. */
        private val IRREGULAR_FORMS: Map<String, Set<String>> = mapOf(
            "来る" to setOf(
                "来る", "来て", "来た", "来ない", "来なかった", "来ます", "来ました",
                "来ません", "来ている", "来ていた", "来れば", "来よう", "来られる",
            ),
        )

        /**
         * Particles and auxiliaries: they carry no learning value alone, so they
         * are matched (so they are not mistaken for an unknown run) but never
         * become lexemes. A phrase may still contain them.
         */
        private val STOP_WORDS: Set<String> = setOf(
            "に", "が", "の", "を", "は", "も", "へ", "と", "で", "や",
            "から", "まで", "より", "まだ", "いる", "ある", "する",
            "だ", "です", "ます", "な", "ね", "よ", "か",
        )

        /** Phrase inventory, matched longest first. */
        private val PHRASES: List<String> = listOf("心の中")

        private fun normalizeJapanese(surface: String): String {
            val folded = Normalizer.normalize(surface, Normalizer.Form.NFKC)
            val builder = StringBuilder(folded.length)
            for (character in folded) {
                // Katakana and hiragana are one kana block apart, so folding
                // katakana onto hiragana makes フィルム and ふぃるむ the same key.
                builder.append(if (character in '\u30A1'..'\u30F6') character - 0x60 else character)
            }
            return builder.toString().trim()
        }

        private fun scriptOf(character: Char): Script = when {
            // 長音符 joins a katakana run rather than splitting it.
            character == '\u30FC' -> Script.KATAKANA
            character in '\u3041'..'\u3096' || character == '\u309D' || character == '\u309E' ->
                Script.HIRAGANA
            // Half-width katakana (U+FF66..U+FF9F) is KATAKANA by Unicode script,
            // so `ﾌｨﾙﾑ` is matchable even though it is a different code block.
            character in '\u30A1'..'\u30FA' || character == '\u30FD' ||
                character == '\u30FE' -> Script.KATAKANA
            Character.UnicodeScript.of(character.code) == Character.UnicodeScript.HAN -> Script.HAN
            Character.UnicodeScript.of(character.code) == Character.UnicodeScript.KATAKANA ->
                Script.KATAKANA
            else -> Script.OTHER
        }

        private val ENTRIES: List<CoreEntry> = listOf(
            CoreEntry("残る", "のこる", "留下；残留", GODAN),
            CoreEntry("君", "きみ", "你", "名詞"),
            CoreEntry("声", "こえ", "声音；嗓音", "名詞"),
            CoreEntry("心", "こころ", "心；内心", "名詞"),
            CoreEntry("昨日", "きのう", "昨天", "名詞"),
            CoreEntry("約束", "やくそく", "约定", "名詞"),
            CoreEntry("胸", "むね", "胸口；内心", "名詞"),
            CoreEntry("静けさ", "しずけさ", "寂静", "名詞"),
            CoreEntry("歌", "うた", "歌；歌曲", "名詞"),
            CoreEntry("夜", "よる", "夜晚", "名詞"),
            CoreEntry("街", "まち", "街道；城市", "名詞"),
            CoreEntry("明日", "あした", "明天", "名詞"),
            CoreEntry("手紙", "てがみ", "信；书信", "名詞"),
            CoreEntry("午前", "ごぜん", "上午", "名詞"),
            CoreEntry("四時", "よじ", "四点", "名詞"),
            CoreEntry("雨", "あめ", "雨", "名詞"),
            CoreEntry("雨上がり", "あめあがり", "雨后", "名詞"),
            CoreEntry("光", "ひかり", "光", "名詞"),
            CoreEntry("闇", "やみ", "黑暗", "名詞"),
            CoreEntry("記憶", "きおく", "记忆", "名詞"),
            CoreEntry("名前", "なまえ", "名字", "名詞"),
            CoreEntry("言葉", "ことば", "语言；话语", "名詞"),
            CoreEntry("時間", "じかん", "时间", "名詞"),
            CoreEntry("音楽", "おんがく", "音乐", "名詞"),
            CoreEntry("涙", "なみだ", "眼泪", "名詞"),
            CoreEntry("空", "そら", "天空", "名詞"),
            CoreEntry("星", "ほし", "星星", "名詞"),
            CoreEntry("風", "かぜ", "风", "名詞"),
            CoreEntry("季節", "きせつ", "季节", "名詞"),
            CoreEntry("想い", "おもい", "思念；情感", "名詞"),
            CoreEntry("フィルム", "ふぃるむ", "胶片；底片", "名詞"),
            CoreEntry("歩く", "あるく", "走；步行", GODAN),
            CoreEntry("上がる", "あがる", "上升；结束", GODAN),
            CoreEntry("歌う", "うたう", "唱；歌唱", GODAN),
            CoreEntry("降る", "ふる", "下（雨、雪）", GODAN),
            CoreEntry("待つ", "まつ", "等待", GODAN),
            CoreEntry("見る", "みる", "看；看见", ICHIDAN),
            CoreEntry("消える", "きえる", "消失", ICHIDAN),
            CoreEntry("揺れる", "ゆれる", "摇晃", ICHIDAN),
            CoreEntry("来る", "くる", "来", IRREGULAR),
            CoreEntry("心の中", "こころのなか", "心里；内心深处", PHRASE),
        )

        /**
         * Existing head spellings keyed by their NFKC width form only, for
         * imported-head canonical resolution. Readings are deliberately not
         * indexed here.
         */
        private val CANONICAL_HEADS_NFKC: Map<String, String> =
            ENTRIES.associate {
                Normalizer.normalize(it.surface, Normalizer.Form.NFKC).trim() to it.surface
            }

        /** Stateless, so the pack is a singleton value shared by the registry. */
        val INSTANCE: JapaneseLanguagePack by lazy { JapaneseLanguagePack() }
    }
}
