package com.lyricautopsy.app.vocabulary

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Ticket 05 · 06 · 08 · 09
 *
 * Pure vocabulary import preview types. Nothing in this file reads or writes
 * Room, so a preview can be built, inspected and discarded without touching
 * the learner's library. Ticket 06 (reference dictionary) and Ticket 08
 * (group membership) extend the same parsed/validated snapshot.
 */
enum class VocabularyImportDelimiter(
    val delimiterChar: Char,
    val label: String,
) {
    CSV(',', "逗号（CSV）"),
    TSV('\t', "制表符（TSV）"),
}

/** One logical source record with the physical line it started on. */
data class VocabularySourceRecord(
    val sourceRowNumber: Int,
    val cells: List<String>,
)

/** Delimiter-specific parse result before any header or mapping policy. */
data class VocabularyParsedFile(
    val delimiter: VocabularyImportDelimiter,
    val hasHeaders: Boolean,
    val header: List<String>?,
    val dataRecords: List<VocabularySourceRecord>,
    val columnCount: Int,
)

sealed interface VocabularyParseOutcome {
    data class Success(val file: VocabularyParsedFile) : VocabularyParseOutcome
    data class Failure(val reason: String) : VocabularyParseOutcome
}

/** Logical column a source column may be mapped to. */
enum class VocabularyColumn(
    val key: String,
    val label: String,
) {
    HEADWORD("headword", "词头"),
    LANGUAGE("language", "语言"),
    MEANING("meaning", "释义"),
    PART_OF_SPEECH("pos", "词性"),
    IPA("ipa", "IPA（英语）"),
    KANA("kana", "假名（日语）"),
    GROUP("group", "分组"),
}

/**
 * Column mapping by zero-based source column index. `null` means the field is
 * not supplied by the file. The same mapping is reused by every use of the
 * preview; fields that are not applicable (for example group without
 * membership) are ignored during validation.
 */
data class VocabularyColumnMapping(
    val headword: Int? = null,
    val language: Int? = null,
    val meaning: Int? = null,
    val partOfSpeech: Int? = null,
    val ipa: Int? = null,
    val kana: Int? = null,
    val group: Int? = null,
) {
    fun columnFor(column: VocabularyColumn): Int? = when (column) {
        VocabularyColumn.HEADWORD -> headword
        VocabularyColumn.LANGUAGE -> language
        VocabularyColumn.MEANING -> meaning
        VocabularyColumn.PART_OF_SPEECH -> partOfSpeech
        VocabularyColumn.IPA -> ipa
        VocabularyColumn.KANA -> kana
        VocabularyColumn.GROUP -> group
    }

    fun withColumn(column: VocabularyColumn, index: Int?): VocabularyColumnMapping = when (column) {
        VocabularyColumn.HEADWORD -> copy(headword = index)
        VocabularyColumn.LANGUAGE -> copy(language = index)
        VocabularyColumn.MEANING -> copy(meaning = index)
        VocabularyColumn.PART_OF_SPEECH -> copy(partOfSpeech = index)
        VocabularyColumn.IPA -> copy(ipa = index)
        VocabularyColumn.KANA -> copy(kana = index)
        VocabularyColumn.GROUP -> copy(group = index)
    }

    /** Every mapped column in declaration order, for validation and UI. */
    val mappedColumns: List<Pair<VocabularyColumn, Int>>
        get() = VocabularyColumn.entries.mapNotNull { column ->
            columnFor(column)?.let { column to it }
        }
}

/** Dictionary lookup and/or group membership; both may be selected. */
data class VocabularyImportUses(
    val dictionary: Boolean = true,
    val membership: Boolean = false,
) {
    val anySelected: Boolean get() = dictionary || membership
}

/** Everything that can change the preview without changing the chosen file. */
data class VocabularyImportConfiguration(
    val delimiter: VocabularyImportDelimiter = VocabularyImportDelimiter.CSV,
    val hasHeaders: Boolean = true,
    val uses: VocabularyImportUses = VocabularyImportUses(),
    val mapping: VocabularyColumnMapping = VocabularyColumnMapping(),
    val defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    /**
     * Destination for headword-only group lists, or fallback when a mapped
     * group cell is blank. Preset or custom display name; blank is absent.
     */
    val destinationGroup: String? = null,
)

