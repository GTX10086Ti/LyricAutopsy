package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import java.util.Locale

/**
 * The built-in English core pack: pure local rules, no network and no bundled
 * third-party dictionary bytes.
 *
 * Scope of the core pack (documented so it is never mistaken for a full lexicon):
 * - tokenization: Latin letters with internal apostrophes (`don't`, `you’re`),
 *   offsets are UTF-16 code units of the input string;
 * - lemmatization: a small irregular table plus suffix rules. Rules are
 *   heuristics, so out-of-vocabulary words can come back imperfect — the pack
 *   only claims correctness for the words in [entries] and the irregular table;
 * - dictionary: [entries] holds IPA, a Chinese base gloss and a coarse part of
 *   speech for the core vocabulary (prototype corpus plus common lyric words);
 * - reading(): deliberately not overridden. English is described by [ipa], so the
 *   pack returns null and never invents a kana reading;
 * - phrases: [phrases] are matched greedily, longest first.
 */
class EnglishLanguagePack internal constructor() : LanguagePack {
    override val language: SupportedLanguage = SupportedLanguage.ENGLISH

    override val version: String = CORE_VERSION

    override val stopWords: Set<String> = STOP_WORDS

    override val phrases: List<String> = PHRASES

    private val phraseForms: List<List<String>> =
        phrases.map { it.split(' ') }.sortedByDescending { it.size }

    /** Heads the `-es` rule may resolve against: real dictionary rows plus the explicit list. */
    private val knownLemmas: Set<String> = entries.keys + EXPLICIT_LEMMAS

    /**
     * Forms no suffix rule may rewrite. A dictionary head is already the
     * canonical form (`sing`, `dark`, `note`), and [PROTECTED_HEADS] holds words
     * that only *look* inflected (`always`, `news`, `nothing`, `morning`).
     * Without this guard `sing` would become `s` and `always` would become
     * `alway`, i.e. the base form would lose its own identity.
     */
    private val protectedHeads: Set<String> = entries.keys + PROTECTED_HEADS

    override fun tokenize(text: String): List<TokenSpan> {
        val words = WORD_REGEX.findAll(text).map { match ->
            WordToken(
                surface = match.value,
                start = match.range.first,
                end = match.range.last + 1,
                normalized = normalize(match.value),
            )
        }.toList()
        if (words.isEmpty()) return emptyList()

        val spans = mutableListOf<TokenSpan>()
        var index = 0
        while (index < words.size) {
            val matched = matchPhrase(words, index)
            if (matched != null) {
                val first = words[index]
                val last = words[index + matched.size - 1]
                val form = matched.joinToString(" ")
                spans += TokenSpan(
                    // Keep the original casing and inner spacing in the surface.
                    surface = text.substring(first.start, last.end),
                    utf16Start = first.start,
                    utf16End = last.end,
                    normalized = form,
                    lemma = form,
                )
                index += matched.size
            } else {
                val word = words[index]
                spans += TokenSpan(
                    surface = word.surface,
                    utf16Start = word.start,
                    utf16End = word.end,
                    normalized = word.normalized,
                    lemma = lemmatize(word.normalized),
                )
                index += 1
            }
        }
        return spans
    }

    /** Longest phrase starting at [index], or null. */
    private fun matchPhrase(words: List<WordToken>, index: Int): List<String>? {
        for (candidate in phraseForms) {
            if (index + candidate.size > words.size) continue
            val window = words.subList(index, index + candidate.size)
            if (window.map { it.normalized } == candidate) return candidate
        }
        return null
    }

    override fun normalize(surface: String): String = surface
        .lowercase(Locale.ROOT)
        .replace('’', '\'')
        .replace('‘', '\'')
        .trim()

