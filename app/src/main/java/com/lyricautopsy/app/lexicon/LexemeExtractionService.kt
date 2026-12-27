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
import com.lyricautopsy.app.data.PendingExtractionRejectionReason
import com.lyricautopsy.app.data.PendingExtractionWriteOutcome
import com.lyricautopsy.app.data.PendingInitialExtractionWrite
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

    /**
     * Ticket 02: an automatic first-pass caller found no outstanding
     * `pending_lexeme_extractions` row for the active version (already
     * completed, upgraded/restored or consumed by a competing caller). Nothing
     * was read or written, so existing Occurrences, clips and schedules stay.
     */
    data class NoPendingWork(
        val trackId: Long,
        val versionUuid: String,
    ) : LexemeExtractionResult

    /**
     * Ticket 02: a pending first pass raced a dictionary or input change before
     * commit; nothing was written and the pending work remains retryable.
     */
    data class Retryable(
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
     * Explicit extraction for exactly one lyric version of one Song. Callers
     * capture the active version first and pass it explicitly; a superseded or
     * deleted target is rejected. This raw seam stays available for explicit
     * re-extraction and tests.
     */
    suspend fun extractTrack(trackId: Long, versionUuid: String): LexemeExtractionResult

    /**
     * Ticket 02: automatic surfaces (startup backfill, detail entry, version
     * activation) finish only outstanding pending work for the active version.
     * The default keeps older test doubles and explicit implementations
     * source-compatible; [LexemeExtractionService] overrides it with the
     * pending-only transaction.
     */
    suspend fun finishInitialPass(trackId: Long, versionUuid: String): LexemeExtractionResult =
        LexemeExtractionResult.NoPendingWork(trackId, versionUuid)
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
 * - all writes happen in one Room transaction; extraction reuses the designated
 *   recognition default for `(language, normalizedForm)` and occurrences are
 *   unique per lyric line and exact UTF-16 range, so re-running is idempotent.
 *
 * Ticket 02 splits automatic from explicit work:
 * - [finishInitialPass] reads only `pending_lexeme_extractions` rows for the
 *   exact active version, tokenizes outside the writer transaction and applies
 *   ready languages while consuming their pending rows atomically. A version
 *   with no pending row is left byte-for-byte unchanged.
 * - [extractTrack] keeps the explicit full-line extraction contract used by
 *   tests and explicit re-extraction.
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

    override suspend fun finishInitialPass(
        trackId: Long,
        versionUuid: String,
    ): LexemeExtractionResult =
        finishInitialPass(trackId, versionUuid, System.currentTimeMillis())

    /**
     * Ticket 02: finish only outstanding first recognition for [versionUuid]
     * while it is the Song's active version. Tokenization happens outside the
     * writer transaction; the transaction then rechecks pending status,
     * ownership, lines, active version and dictionary revision before writing
     * Occurrences and deleting the consumed pending rows together.
     */
    suspend fun finishInitialPass(
        trackId: Long,
        versionUuid: String,
        now: Long,
    ): LexemeExtractionResult {
        if (versionUuid.isBlank() || !lexemeDao.isVersionActive(trackId, versionUuid)) {
            return LexemeExtractionResult.VersionNotActive(trackId, versionUuid)
        }
        val pendingTags = lexemeDao.pendingExtractionLanguages(versionUuid)
        if (pendingTags.isEmpty()) {
            return LexemeExtractionResult.NoPendingWork(trackId, versionUuid)
        }
        val lines = lexemeDao.lyricLinesForVersion(trackId, versionUuid)
        val byLanguage = lines
            .mapNotNull { line ->
                SupportedLanguage.fromTag(line.language)?.let { language -> language.tag to line }
            }
            .groupBy({ it.first }, { it.second })
        val readiness = resolvePacks(pendingTags)
        val batches = mutableListOf<PendingInitialExtractionWrite>()
        val batchLineCounts = mutableMapOf<String, Int>()
        val batchLexemeCounts = mutableMapOf<String, Int>()
        for (rawTag in pendingTags) {
            val language = SupportedLanguage.fromTag(rawTag) ?: continue
            val tag = language.tag
            val pack = readiness.ready[tag] ?: continue
            val languageLines = byLanguage[tag].orEmpty()
            // Read the revision and imported heads before tokenization; the
            // write transaction rechecks the revision so a stale pass cannot
            // commit candidates computed from changed dictionary data.
            val revision = lexemeDao.dictionaryRevisionFor(tag) ?: 0L
            val (importedHeadwords, learnerHeadwords) = recognitionHeads(tag)
            val writes = buildWrites(
                pack,
                tag,
                languageLines,
                importedHeadwords,
                learnerHeadwords,
                now,
            )
            batchLineCounts[tag] = languageLines.size
            batchLexemeCounts[tag] = writes.map { it.lexeme.normalizedForm }.distinct().size
            batches += PendingInitialExtractionWrite(
                language = tag,
                dictionaryRevision = revision,
                writes = writes,
            )
        }
        val skippedLanguages = readiness.skipped
        if (batches.isEmpty()) {
            val missing = readiness.notInstalled.firstOrNull()
            return if (missing != null) {
                LexemeExtractionResult.LanguagePackNotInstalled(missing)
            } else {
                LexemeExtractionResult.Extracted(0, 0, 0, skippedLanguages)
            }
        }
        return when (
            val outcome = lexemeDao.applyPendingLexemeExtractions(
                trackId = trackId,
                versionUuid = versionUuid,
                expectedLines = lines,
                batches = batches,
            )
        ) {
            is PendingExtractionWriteOutcome.Applied -> {
                if (outcome.appliedLanguages.isEmpty()) {
                    // A competing caller consumed every ready language first.
                    LexemeExtractionResult.NoPendingWork(trackId, versionUuid)
                } else {
                    LexemeExtractionResult.Extracted(
                        lineCount = outcome.appliedLanguages.sumOf { batchLineCounts[it] ?: 0 },
                        lexemeCount = outcome.appliedLanguages.sumOf { batchLexemeCounts[it] ?: 0 },
                        occurrenceCount = outcome.newOccurrences,
                        skippedLanguages = skippedLanguages,
                    )
                }
            }
            is PendingExtractionWriteOutcome.Rejected -> when (outcome.reason) {
                PendingExtractionRejectionReason.VERSION_NOT_ACTIVE ->
                    LexemeExtractionResult.VersionNotActive(trackId, versionUuid)
                PendingExtractionRejectionReason.INPUT_CHANGED,
                PendingExtractionRejectionReason.DICTIONARY_CHANGED,
                PendingExtractionRejectionReason.LINE_NOT_IN_VERSION,
                -> LexemeExtractionResult.Retryable(trackId, versionUuid)
            }
        }
    }

    private suspend fun extractLines(
        trackId: Long,
        versionUuid: String,
        lines: List<LyricLineEntity>,
        now: Long,
    ): LexemeExtractionResult {
        val byLanguage = lines
            .mapNotNull { line ->
                SupportedLanguage.fromTag(line.language)?.let { language -> language.tag to line }
            }
            .groupBy({ it.first }, { it.second })
        if (byLanguage.isEmpty()) return LexemeExtractionResult.Extracted(0, 0, 0)

        val readiness = resolvePacks(byLanguage.keys)
        val skippedLanguages = readiness.skipped
        if (readiness.ready.isEmpty()) {
            // Nothing at all could be processed: a pack that exists but is not
            // installed is an explicit error; an unsupported language is not.
            val missing = readiness.notInstalled.firstOrNull()
            return if (missing != null) {
                LexemeExtractionResult.LanguagePackNotInstalled(missing)
            } else {
                LexemeExtractionResult.Extracted(0, 0, 0, skippedLanguages)
            }
        }

        val writes = mutableListOf<LexemeWrite>()
        var processedLines = 0
        for ((tag, pack) in readiness.ready) {
            val languageLines = byLanguage[tag].orEmpty()
            processedLines += languageLines.size
            val (importedHeadwords, learnerHeadwords) = recognitionHeads(tag)
            writes += buildWrites(
                pack,
                tag,
                languageLines,
                importedHeadwords,
                learnerHeadwords,
                now,
            )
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
     * Ticket 04: built-in pack rules plus imported heads and learner-created
     * heads. A created headword that is already the designated default resolves
     * to that existing row inside the write transaction, so future songs link
     * to it without creating a duplicate lexeme or rewriting existing lyrics.
     */
    private suspend fun recognitionHeads(
        languageTag: String,
    ): Pair<List<String>, List<String>> = lexemeDao.importedHeadwordsFor(languageTag) to
        lexemeDao.learnerCreatedHeadwordsFor(languageTag)

    /** Builds one line's writes from built-in pack rules plus recognition heads. */
    private fun buildWrites(
        pack: LanguagePack,
        languageTag: String,
        lines: List<LyricLineEntity>,
        importedHeadwords: List<String>,
        learnerHeadwords: List<String>,
        now: Long,
    ): List<LexemeWrite> {
        val writes = mutableListOf<LexemeWrite>()
        for (line in lines) {
            val extracted = LexemeExtractor.extract(
                pack,
                line.normalizedText,
                importedHeadwords,
                learnerHeadwords,
            )
            for (lexeme in extracted.lexemes) {
                writes += LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = UUID.randomUUID().toString(),
                        language = languageTag,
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
                        learnerCreated = false,
                        recognitionDefault = 1,
                    ),
                    occurrences = lexeme.occurrences.map { occurrence ->
                        OccurrenceEntity(
                            // Resolved to the stored lexeme id inside the transaction.
                            lexemeId = 0L,
                            lyricLineId = line.lyricLineId,
                            language = languageTag,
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
        return writes
    }

    private suspend fun resolvePacks(tags: Collection<String>): PackReadiness {
        val ready = linkedMapOf<String, LanguagePack>()
        val skipped = mutableSetOf<SupportedLanguage>()
        val notInstalled = mutableListOf<SupportedLanguage>()
        // Seed first: a fresh install has no pack rows until the repository runs.
        languagePackRepository.ensureSeeded()
        val descriptors = languagePackRepository.packs.first()
        for (rawTag in tags) {
            val language = SupportedLanguage.fromTag(rawTag)
            val tag = language?.tag ?: rawTag
            when (val lookup = lookupPack(tag, descriptors)) {
                is PackLookup.Ready -> ready[tag] = lookup.pack
                is PackLookup.NotInstalled -> {
                    // One unavailable language must not silence the others.
                    notInstalled += lookup.language
                    skipped += lookup.language
                }
                // No compiled pack for this language at all.
                PackLookup.Unsupported -> {
                    language?.let { skipped += it }
                }
            }
        }
        return PackReadiness(
            ready = ready,
            skipped = skipped.sorted(),
            notInstalled = notInstalled,
        )
    }

    private data class PackReadiness(
        val ready: Map<String, LanguagePack>,
        val skipped: List<SupportedLanguage>,
        val notInstalled: List<SupportedLanguage>,
    )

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
