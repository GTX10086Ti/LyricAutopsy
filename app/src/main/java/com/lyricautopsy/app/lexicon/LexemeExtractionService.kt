package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LexemeWriteOutcome
import com.lyricautopsy.app.data.LexemeWriteRejectionReason
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** What one extraction run produced, or why it produced nothing. */
sealed interface LexemeExtractionResult {
    /** [lineCount] lines were processed; counts are what this run attempted to persist. */
    data class Extracted(
        val lineCount: Int,
        val lexemeCount: Int,
        val occurrenceCount: Int,
        /**
         * Languages whose lines this run could not touch — no compiled pack or a
         * pack that is not installed. Non-empty means the result is partial, so
         * the UI must state it instead of implying the song has no lexemes.
         */
        val skippedLanguages: List<SupportedLanguage> = emptyList(),
    ) : LexemeExtractionResult

    /**
     * No line of this run could be processed and at least one language has a
     * pack that is not installed, so nothing was written. Returned instead of
     * "0 lexemes" so a missing pack is never silently ignored.
     */
    data class LanguagePackNotInstalled(val language: SupportedLanguage) : LexemeExtractionResult

    /**
     * Ticket 11: the targeted (track, version) pair was inactive, deleted or
     * foreign before any write committed. Nothing was written; a later open or
     * switch will trigger a fresh extraction for the then-active version.
     */
    data class VersionNotActive(
        val trackId: Long,
        val versionUuid: String,
    ) : LexemeExtractionResult
}

/**
 * Trigger seam for the detail screen; the real implementation is
 * [LexemeExtractionService]. A missing implementation means "no extraction on
 * this surface", which keeps the UI testable without a database.
 */
interface LexemeExtraction {
    /**
     * Extracts learning records for exactly one lyric version of one Song.
     * Callers capture the active version first (detail open/commit/backfill)
     * and pass it explicitly; a superseded or deleted target is rejected.
     */
    suspend fun extractTrack(trackId: Long, versionUuid: String): LexemeExtractionResult
}

/**
 * Local, offline extraction of lexemes and occurrences for imported lyric lines.
 *
 * Contract:
 * - language is decided per line, never per track: only lines whose own
 *   `language` has a compiled-in pack are processed (English and Japanese), so a
 *   mixed song yields both languages' lexemes without either being run through
 *   the other's rules; a line whose language has no compiled pack is skipped;
 * - a language whose pack is not INSTALLED in `language_packs` is skipped as
 *   well, and reported in [LexemeExtractionResult.Extracted.skippedLanguages];
 * - only when no language of the run is usable *and* a pack exists but is not
 *   installed does the run return
 *   [LexemeExtractionResult.LanguagePackNotInstalled], writing nothing;
 * - all writes happen in one Room transaction, and both the lexeme identity
 *   `(language, normalizedForm)` and the occurrence identity
 *   `(lexemeId, lyricLineId, utf16Start)` are unique, so re-running is idempotent.
 */