/** Reasons an entire preview cannot be confirmed, independent of row errors. */
enum class VocabularyImportBlocker(val message: String) {
    NO_USE("请至少选择参考词典或分组词表"),
    HEADWORD_COLUMN_MISSING("请映射词头列（Headword）"),
    COLUMN_MAPPING_INVALID("列映射超出文件列范围"),
    DUPLICATE_COLUMN_MAPPING("同一列不能映射到多个字段"),
    GROUP_DESTINATION_MISSING("分组词表需要映射分组列或选择目标分组"),
    NO_VALID_ROWS("没有可导入的有效行"),
}

/** Normalized identity key: one headword per language. */
data class VocabularyHeadIdentity(
    val language: String,
    val normalizedForm: String,
)

data class VocabularyValidRow(
    val sourceRowNumber: Int,
    val language: SupportedLanguage,
    val displayForm: String,
    val normalizedForm: String,
    val meaning: String? = null,
    val partOfSpeech: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
    val groupDisplayName: String? = null,
    val groupKey: String? = null,
) {
    val identity: VocabularyHeadIdentity
        get() = VocabularyHeadIdentity(language.tag, normalizedForm)
}

data class VocabularyRejectedRow(
    val sourceRowNumber: Int,
    val cells: List<String>,
    val reason: String,
)

enum class VocabularyPreviewRowStatus { VALID, REJECTED }

/** One source row as the preview lists it, valid or rejected. */
data class VocabularyPreviewRow(
    val sourceRowNumber: Int,
    val cells: List<String>,
    val status: VocabularyPreviewRowStatus,
    val reason: String? = null,
)

/**
 * Complete read-only result of parsing and validating one file under one
 * configuration. Counts and reasons are derived only from this snapshot.
 */
data class VocabularyImportPreview(
    val configuration: VocabularyImportConfiguration,
    val parsedFile: VocabularyParsedFile?,
    val parseError: String?,
    val rows: List<VocabularyPreviewRow>,
    val validRows: List<VocabularyValidRow>,
    val rejectedRows: List<VocabularyRejectedRow>,
    val distinctHeads: List<VocabularyHeadIdentity>,
    val blockers: List<VocabularyImportBlocker>,
) {
    val header: List<String>? get() = parsedFile?.header
    val columnCount: Int get() = parsedFile?.columnCount ?: 0
    val validRowCount: Int get() = validRows.size
    val rejectedRowCount: Int get() = rejectedRows.size
    val distinctHeadCount: Int get() = distinctHeads.size
    val isBlocked: Boolean get() = parseError != null || blockers.isNotEmpty()

    /** Errors require explicit acknowledgment before confirmation. */
    val requiresErrorAcknowledgment: Boolean get() = rejectedRows.isNotEmpty()

    /**
     * Pure confirmation gate: no blocker or parse error, at least one valid
     * row, and explicit acknowledgment when rejected rows are skipped.
     */
    fun canConfirm(errorsAcknowledged: Boolean): Boolean =
        !isBlocked &&
            validRows.isNotEmpty() &&
            (!requiresErrorAcknowledgment || errorsAcknowledged)
}

/**
 * Immutable editing state of the preview. Any change to the file or to the
 * configuration (delimiter, headers, uses, mapping, default language or
 * destination) computes a fresh preview and clears earlier acknowledgment.
 * There is no write path here; leaving the screen discards the instance.
 */
data class VocabularyImportDraft(
    val fileName: String? = null,
    val rawText: String? = null,
    val configuration: VocabularyImportConfiguration = VocabularyImportConfiguration(),
    val errorsAcknowledged: Boolean = false,
) {
    val hasFile: Boolean get() = rawText != null

    fun withFile(fileName: String, rawText: String): VocabularyImportDraft =
        copy(fileName = fileName, rawText = rawText, errorsAcknowledged = false)

    fun clearFile(): VocabularyImportDraft =
        copy(fileName = null, rawText = null, errorsAcknowledged = false)

    fun withConfiguration(configuration: VocabularyImportConfiguration): VocabularyImportDraft =
        if (configuration == this.configuration) {
            this
        } else {
            copy(configuration = configuration, errorsAcknowledged = false)
        }

    fun acknowledgeErrors(acknowledged: Boolean): VocabularyImportDraft =
        copy(errorsAcknowledged = acknowledged)

    fun preview(): VocabularyImportPreview? =
        rawText?.let { previewVocabularyImport(it, configuration) }

    /** Convenience for callers that only need the gate, never a write. */
    fun canConfirm(): Boolean = preview()?.canConfirm(errorsAcknowledged) == true
}
