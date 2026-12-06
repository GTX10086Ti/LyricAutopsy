package com.lyricautopsy.app.language

/**
 * Unicode script character counts for one lyric line or a whole song.
 *
 * Only [latin], [kana] and [han] are decision-bearing. [other] collects every
 * non-whitespace character that is not one of those scripts (digits,
 * punctuation, emoji, Cyrillic, ...), so a line made only of punctuation cannot
 * be mistaken for a language. Whitespace is never counted.
 */
data class ScriptBreakdown(
    val latin: Int = 0,
    val kana: Int = 0,
    val han: Int = 0,
    val other: Int = 0,
) {
    /** Characters that can decide between English and Japanese. */
    val decisiveTotal: Int get() = latin + kana + han

    val total: Int get() = latin + kana + han + other

    operator fun plus(other: ScriptBreakdown): ScriptBreakdown = ScriptBreakdown(
        latin = latin + other.latin,
        kana = kana + other.kana,
        han = han + other.han,
        other = this.other + other.other,
    )

    val isEmpty: Boolean get() = total == 0

    companion object {
        /** Counts scripts with Unicode script data, ignoring whitespace. */
        fun count(text: String): ScriptBreakdown {
            var latin = 0
            var kana = 0
            var han = 0
            var other = 0
            val codePoints = text.codePoints().iterator()
            while (codePoints.hasNext()) {
                val codePoint = codePoints.nextInt()
                if (Character.isWhitespace(codePoint)) continue
                when (Character.UnicodeScript.of(codePoint)) {
                    Character.UnicodeScript.LATIN -> latin++
                    Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA,
                    -> kana++
                    Character.UnicodeScript.HAN -> han++
                    else -> other++
                }
            }
            return ScriptBreakdown(latin = latin, kana = kana, han = han, other = other)
        }
    }
}
