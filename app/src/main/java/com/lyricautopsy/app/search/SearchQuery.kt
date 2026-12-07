package com.lyricautopsy.app.search

import java.text.Normalizer
import java.util.Locale

/**
 * Pure text preparation for local search. Every query goes through the same
 * normalization before it reaches Room, so an English typo in casing and a
 * full-width Japanese query behave predictably without any remote service.
 */
object SearchQuery {
    private val whitespace = Regex("\\s+")

    /** Trim, NFKC-fold, collapse whitespace and lowercase with a stable locale. */
    fun normalizeSearchQuery(raw: String): String {
        val nfkc = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
        return whitespace.replace(nfkc, " ").lowercase(Locale.ROOT)
    }

    /**
     * Katakana -> hiragana for reading matches. The common range maps by code
     * point; the prolonged sound mark is shared by both scripts and stays
     * untouched. Rare historical katakana outside the range are left as-is
     * rather than being mapped to a hiragana character they do not have.
     */
    fun foldKatakanaToHiragana(text: String): String = buildString(text.length) {
        text.forEach { char ->
            val code = char.code
            append(if (code in 0x30A1..0x30F6) Char(code - 0x60) else char)
        }
    }

    /** Escape LIKE metacharacters; callers must pair this with `ESCAPE '\'`. */
    fun escapeLikePattern(text: String): String = text
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    /** A contains-match pattern for an already-normalized query. */
    fun likePattern(normalized: String): String = "%${escapeLikePattern(normalized)}%"
}

/** Top-level aliases keep call sites short and the functions easy to unit test. */
fun normalizeSearchQuery(raw: String): String = SearchQuery.normalizeSearchQuery(raw)

fun foldKatakanaToHiragana(text: String): String = SearchQuery.foldKatakanaToHiragana(text)

fun escapeLikePattern(text: String): String = SearchQuery.escapeLikePattern(text)

fun likePattern(normalized: String): String = SearchQuery.likePattern(normalized)
