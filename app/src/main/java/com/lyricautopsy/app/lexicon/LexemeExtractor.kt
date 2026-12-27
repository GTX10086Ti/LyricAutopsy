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

/** Why a candidate span could not be bound unambiguously during extraction. */
enum class UnresolvedMatchReason {
    /** Two or more imported heads fold to the same original range. */
    AMBIGUOUS_HEADS,

    /** An imported head only partially overlaps an existing built-in span. */
    PARTIAL_OVERLAP,

    /** An imported head has the same range as a built-in span with a different head. */
    EQUAL_RANGE_CONFLICT,
}

/**
 * One candidate that recognition deliberately left unbound or kept unchanged
 * because binding it would guess between overlapping heads. Ticket 19 reports
 * these in the re-extraction preview instead of silently changing positions.
 */
data class UnresolvedMatch(
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val reason: UnresolvedMatchReason,
    val candidates: List<String> = emptyList(),
)

/** Result of running one pack over one line's display text. */
data class ExtractedLine(
    val language: SupportedLanguage,
    val text: String,
    val lexemes: List<ExtractedLexeme>,
    val unresolved: List<UnresolvedMatch> = emptyList(),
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
 * - Ticket 04: learner-created [learnerHeadwords] are exact candidates too. At
 *   the same range an explicit learner headword wins over an inferred built-in
 *   lemma (such as a saved literal 残って over the lemmatized 残る); partial
 *   overlaps with a longer built-in phrase still stay unresolved.
 */
object LexemeExtractor {
    fun extract(
        pack: LanguagePack,
        text: String,
        importedHeadwords: List<String> = emptyList(),
        learnerHeadwords: List<String> = emptyList(),
    ): ExtractedLine {
        if (text.isBlank()) return ExtractedLine(pack.language, text, emptyList())

        val builtIn = pack.tokenize(text)
            .filter { span -> span.isPhrase || !pack.isStopWord(span.surface) }
        val merged = if (importedHeadwords.isEmpty() && learnerHeadwords.isEmpty()) {
            MergeResult(
                candidates = builtIn.map { span ->
                    CandidateSpan(
                        surface = span.surface,
                        utf16Start = span.utf16Start,
                        utf16End = span.utf16End,
                        normalizedForm = span.lemma,
                    )
                },
                unresolved = emptyList(),
            )
        } else {
            mergeWithImportedHeads(pack, text, builtIn, importedHeadwords, learnerHeadwords)
        }

        val grouped = LinkedHashMap<String, MutableList<CandidateSpan>>()
        for (candidate in merged.candidates) {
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
        return ExtractedLine(
            language = pack.language,
            text = text,
            lexemes = lexemes,
            unresolved = merged.unresolved.sortedWith(
                compareBy({ it.utf16Start }, { it.utf16End }, { it.reason.name }),
            ),
        )
    }

    private data class CandidateSpan(
        val surface: String,
        val utf16Start: Int,
        val utf16End: Int,
        val normalizedForm: String,
    )

    private data class HeadMatch(
        val utf16Start: Int,
        val utf16End: Int,
        val normalizedForm: String,
        /** True when this head was explicitly created by the learner. */
        val learner: Boolean = false,
    )

    private data class MergeResult(
        val candidates: List<CandidateSpan>,
        val unresolved: List<UnresolvedMatch>,
    )

    private data class ImportedLookup(
        val accepted: List<HeadMatch>,
        val ambiguous: List<UnresolvedMatch>,
    )

    private fun mergeWithImportedHeads(
        pack: LanguagePack,
        text: String,
        builtIn: List<TokenSpan>,
        importedHeadwords: List<String>,
        learnerHeadwords: List<String>,
    ): MergeResult {
        val lookup = findImportedMatches(pack, text, importedHeadwords, learnerHeadwords)
        val keptBuiltIn = builtIn.toMutableList()
        val acceptedImported = mutableListOf<CandidateSpan>()
        val unresolved = lookup.ambiguous.toMutableList()
        for (match in lookup.accepted) {
            val overlapping = keptBuiltIn.filter {
                it.utf16Start < match.utf16End && it.utf16End > match.utf16Start
            }
            val equalRange = overlapping.filter {
                it.utf16Start == match.utf16Start && it.utf16End == match.utf16End
            }
            // Only a strictly longer imported match that fully contains every
            // built-in span it touches may replace them. Equal or partial
            // overlaps keep the existing binding rather than guessing; Ticket
            // 19 reports those overlaps so the preview can keep them unchanged.
            val containsAll = overlapping.all {
                match.utf16Start <= it.utf16Start && it.utf16End <= match.utf16End
            }
            if (equalRange.isNotEmpty()) {
                val conflicting = equalRange.any { it.lemma != match.normalizedForm }
                if (!conflicting) continue
                val otherOverlaps = overlapping.filterNot { it in equalRange }
                val containsOthers = otherOverlaps.all {
                    match.utf16Start <= it.utf16Start && it.utf16End <= match.utf16End
                }
                if (!match.learner || !containsOthers) {
                    unresolved += UnresolvedMatch(
                        surface = text.substring(match.utf16Start, match.utf16End),
                        utf16Start = match.utf16Start,
                        utf16End = match.utf16End,
                        reason = if (match.learner) {
                            UnresolvedMatchReason.PARTIAL_OVERLAP
                        } else {
                            UnresolvedMatchReason.EQUAL_RANGE_CONFLICT
                        },
                        candidates = (overlapping.map { it.lemma } + match.normalizedForm)
                            .distinct()
                            .sorted(),
                    )
                    continue
                }
                // Ticket 04: an explicitly created headword wins over the
                // inferred built-in lemma at the same range.
                keptBuiltIn.removeAll { span ->
                    span.utf16Start < match.utf16End && span.utf16End > match.utf16Start
                }
                acceptedImported += CandidateSpan(
                    surface = text.substring(match.utf16Start, match.utf16End),
                    utf16Start = match.utf16Start,
                    utf16End = match.utf16End,
                    normalizedForm = match.normalizedForm,
                )
                continue
            }
            if (!containsAll) {
                unresolved += UnresolvedMatch(
                    surface = text.substring(match.utf16Start, match.utf16End),
                    utf16Start = match.utf16Start,
                    utf16End = match.utf16End,
                    reason = UnresolvedMatchReason.PARTIAL_OVERLAP,
                    candidates = (overlapping.map { it.lemma } + match.normalizedForm)
                        .distinct()
                        .sorted(),
                )
                continue
            }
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
        return MergeResult(
            candidates = (builtInCandidates + acceptedImported).sortedWith(
                compareBy({ it.utf16Start }, { it.utf16End }),
            ),
            unresolved = unresolved,
        )
    }

    private fun findImportedMatches(
        pack: LanguagePack,
        text: String,
        importedHeadwords: List<String>,
        learnerHeadwords: List<String>,
    ): ImportedLookup {
        val mapped = mappedNormalization(pack, text)
        if (mapped.text.isEmpty()) return ImportedLookup(emptyList(), emptyList())
        val indexByKey = HashMap<Triple<Int, Int, String>, Int>()
        val raw = mutableListOf<HeadMatch>()
        fun scan(headwords: List<String>, learner: Boolean) {
            for (rawHead in headwords) {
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
                    val key = Triple(start, end, identity)
                    val existing = indexByKey[key]
                    if (existing == null) {
                        indexByKey[key] = raw.size
                        raw += HeadMatch(start, end, identity, learner)
                    } else if (learner) {
                        raw[existing] = raw[existing].copy(learner = true)
                    }
                    from = at + 1
                }
            }
        }
        scan(importedHeadwords, learner = false)
        scan(learnerHeadwords, learner = true)
        if (raw.isEmpty()) return ImportedLookup(emptyList(), emptyList())

        // Two different heads folding to the same span are ambiguous and stay
        // unresolved; only unambiguous ranges continue.
        val byRange = raw.groupBy { it.utf16Start to it.utf16End }
        val ambiguous = mutableListOf<UnresolvedMatch>()
        val unambiguous = mutableListOf<HeadMatch>()
        for ((range, matches) in byRange) {
            val heads = matches.map { it.normalizedForm }.distinct().sorted()
            if (heads.size == 1) {
                unambiguous += matches.first().copy(learner = matches.any { it.learner })
            } else {
                ambiguous += UnresolvedMatch(
                    surface = text.substring(range.first, range.second),
                    utf16Start = range.first,
                    utf16End = range.second,
                    reason = UnresolvedMatchReason.AMBIGUOUS_HEADS,
                    candidates = heads,
                )
            }
        }
        // Longer imported matches win over shorter overlapping imported ones.
        val accepted = mutableListOf<HeadMatch>()
        val ordered = unambiguous.sortedWith(
            compareByDescending<HeadMatch> { it.utf16End - it.utf16Start }
                .thenBy { it.utf16Start }
                .thenBy { it.normalizedForm },
        )
        for (match in ordered) {
            if (accepted.any { it.utf16Start < match.utf16End && it.utf16End > match.utf16Start }) continue
            accepted += match
        }
        return ImportedLookup(
            accepted = accepted.sortedWith(compareBy({ it.utf16Start }, { it.utf16End })),
            ambiguous = ambiguous,
        )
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
