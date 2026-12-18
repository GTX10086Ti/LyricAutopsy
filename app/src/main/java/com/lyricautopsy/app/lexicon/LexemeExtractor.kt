package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage

/** One place where a lexeme was found inside a single lyric line. */
data class ExtractedOccurrence(
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
)

/**
 * A lexeme found in one line, with every occurrence of it in that line.
 * Dictionary fields are optional because the core pack does not cover every word.
 *
 * [reading] is the kana reading a Japanese pack exposes; English fills [ipa]
 * instead and leaves [reading] null, so the two never stand in for each other.
 */
data class ExtractedLexeme(
    val normalizedForm: String,
    val displayForm: String,
    val partOfSpeech: String?,
    val ipa: String?,
    val reading: String?,
    val meaning: String?,
    val occurrences: List<ExtractedOccurrence>,
)

/** Result of running one pack over one line's display text. */
data class ExtractedLine(
    val language: SupportedLanguage,
    val text: String,
    val lexemes: List<ExtractedLexeme>,
)

/**
 * Pure, database-free extraction: pack in, lexemes out.
 *
 * Rules:
 * - tokens come from [LanguagePack.tokenize], so tokenization/normalization/
 *   lemmatization are entirely language-pack driven;
 * - stop words are skipped (a phrase containing them is kept as a phrase);
 * - tokens sharing a head form become one [ExtractedLexeme] with several
 *   occurrences, which is what keeps repeated hits from duplicating a review unit;
 * - optional confirmed imported [importedHeadwords] add exact matches using the
 *   pack's own normalization while preserving the original UTF-16 offsets.
 *   A longer imported head may replace a shorter built-in hit it fully covers
 *   (such as 心臓 over 心); equal or partial overlaps keep the existing binding
 *   instead of guessing a homograph or conjugation.
 */
object LexemeExtractor {
    fun extract(
        pack: LanguagePack,
        text: String,
        importedHeadwords: List<String> = emptyList(),
    ): ExtractedLine {
        if (text.isBlank()) return ExtractedLine(pack.language, text, emptyList())

        val builtIn = pack.tokenize(text)
            .filter { span -> span.isPhrase || !pack.isStopWord(span.surface) }
        val candidates = if (importedHeadwords.isEmpty()) {
            builtIn.map { span ->
                CandidateSpan(
                    surface = span.surface,
                    utf16Start = span.utf16Start,
                    utf16End = span.utf16End,
                    normalizedForm = span.lemma,
                )
            }
        } else {
            mergeWithImportedHeads(pack, text, builtIn, importedHeadwords)
        }

        val grouped = LinkedHashMap<String, MutableList<CandidateSpan>>()
        for (candidate in candidates) {
            grouped.getOrPut(candidate.normalizedForm) { mutableListOf() } += candidate
        }

        val lexemes = grouped.map { (lemma, spans) ->
            ExtractedLexeme(
                normalizedForm = lemma,
                // The learner sees the surface exactly as it appears in the line.
                displayForm = spans.first().surface,
                partOfSpeech = pack.partOfSpeech(lemma),
                ipa = pack.ipa(lemma),
                reading = pack.reading(lemma),
                meaning = pack.meaning(lemma),
                occurrences = spans.map {
                    ExtractedOccurrence(
                        surface = it.surface,
                        utf16Start = it.utf16Start,
                        utf16End = it.utf16End,
                    )
                },
            )
        }
        return ExtractedLine(pack.language, text, lexemes)
    }

    private data class CandidateSpan(
        val surface: String,
        val utf16Start: Int,
        val utf16End: Int,
        val normalizedForm: String,
    )

    private data class ImportedMatch(
        val utf16Start: Int,
        val utf16End: Int,
        val normalizedForm: String,
    )

    private fun mergeWithImportedHeads(
        pack: LanguagePack,
        text: String,
        builtIn: List<TokenSpan>,
        importedHeadwords: List<String>,
    ): List<CandidateSpan> {
        val imported = findImportedMatches(pack, text, importedHeadwords)
        val keptBuiltIn = builtIn.toMutableList()
        val acceptedImported = mutableListOf<CandidateSpan>()
        for (match in imported) {
            val overlapping = keptBuiltIn.filter {
                it.utf16Start < match.utf16End && it.utf16End > match.utf16Start
            }
            val equalRange = overlapping.any {
                it.utf16Start == match.utf16Start && it.utf16End == match.utf16End
            }
            // Only a strictly longer imported match that fully contains every
            // built-in span it touches may replace them. Equal or partial
            // overlaps keep the existing binding rather than guessing.
            val containsAll = overlapping.all {
                match.utf16Start <= it.utf16Start && it.utf16End <= match.utf16End
            }
            if (equalRange || !containsAll) continue
            keptBuiltIn.removeAll { span ->
                span.utf16Start < match.utf16End && span.utf16End > match.utf16Start
            }
            acceptedImported += CandidateSpan(
                surface = text.substring(match.utf16Start, match.utf16End),
                utf16Start = match.utf16Start,
                utf16End = match.utf16End,
                normalizedForm = match.normalizedForm,
            )
        }
        val builtInCandidates = keptBuiltIn.map { span ->
            CandidateSpan(
                surface = span.surface,
                utf16Start = span.utf16Start,
                utf16End = span.utf16End,
                normalizedForm = span.lemma,
            )
        }
        return (builtInCandidates + acceptedImported).sortedWith(
            compareBy({ it.utf16Start }, { it.utf16End }),
        )
    }

