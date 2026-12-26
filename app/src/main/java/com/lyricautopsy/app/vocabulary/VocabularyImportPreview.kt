package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.lexicon.EnglishLanguagePack
import com.lyricautopsy.app.lexicon.JapaneseLanguagePack
import com.lyricautopsy.app.model.SupportedLanguage
import java.util.Locale

/**
 * Group naming rules shared with vocabulary management: preset names supply
 * labels only, and custom names are normalized by trimming, collapsing
 * whitespace and lowercasing with [Locale.ROOT].
 */
object VocabularyGroupPolicy {
    val englishPresets: List<String> = listOf("IELTS", "CET-4", "CET-6", "TOEFL")
    val japanesePresets: List<String> = listOf("N5", "N4", "N3", "N2", "N1")

    private val WHITESPACE = Regex("[\\s\\p{Z}]+")

    fun presetsFor(language: SupportedLanguage): List<String> = when (language) {
        SupportedLanguage.ENGLISH -> englishPresets
        SupportedLanguage.JAPANESE -> japanesePresets
    }

    fun normalizeKey(raw: String): String =
        raw.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)

    fun displayName(raw: String): String =
        raw.trim().replace(WHITESPACE, " ")
}

/** Trimmed display spelling and normalized identity spelling of one headword. */
data class VocabularyHeadwordForm(
    val displayForm: String,
    val normalizedForm: String,
)

/**
 * Database guide §3 identity conversion, reused for dictionary rows,
 * group-only rows and new imported recognition candidates.
 *
 * English uses [EnglishLanguagePack.normalize] after collapsing phrase
 * whitespace; it never applies lyric lemmatization, so noun *saw* stays *saw*
 * and never becomes *see*. Japanese uses NFKC and resolves a matching existing
 * pack head to its canonical spelling; a reading is never used as a kanji
 * identity.
 */
object VocabularyHeadwordNormalizer {
    private val WHITESPACE = Regex("[\\s\\p{Z}]+")

    fun displayForm(raw: String): String = raw.trim()

    fun normalize(language: SupportedLanguage, raw: String): String = when (language) {
        SupportedLanguage.ENGLISH ->
            EnglishLanguagePack.INSTANCE.normalize(raw.trim().replace(WHITESPACE, " "))
        SupportedLanguage.JAPANESE ->
            JapaneseLanguagePack.INSTANCE.canonicalHeadForm(raw.trim())
    }

    /**
     * Ticket 07: kana-folded key used only to look up candidate existing heads.
     * English has no folded candidate key (its identity is already normalized).
     * A Japanese reading or kana spelling produces a candidate at most; it never
     * becomes a kanji identity on its own.
     */
    fun foldedCandidateForm(language: SupportedLanguage, normalizedOrRaw: String): String? =
        when (language) {
            SupportedLanguage.ENGLISH -> null
            SupportedLanguage.JAPANESE ->
                JapaneseLanguagePack.INSTANCE.normalize(normalizedOrRaw.trim())
        }

    fun displayAndNormalize(language: SupportedLanguage, raw: String): VocabularyHeadwordForm? {
        val display = displayForm(raw)
        if (display.isEmpty()) return null
        val normalized = normalize(language, display)
        if (normalized.isEmpty()) return null
        return VocabularyHeadwordForm(display, normalized)
    }
}

/**
 * Pure preview: parse one file under [configuration] and classify every
 * data row as valid or rejected. No database access and no write path.
 */