    override fun lemmatize(surface: String): String {
        val word = normalize(surface)
        if (word.isEmpty()) return word
        if (!word.all { it in 'a'..'z' || it == '\'' }) return word
        // Irregular forms map to their own base form; the table is authoritative,
        // so it runs before any suffix rule (`was` -> `be`).
        IRREGULAR[word]?.let { return it }
        // A head is its own lemma: stripping a suffix here would destroy the
        // identity of a base form (`sing`, `need`, `always`, `nothing`).
        if (word in protectedHeads) return word

        when {
            word.length > 3 && word.endsWith("ies") -> {
                return if (word in IE_PLURALS) {
                    word.dropLast(1)
                } else {
                    word.dropLast(3) + "y"
                }
            }
            word.length > 3 && word.endsWith("ied") -> {
                return if (word in IE_PASTS) word.dropLast(1) else word.dropLast(3) + "y"
            }
            word.length > 3 && word.endsWith("ing") -> {
                val stem = word.dropLast(3)
                ING_RESTORE_E[stem]?.let { return it }
                val restored = undouble(stem)
                // `bring`/`thing`/`morning` keep their `-ing`: a stem shorter than
                // [MIN_STEM] is a fragment, not an English base form.
                return if (stem.length >= MIN_STEM && restored.length >= MIN_STEM) {
                    restored
                } else {
                    word
                }
            }
            word.length > 3 && word.endsWith("ed") -> {
                val stem = word.dropLast(2)
                ED_RESTORE_E[stem]?.let { return it }
                // `need`/`feed`/`seed` are not `-ed` forms: their stems (`ne`,
                // `fe`, `se`) are too short to be a base form.
                return if (stem.length >= MIN_STEM) undouble(stem) else word
            }
            word.length > 3 && word.endsWith("es") -> {
                val withoutS = word.dropLast(1)
                val withoutEs = word.dropLast(2)
                return when {
                    withoutS in knownLemmas -> withoutS
                    withoutEs in knownLemmas -> withoutEs
                    // "boxes"/"watches"/"glasses" keep the sibilant stem.
                    word.endsWith("sses") || word.endsWith("xes") || word.endsWith("zes") ||
                        word.endsWith("ches") || word.endsWith("shes") -> withoutEs
                    // `closes` -> `close`, `roses` -> `rose`: the stem lost no `e`,
                    // so only the plural `-s` comes off.
                    word.endsWith("ses") && withoutS.endsWith("e") -> withoutS
                    // "dances" -> "dance" also only drops the `-s`.
                    else -> withoutS
                }
            }
            word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> {
                return word.dropLast(1)
            }
        }
        return word
    }

    /**
     * `running` -> `run`, `stopped` -> `stop`, `adding` -> `add`.
     *
     * A doubled final letter is only undoubled where English really doubles it;
     * `s`, `l`, `z`, `f` and `d` may legitimately end a base form (`kiss`,
     * `fall`, `buzz`, `stuff`, `add`).
     */
    private fun undouble(stem: String): String {
        if (stem.length < MIN_STEM) return stem
        val last = stem.last()
        val previous = stem[stem.length - 2]
        if (last == previous && last !in "aeio" && last !in "slzfd") {
            return stem.dropLast(1)
        }
        return stem
    }

    override fun ipa(lemma: String): String? = entries[normalize(lemma)]?.ipa

    override fun meaning(lemma: String): String? = entries[normalize(lemma)]?.meaning

    override fun partOfSpeech(lemma: String): String? = entries[normalize(lemma)]?.partOfSpeech

    private data class WordToken(
        val surface: String,
        val start: Int,
        val end: Int,
        val normalized: String,
    )

    /** Core dictionary row: pronunciation, base gloss and coarse part of speech. */
    private data class CoreEntry(
        val ipa: String,
        val meaning: String,
        val partOfSpeech: String,
    )