    private fun findImportedMatches(
        pack: LanguagePack,
        text: String,
        importedHeadwords: List<String>,
    ): List<ImportedMatch> {
        val mapped = mappedNormalization(pack, text)
        if (mapped.text.isEmpty()) return emptyList()
        val seen = mutableSetOf<Triple<Int, Int, String>>()
        val raw = mutableListOf<ImportedMatch>()
        for (rawHead in importedHeadwords) {
            val identity = rawHead.trim()
            if (identity.isEmpty() || pack.isStopWord(identity)) continue
            val needle = pack.normalize(identity)
            if (needle.isEmpty()) continue
            var from = 0
            while (from <= mapped.text.length - needle.length) {
                val at = mapped.text.indexOf(needle, from)
                if (at < 0) break
                val endAt = at + needle.length
                val start = mapped.sourceStarts[at]
                val end = mapped.sourceEnds[endAt - 1]
                if (seen.add(Triple(start, end, identity))) {
                    raw.add(ImportedMatch(start, end, identity))
                }
                from = at + 1
            }
        }
        if (raw.isEmpty()) return emptyList()

        // Two different heads folding to the same span are ambiguous and stay
        // unresolved; only unambiguous ranges continue.
        val byRange = raw.groupBy { it.utf16Start to it.utf16End }
        val unambiguous = byRange.values
            .mapNotNull { matches ->
                if (matches.map { it.normalizedForm }.distinct().size == 1) matches.first() else null
            }
        // Longer imported matches win over shorter overlapping imported ones.
        val accepted = mutableListOf<ImportedMatch>()
        val ordered = unambiguous.sortedWith(
            compareByDescending<ImportedMatch> { it.utf16End - it.utf16Start }
                .thenBy { it.utf16Start }
                .thenBy { it.normalizedForm },
        )
        for (match in ordered) {
            if (accepted.any { it.utf16Start < match.utf16End && it.utf16End > match.utf16Start }) continue
            accepted += match
        }
        return accepted.sortedWith(compareBy({ it.utf16Start }, { it.utf16End }))
    }

    private class MappedText(
        val text: String,
        val sourceStarts: IntArray,
        val sourceEnds: IntArray,
    )

    /**
     * The pack's own normalization applied cluster by cluster, retaining the
     * original UTF-16 range of every normalized code unit. Whitespace is kept
     * as-is (pack normalization otherwise trims edges) so phrases can match.
     */
    private fun mappedNormalization(pack: LanguagePack, text: String): MappedText {
        val builder = StringBuilder(text.length)
        val starts = ArrayList<Int>(text.length)
        val ends = ArrayList<Int>(text.length)
        var index = 0
        while (index < text.length) {
            val end = clusterEnd(text, index)
            val rawCluster = text.substring(index, end)
            val normalized = if (rawCluster.all { Character.isWhitespace(it) || Character.isSpaceChar(it) }) {
                rawCluster
            } else {
                pack.normalize(rawCluster)
            }
            val emitted = normalized.ifEmpty { rawCluster }
            for (character in emitted) {
                builder.append(character)
                starts += index
                ends += end
            }
            index = end
        }
        return MappedText(
            text = builder.toString(),
            sourceStarts = starts.toIntArray(),
            sourceEnds = ends.toIntArray(),
        )
    }

    private fun clusterEnd(text: String, start: Int): Int {
        var end = if (Character.isHighSurrogate(text[start]) &&
            start + 1 < text.length &&
            Character.isLowSurrogate(text[start + 1])
        ) {
            start + 2
        } else {
            start + 1
        }
        while (end < text.length) {
            val previous = text[end - 1]
            val next = text[end]
            val combining = when (Character.getType(next)) {
                Character.NON_SPACING_MARK.toInt(),
                Character.COMBINING_SPACING_MARK.toInt(),
                Character.ENCLOSING_MARK.toInt(),
                -> true
                else -> false
            }
            val halfWidthDakuten = (next == '\uFF9E' || next == '\uFF9F') &&
                previous in '\uFF66'..'\uFF9D'
            if (!combining && !halfWidthDakuten) break
            end += 1
        }
        return end
    }
}
