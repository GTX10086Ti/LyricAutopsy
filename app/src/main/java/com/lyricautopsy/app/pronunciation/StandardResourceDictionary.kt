package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryHeadStatus
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryPlan
import com.lyricautopsy.app.vocabulary.VocabularyFileParser
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.VocabularyParseOutcome
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.nio.charset.CharacterCodingException
import java.util.Locale

/**
 * Ticket 13: one format-1 `dictionary.csv` table read with the existing V1.3
 * field rules (`headword`, `kana` for Japanese or `ipa` for English, `meaning`,
 * `pos`). Parsing and validation are pure: the caller decides when a plan is
 * computed and committed.
 */
internal const val PACK_DICTIONARY_PATH = "dictionary.csv"
internal const val PACK_TYPE_DICTIONARY = "dictionary"
internal const val PACK_TYPE_COMBINED = "combined"

private val DICTIONARY_COLUMNS = setOf("headword", "kana", "ipa", "meaning", "pos")

/** One unusable dictionary row, reported by its own source line. */
data class ResourceDictionaryRejectedRow(
    val sourceRowNumber: Int,
    val reason: String,
)

data class ResourceDictionaryParse(
    val validRows: List<VocabularyValidRow>,
    val rejected: List<ResourceDictionaryRejectedRow> = emptyList(),
    val fatalReason: String? = null,
)

/**
 * Reads the dictionary table of a `dictionary` or `combined` edition. Unknown
 * or duplicate columns, a missing `headword` column and an empty table are
 * fatal; per-row defects (missing headword, kana in an English table, IPA in a
 * Japanese table) stay individually reported so valid definitions survive.
 */
internal fun parseResourceDictionaryTable(
    bytes: ByteArray,
    manifest: PronunciationPackManifest,
): ResourceDictionaryParse {
    val text = try {
        decodeStrictUtf8(bytes)
    } catch (_: CharacterCodingException) {
        return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 不是有效的 UTF-8 文本",
        )
    }
    val source = text.removePrefix("\uFEFF")
    if (source.isBlank()) {
        return ResourceDictionaryParse(emptyList(), fatalReason = "dictionary.csv 为空")
    }
    val parsed = when (
        val outcome = VocabularyFileParser.parse(
            text = source,
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
        )
    ) {
        is VocabularyParseOutcome.Failure -> return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 解析失败：${outcome.reason}",
        )
        is VocabularyParseOutcome.Success -> outcome.file
    }
    val header = parsed.header ?: return ResourceDictionaryParse(
        emptyList(),
        fatalReason = "dictionary.csv 缺少表头",
    )
    val names = header.map { it.trim().lowercase(Locale.ROOT) }
    val unknown = names.filter { it !in DICTIONARY_COLUMNS }
    if (unknown.isNotEmpty()) {
        return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 表头包含未知列：${unknown.joinToString("、")}",
        )
    }
    if (names.size != names.toSet().size) {
        return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 表头包含重复列",
        )
    }
    if ("headword" !in names) {
        return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 表头必须包含 headword",
        )
    }
    if (parsed.dataRecords.isEmpty()) {
        return ResourceDictionaryParse(
            emptyList(),
            fatalReason = "dictionary.csv 没有词条行",
        )
    }
    fun indexOf(name: String): Int? = names.indexOf(name).takeIf { it >= 0 }
    val preview = previewVocabularyImport(
        rawText = source,
        configuration = VocabularyImportConfiguration(
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
            uses = VocabularyImportUses(dictionary = true, membership = false),
            mapping = VocabularyColumnMapping(
                headword = indexOf("headword"),
                meaning = indexOf("meaning"),
                partOfSpeech = indexOf("pos"),
                ipa = indexOf("ipa"),
                kana = indexOf("kana"),
            ),
            defaultLanguage = manifest.supportedLanguage,
        ),
    )
    preview.parseError?.let { reason ->
        return ResourceDictionaryParse(emptyList(), fatalReason = "dictionary.csv 解析失败：$reason")
    }
    return ResourceDictionaryParse(
        validRows = preview.validRows,
        rejected = preview.rejectedRows.map { row ->
            ResourceDictionaryRejectedRow(
                sourceRowNumber = row.sourceRowNumber,
                reason = row.reason,
            )
        },
    )
}

/** One head shown by 查看词典差异: locally stored values next to the package's. */
data class ResourceDictionaryDiffEntry(
    val headword: String,
    val status: VocabularyDictionaryHeadStatus,
    val localValues: List<String>,
    val packageValues: List<String>,
)

data class ResourceDictionaryDiff(
    val entries: List<ResourceDictionaryDiffEntry>,
    val totalChanged: Int,
    val additions: Int,
    val updates: Int,
    val retained: Int,
    val unresolved: Int,
) {
    val isEmpty: Boolean get() = totalChanged == 0
}

/**
 * Pure 查看词典差异 content: only heads the package would add or change, with
 * the local sense labels and the package's proposed sense labels. Retained and
 * unresolved heads are counted, never listed as changes.
 */
fun resourceDictionaryDiff(
    plan: VocabularyDictionaryPlan?,
    limit: Int = 20,
): ResourceDictionaryDiff {
    if (plan == null) {
        return ResourceDictionaryDiff(emptyList(), 0, 0, 0, 0, 0)
    }
    val changed = plan.languages.flatMap { language ->
        language.heads.filter { head ->
            head.status == VocabularyDictionaryHeadStatus.ADDITION ||
                (head.existedBefore && head.hasChanges)
        }
    }
    val entries = changed.take(limit).map { head ->
        ResourceDictionaryDiffEntry(
            headword = head.proposedDisplayForm,
            status = head.status,
            localValues = head.priorSenses.map { it.label() },
            packageValues = head.proposedSenses.map { it.label() },
        )
    }
    return ResourceDictionaryDiff(
        entries = entries,
        totalChanged = changed.size,
        additions = plan.additions,
        updates = plan.updated,
        retained = plan.retained,
        unresolved = plan.unresolved + plan.unresolvedBindings,
    )
}