    companion object {
        const val CORE_VERSION: String = "1.0.0-core"

        /**
         * Latin letters with internal apostrophes. A leading/trailing apostrophe
         * is not part of a word, so `'cause` tokenizes to `cause`.
         */
        private val WORD_REGEX = Regex("[A-Za-z]+(?:['’‘][A-Za-z]+)*")

        /**
         * Function words: they carry no learning value on their own, so they
         * never become lexemes (a phrase may still contain them).
         */
        private val STOP_WORDS: Set<String> = setOf(
            "the", "a", "an", "to", "in", "of", "and", "or", "but",
            "you", "i", "me", "my", "your", "it", "this", "that", "these", "those",
            "is", "are", "was", "were", "am", "be", "been", "being",
            "he", "she", "we", "they", "his", "her", "their", "our", "us", "them",
            "at", "on", "for", "with", "from", "by", "as", "so", "if", "then",
            "not", "no", "do", "does", "did", "have", "has", "had",
            "will", "would", "can", "could", "should", "may", "might", "must",
            "just", "all", "than", "too", "very", "there", "here", "what", "who",
            "when", "where", "which", "how", "up", "down", "out", "over",
        )

        /** Phrase inventory, longest-first matching. */
        private val PHRASES: List<String> = listOf(
            "at the end of the day",
            "once in a while",
            "in the dark",
            "for good",
        )

        /** Shortest plausible English base form; shorter "stems" are fragments. */
        private const val MIN_STEM = 3

        /**
         * Words that look inflected but are heads themselves. Stripping a suffix
         * from them yields a non-word (`always` -> `alway`, `nothing` -> `noth`),
         * so they are returned unchanged.
         */
        private val PROTECTED_HEADS: Set<String> = setOf(
            "always", "yes", "unless", "perhaps", "across", "news", "series",
            "species", "bus", "gas", "plus", "thus", "lens", "atlas", "canvas",
            "chaos", "chorus", "campus", "bonus", "focus", "status", "virus",
            "minus", "versus", "towards", "afterwards", "upstairs", "downstairs",
            "sometimes", "once", "twice", "hence", "therefore", "otherwise",
            "besides", "nothing", "morning",
        )

        /**
         * Singular forms the `-es` rule can resolve against even though they are
         * not dictionary rows: without this, `closes` -> `clos` and `boxes` ->
         * `boxe` would be unmotivated guesses.
         */
        private val EXPLICIT_LEMMAS: Set<String> = setOf(
            "close", "rose", "box", "watch", "dance", "house", "horse", "class",
            "glass", "place", "face", "voice", "chance", "change", "lose",
            "note", "time", "love", "make", "take", "come", "give", "have",
            "breathe", "smile", "wake", "hope", "save", "believe", "release",
            "bus", "plus", "lens", "series", "species", "news", "use", "cause",
        )

        private val IRREGULAR: Map<String, String> = mapOf(
            "was" to "be", "were" to "be", "is" to "be", "are" to "be",
            "am" to "be", "been" to "be", "being" to "be",
            "gone" to "go", "went" to "go", "goes" to "go",
            "has" to "have", "had" to "have",
            "does" to "do", "did" to "do", "done" to "do",
            "said" to "say", "made" to "make", "knew" to "know",
            "known" to "know", "felt" to "feel", "kept" to "keep",
            "left" to "leave", "lost" to "lose", "forgot" to "forget",
            "forgotten" to "forget", "held" to "hold", "brought" to "bring",
            "thought" to "think", "told" to "tell", "heard" to "hear",
            "saw" to "see", "seen" to "see", "came" to "come",
            "took" to "take", "taken" to "take", "got" to "get",
            "gave" to "give", "given" to "give", "found" to "find",
            "stood" to "stand", "fell" to "fall", "fallen" to "fall",
            "broke" to "break", "broken" to "break", "woke" to "wake",
            "woken" to "wake", "sang" to "sing", "sung" to "sing",
            "lay" to "lie", "lain" to "lie", "built" to "build",
            "met" to "meet", "sent" to "send", "spent" to "spend",
            "ran" to "run", "became" to "become", "began" to "begin",
            "begun" to "begin", "wrote" to "write", "written" to "write",
            "grew" to "grow", "grown" to "grow", "threw" to "throw",
            "thrown" to "throw", "drove" to "drive", "driven" to "drive",
            "slept" to "sleep", "rose" to "rise", "risen" to "rise",
            "drank" to "drink", "drunk" to "drink", "ate" to "eat",
            "eaten" to "eat", "swam" to "swim", "swum" to "swim",
            "lost" to "lose", "paid" to "pay", "sold" to "sell",
            "won" to "win", "worn" to "wear", "wore" to "wear",
            "hung" to "hang", "dug" to "dig", "led" to "lead",
            "fled" to "flee", "shot" to "shoot", "hid" to "hide",
            "hidden" to "hide", "bit" to "bite", "bitten" to "bite",
            "children" to "child", "women" to "woman", "men" to "man",
            "feet" to "foot", "teeth" to "tooth", "people" to "person",
            "lives" to "life", "leaves" to "leaf",
        )

        /** `lies`/`ties`/`dies` are forms of `-ie` words, not `-y` words. */
        private val IE_PLURALS: Set<String> = setOf("lies", "ties", "dies", "pies")

        /** `died`/`lied`/`tied` likewise keep the `-ie` base. */
        private val IE_PASTS: Set<String> = setOf("died", "lied", "tied")

        /** Stems that lost a silent `e` before `-ing`. */
        private val ING_RESTORE_E: Map<String, String> = mapOf(
            "mak" to "make", "tak" to "take", "giv" to "give", "hav" to "have",
            "com" to "come", "writ" to "write", "leav" to "leave", "los" to "lose",
            "mov" to "move", "liv" to "live", "lov" to "love", "danc" to "dance",
            "shin" to "shine", "smil" to "smile", "wak" to "wake", "rid" to "ride",
            "hop" to "hope", "sav" to "save", "chang" to "change", "fac" to "face",
        )

        /** Stems that lost a silent `e` before `-ed`. */
        private val ED_RESTORE_E: Map<String, String> = mapOf(
            "not" to "note", "lov" to "love", "mov" to "move", "liv" to "live",
            "los" to "lose", "danc" to "dance", "smil" to "smile", "wak" to "wake",
            "fac" to "face", "chang" to "change", "sav" to "save", "hop" to "hope",
            "believ" to "believe", "releas" to "release", "breath" to "breathe",
        )

        private val entries: Map<String, CoreEntry> = mapOf(
            "linger" to CoreEntry("/ˈlɪŋɡər/", "逗留；萦绕不去", "verb"),
            "seem" to CoreEntry("/siːm/", "似乎；好像", "verb"),
            "memory" to CoreEntry("/ˈmeməri/", "记忆；回忆", "noun"),
            "note" to CoreEntry("/noʊt/", "音符；便条", "noun"),
            "dark" to CoreEntry("/dɑːrk/", "黑暗的；黑暗", "adjective"),
            "light" to CoreEntry("/laɪt/", "光；明亮的", "noun"),
            "silence" to CoreEntry("/ˈsaɪləns/", "寂静；沉默", "noun"),
            "voice" to CoreEntry("/vɔɪs/", "声音；嗓音", "noun"),
            "heart" to CoreEntry("/hɑːrt/", "心；内心", "noun"),
            "still" to CoreEntry("/stɪl/", "仍然；静止的", "adverb"),
            "go" to CoreEntry("/ɡoʊ/", "走；离开", "verb"),
            "last" to CoreEntry("/læst/", "最后的；上一个", "adjective"),
            "after" to CoreEntry("/ˈæftər/", "在……之后", "preposition"),
            "every" to CoreEntry("/ˈevri/", "每一个", "determiner"),
            "world" to CoreEntry("/wɜːrld/", "世界", "noun"),
            "night" to CoreEntry("/naɪt/", "夜晚", "noun"),
            "day" to CoreEntry("/deɪ/", "白天；日子", "noun"),
            "love" to CoreEntry("/lʌv/", "爱", "noun"),
            "time" to CoreEntry("/taɪm/", "时间", "noun"),
            "lose" to CoreEntry("/luːz/", "失去", "verb"),
            "fall" to CoreEntry("/fɔːl/", "落下；跌倒", "verb"),
            "call" to CoreEntry("/kɔːl/", "呼唤", "verb"),
            "stay" to CoreEntry("/steɪ/", "停留", "verb"),
            "wait" to CoreEntry("/weɪt/", "等待", "verb"),
            "hold" to CoreEntry("/hoʊld/", "握住", "verb"),
            "break" to CoreEntry("/breɪk/", "打破；破碎", "verb"),
            "dream" to CoreEntry("/driːm/", "梦；梦想", "noun"),
            "sing" to CoreEntry("/sɪŋ/", "唱歌", "verb"),
            "song" to CoreEntry("/sɔːŋ/", "歌曲", "noun"),
            "alone" to CoreEntry("/əˈloʊn/", "独自", "adverb"),
            "home" to CoreEntry("/hoʊm/", "家", "noun"),
            "cold" to CoreEntry("/koʊld/", "寒冷", "adjective"),
            "rain" to CoreEntry("/reɪn/", "雨", "noun"),
            "wake" to CoreEntry("/weɪk/", "醒来", "verb"),
            "breathe" to CoreEntry("/briːð/", "呼吸", "verb"),
            "chance" to CoreEntry("/tʃæns/", "机会", "noun"),
            "change" to CoreEntry("/tʃeɪndʒ/", "改变", "verb"),
            "ghost" to CoreEntry("/ɡoʊst/", "幽灵", "noun"),
            "shadow" to CoreEntry("/ˈʃædoʊ/", "影子", "noun"),
            "whisper" to CoreEntry("/ˈwɪspər/", "低语", "verb"),
            "echo" to CoreEntry("/ˈekoʊ/", "回声", "noun"),
            "be" to CoreEntry("/biː/", "是；存在", "verb"),
            "have" to CoreEntry("/hæv/", "有", "verb"),
            "do" to CoreEntry("/duː/", "做", "verb"),
            "make" to CoreEntry("/meɪk/", "做；使", "verb"),
            "know" to CoreEntry("/noʊ/", "知道", "verb"),
            "feel" to CoreEntry("/fiːl/", "感觉", "verb"),
            "think" to CoreEntry("/θɪŋk/", "想；认为", "verb"),
            "walk" to CoreEntry("/wɔːk/", "走", "verb"),
            "street" to CoreEntry("/striːt/", "街道", "noun"),
            "window" to CoreEntry("/ˈwɪndoʊ/", "窗户", "noun"),
            "fire" to CoreEntry("/ˈfaɪər/", "火", "noun"),
            "water" to CoreEntry("/ˈwɔːtər/", "水", "noun"),
            "city" to CoreEntry("/ˈsɪti/", "城市", "noun"),
            "in the dark" to CoreEntry("/ɪn ðə dɑːrk/", "在黑暗中；在暗处", "PHRASE"),
            "once in a while" to CoreEntry("/wʌns ɪn ə waɪl/", "偶尔", "PHRASE"),
            "at the end of the day" to CoreEntry("/æt ði end əv ðə deɪ/", "到头来；最终", "PHRASE"),
            "for good" to CoreEntry("/fər ɡʊd/", "永远地", "PHRASE"),
        )

        /** Stateless, so the pack is a singleton value shared by the registry. */
        val INSTANCE: EnglishLanguagePack by lazy { EnglishLanguagePack() }
    }
}