fun previewVocabularyImport(
    rawText: String,
    configuration: VocabularyImportConfiguration,
): VocabularyImportPreview {
    val parseOutcome = VocabularyFileParser.parse(
        text = rawText,
        delimiter = configuration.delimiter,
        hasHeaders = configuration.hasHeaders,
    )
    if (parseOutcome is VocabularyParseOutcome.Failure) {
        return VocabularyImportPreview(
            configuration = configuration,
            parsedFile = null,
            parseError = parseOutcome.reason,
            rows = emptyList(),
            validRows = emptyList(),
            rejectedRows = emptyList(),
            distinctHeads = emptyList(),
            blockers = emptyList(),
        )
    }
    val parsed = (parseOutcome as VocabularyParseOutcome.Success).file
    val blockers = ArrayList<VocabularyImportBlocker>()
    val uses = configuration.uses
    val mapping = configuration.mapping
    if (!uses.anySelected) blockers += VocabularyImportBlocker.NO_USE
    if (mapping.headword == null) blockers += VocabularyImportBlocker.HEADWORD_COLUMN_MISSING
    val mappedIndices = mapping.mappedColumns.map { it.second }
    if (mappedIndices.any { it !in 0 until parsed.columnCount }) {
        blockers += VocabularyImportBlocker.COLUMN_MAPPING_INVALID
    }
    if (mappedIndices.size != mappedIndices.toSet().size) {
        blockers += VocabularyImportBlocker.DUPLICATE_COLUMN_MAPPING
    }
    val destinationRaw = configuration.destinationGroup?.takeIf { it.isNotBlank() }
    val destinationKey = destinationRaw?.let { VocabularyGroupPolicy.normalizeKey(it) }?.takeIf { it.isNotEmpty() }
    if (uses.membership && mapping.group == null && destinationKey == null) {
        blockers += VocabularyImportBlocker.GROUP_DESTINATION_MISSING
    }

    val rows = ArrayList<VocabularyPreviewRow>()
    val validRows = ArrayList<VocabularyValidRow>()
    val rejectedRows = ArrayList<VocabularyRejectedRow>()
    val distinctHeads = LinkedHashSet<VocabularyHeadIdentity>()

    fun reject(record: VocabularySourceRecord, reason: String) {
        rejectedRows += VocabularyRejectedRow(
            sourceRowNumber = record.sourceRowNumber,
            cells = record.cells,
            reason = reason,
        )
        rows += VocabularyPreviewRow(
            sourceRowNumber = record.sourceRowNumber,
            cells = record.cells,
            status = VocabularyPreviewRowStatus.REJECTED,
            reason = reason,
        )
    }

    for (record in parsed.dataRecords) {
        val rawHead = record.cellOrNull(mapping.headword)?.trim().orEmpty()
        if (rawHead.isEmpty()) {
            reject(record, "缺少词头")
            continue
        }

        val rawLanguage = record.cellOrNull(mapping.language)?.trim().orEmpty()
        val language: SupportedLanguage = if (rawLanguage.isEmpty()) {
            // A default fills only a missing language; explicit tags are judged.
            configuration.defaultLanguage
        } else {
            val explicit = SupportedLanguage.fromTag(rawLanguage)
            if (explicit == null) {
                reject(record, "不支持的语言：$rawLanguage")
                continue
            }
            explicit
        }

        val head = VocabularyHeadwordNormalizer.displayAndNormalize(language, rawHead)
        if (head == null) {
            reject(record, "缺少词头")
            continue
        }

        var meaning: String? = null
        var partOfSpeech: String? = null
        var ipa: String? = null
        var reading: String? = null
        if (uses.dictionary) {
            meaning = record.cellOrNull(mapping.meaning).textOrNull()
            partOfSpeech = record.cellOrNull(mapping.partOfSpeech).textOrNull()
            ipa = record.cellOrNull(mapping.ipa).textOrNull()
            reading = record.cellOrNull(mapping.kana).textOrNull()
            val pronunciationError = pronunciationError(language, ipa, reading)
            if (pronunciationError != null) {
                reject(record, pronunciationError)
                continue
            }
        }

        var groupDisplayName: String? = null
        var groupKey: String? = null
        if (uses.membership) {
            val rawGroup = record.cellOrNull(mapping.group).textOrNull()
                ?: destinationRaw
            if (rawGroup == null || rawGroup.isBlank()) {
                reject(record, "缺少分组")
                continue
            }
            val display = VocabularyGroupPolicy.displayName(rawGroup)
            val key = VocabularyGroupPolicy.normalizeKey(rawGroup)
            if (display.isEmpty() || key.isEmpty()) {
                reject(record, "分组名称为空")
                continue
            }
            groupDisplayName = display
            groupKey = key
        }

        val valid = VocabularyValidRow(
            sourceRowNumber = record.sourceRowNumber,
            language = language,
            displayForm = head.displayForm,
            normalizedForm = head.normalizedForm,
            meaning = meaning,
            partOfSpeech = partOfSpeech,
            ipa = ipa,
            reading = reading,
            groupDisplayName = groupDisplayName,
            groupKey = groupKey,
        )
        validRows += valid
        distinctHeads += valid.identity
        rows += VocabularyPreviewRow(
            sourceRowNumber = record.sourceRowNumber,
            cells = record.cells,
            status = VocabularyPreviewRowStatus.VALID,
        )
    }

    if (validRows.isEmpty()) {
        blockers += VocabularyImportBlocker.NO_VALID_ROWS
    }

    return VocabularyImportPreview(
        configuration = configuration,
        parsedFile = parsed,
        parseError = null,
        rows = rows,
        validRows = validRows,
        rejectedRows = rejectedRows,
        distinctHeads = distinctHeads.toList(),
        blockers = blockers,
    )
}

private fun VocabularySourceRecord.cellOrNull(index: Int?): String? =
    index?.let { cells.getOrNull(it) }

private fun String?.textOrNull(): String? =
    this?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Incompatible pronunciation rules: IPA belongs only to English and kana only
 * to Japanese. A blank cell is absent and never conflicts. Explicit tags are
 * never reinterpreted to make a pronunciation fit.
 */
private fun pronunciationError(
    language: SupportedLanguage,
    ipa: String?,
    kana: String?,
): String? = when (language) {
    SupportedLanguage.JAPANESE -> when {
        ipa != null -> "读音不兼容：日语词条不接受 IPA 读音"
        kana != null && !isKanaReading(kana) -> "读音不兼容：假名读音格式无效"
        else -> null
    }
    SupportedLanguage.ENGLISH -> when {
        kana != null -> "读音不兼容：英语词条不接受假名读音"
        ipa != null && containsJapaneseScript(ipa) -> "读音不兼容：IPA 内容包含假名"
        else -> null
    }
}

private fun containsJapaneseScript(value: String): Boolean = value.any { character ->
    character in '\u3041'..'\u30FF' ||
        character in '\u4E00'..'\u9FFF' ||
        character in '\uFF66'..'\uFF9F'
}

private fun isKanaReading(value: String): Boolean = value.isNotEmpty() && value.all { character ->
    character in '\u3041'..'\u3096' ||
        character == '\u309D' || character == '\u309E' ||
        character in '\u30A1'..'\u30FA' ||
        character == '\u30FC' || character == '\u30FD' || character == '\u30FE' ||
        character == '\u30FB' ||
        character in '\uFF66'..'\uFF9F' ||
        character == ' ' || character == '\u3000'
}