@Singleton
class LexemeExtractionService @Inject constructor(
    private val lexemeDao: LexemeDao,
    private val languagePackRepository: LanguagePackRepository,
    private val registry: LanguagePackRegistry,
) : LexemeExtraction {
    override suspend fun extractTrack(
        trackId: Long,
        versionUuid: String,
    ): LexemeExtractionResult = extractTrack(trackId, versionUuid, System.currentTimeMillis())

    suspend fun extractTrack(
        trackId: Long,
        versionUuid: String,
        now: Long,
    ): LexemeExtractionResult {
        if (versionUuid.isBlank() || !lexemeDao.isVersionActive(trackId, versionUuid)) {
            return LexemeExtractionResult.VersionNotActive(trackId, versionUuid)
        }
        val lines = lexemeDao.lyricLinesForVersion(trackId, versionUuid)
        return extractLines(trackId, versionUuid, lines, now)
    }

    private suspend fun extractLines(
        trackId: Long,
        versionUuid: String,
        lines: List<LyricLineEntity>,
        now: Long,
    ): LexemeExtractionResult {
        val byLanguage = lines
            .mapNotNull { line -> line.language?.let { tag -> tag to line } }
            .groupBy({ it.first }, { it.second })
        if (byLanguage.isEmpty()) return LexemeExtractionResult.Extracted(0, 0, 0)

        val readyPacks = mutableMapOf<String, LanguagePack>()
        val skipped = mutableSetOf<SupportedLanguage>()
        val notInstalled = mutableListOf<SupportedLanguage>()
        // Seed first: a fresh install has no pack rows until the repository runs.
        languagePackRepository.ensureSeeded()
        val descriptors = languagePackRepository.packs.first()
        for (tag in byLanguage.keys) {
            when (val lookup = lookupPack(tag, descriptors)) {
                is PackLookup.Ready -> readyPacks[tag] = lookup.pack
                is PackLookup.NotInstalled -> {
                    // One unavailable language must not silence the others.
                    notInstalled += lookup.language
                    skipped += lookup.language
                }
                // No compiled pack for this language at all.
                PackLookup.Unsupported -> {
                    SupportedLanguage.fromTag(tag)?.let { skipped += it }
                }
            }
        }
        val skippedLanguages = skipped.sorted()
        if (readyPacks.isEmpty()) {
            // Nothing at all could be processed: a pack that exists but is not
            // installed is an explicit error; an unsupported language is not.
            val missing = notInstalled.firstOrNull()
            return if (missing != null) {
                LexemeExtractionResult.LanguagePackNotInstalled(missing)
            } else {
                LexemeExtractionResult.Extracted(0, 0, 0, skippedLanguages)
            }
        }

        val writes = mutableListOf<LexemeWrite>()
        var processedLines = 0
        for ((tag, pack) in readyPacks) {
            for (line in byLanguage[tag].orEmpty()) {
                processedLines += 1
                val extracted = LexemeExtractor.extract(pack, line.normalizedText)
                for (lexeme in extracted.lexemes) {
                    writes += LexemeWrite(
                        lexeme = LexemeEntity(
                            externalUuid = UUID.randomUUID().toString(),
                            language = tag,
                            normalizedForm = lexeme.normalizedForm,
                            displayForm = displayFormOf(lexeme),
                            partOfSpeech = lexeme.partOfSpeech,
                            ipa = lexeme.ipa,
                            reading = lexeme.reading,
                            // Dictionary base meaning only; the per-line sense is
                            // left to the later review tickets.
                            baseMeaning = lexeme.meaning,
                            meaningSource = if (lexeme.meaning != null) {
                                LexemeProvenance.DICTIONARY.storageKey
                            } else {
                                null
                            },
                            createdAt = now,
                        ),
                        occurrences = lexeme.occurrences.map { occurrence ->
                            OccurrenceEntity(
                                // Resolved to the stored lexeme id inside the transaction.
                                lexemeId = 0L,
                                lyricLineId = line.lyricLineId,
                                language = tag,
                                surface = occurrence.surface,
                                utf16Start = occurrence.utf16Start,
                                utf16End = occurrence.utf16End,
                                // Best meaning available today: the dictionary
                                // gloss, explicitly labelled as dictionary-sourced.
                                contextualMeaning = lexeme.meaning,
                                provenance = if (lexeme.meaning != null) {
                                    LexemeProvenance.DICTIONARY.storageKey
                                } else {
                                    null
                                },
                                createdAt = now,
                            )
                        },
                    )
                }
            }
        }
        if (writes.isEmpty()) {
            return LexemeExtractionResult.Extracted(processedLines, 0, 0, skippedLanguages)
        }

        return when (val outcome = lexemeDao.upsertLexemesForVersion(trackId, versionUuid, writes)) {
            is LexemeWriteOutcome.Written -> LexemeExtractionResult.Extracted(
                lineCount = processedLines,
                // Distinct head forms: the same word in two lines is one lexeme.
                lexemeCount = writes.map { it.lexeme.normalizedForm }.distinct().size,
                occurrenceCount = outcome.newOccurrences,
                skippedLanguages = skippedLanguages,
            )
            is LexemeWriteOutcome.Rejected -> when (outcome.reason) {
                LexemeWriteRejectionReason.VERSION_NOT_ACTIVE ->
                    LexemeExtractionResult.VersionNotActive(trackId, versionUuid)
                // Defensive branch: a line outside the active target version is
                // refused without writing anything. The UI triggers extraction
                // from a LaunchedEffect without try/catch, so this must return a
                // result instead of throwing.
                LexemeWriteRejectionReason.LINE_NOT_IN_VERSION ->
                    LexemeExtractionResult.VersionNotActive(trackId, versionUuid)
            }
        }
    }

    /**
     * Form stored on the lexeme row.
     *
     * A pack that exposes a reading (Japanese) is shown by its dictionary form:
     * a surface such as 残って changes with every inflection, so it cannot name
     * the review unit, and the learner sees it in the highlighted line anyway.
     * English keeps the T06 behaviour of storing the first surface found.
     */
    private fun displayFormOf(lexeme: ExtractedLexeme): String =
        if (lexeme.reading != null) lexeme.normalizedForm else lexeme.displayForm

    private fun lookupPack(
        tag: String,
        descriptors: List<LanguagePackEntity>,
    ): PackLookup {
        val language = SupportedLanguage.fromTag(tag) ?: return PackLookup.Unsupported
        val pack = registry.packFor(language) ?: return PackLookup.Unsupported
        val descriptor = descriptors.firstOrNull { it.language == language.tag }
        return if (descriptor?.isInstalled == true) {
            PackLookup.Ready(pack)
        } else {
            PackLookup.NotInstalled(language)
        }
    }

    private sealed interface PackLookup {
        data class Ready(val pack: LanguagePack) : PackLookup
        data class NotInstalled(val language: SupportedLanguage) : PackLookup
        data object Unsupported : PackLookup
    }
}
