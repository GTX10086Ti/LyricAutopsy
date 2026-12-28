package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.DictionaryPackageReceiptEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.stringOrNull
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryPlan
import com.lyricautopsy.app.vocabulary.VocabularyFileParser
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyParseOutcome
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.text.Normalizer
import java.util.UUID

internal const val PACK_MANIFEST_PATH = "manifest.json"
internal const val PACK_TABLE_PATH = "pronunciation.csv"
internal const val PACK_FORMAT_VERSION = 1L
internal const val PACK_TYPE_PRONUNCIATION = "pronunciation"

private val TABLE_COLUMNS = listOf("recording_id", "headword", "reading", "label", "audio")
private val RESERVED_ROOT_FILES = setOf(
    "manifest.json",
    "pronunciation.csv",
    "dictionary.csv",
    "LICENSE.txt",
)
private val EXTENSION_PATTERN = Regex("[a-z0-9]{1,5}")
private const val MAX_ID_LENGTH = 200
private const val MAX_LABEL_LENGTH = 200

data class PronunciationPackManifest(
    val formatVersion: Int,
    val packageId: String,
    val version: String,
    val name: String,
    val language: String,
    val type: String,
    val author: String?,
) {
    val supportedLanguage: SupportedLanguage
        get() = SupportedLanguage.fromTag(language)
            ?: error("Unsupported manifest language: $language")

    val typeLabel: String
        get() = when (type) {
            PACK_TYPE_PRONUNCIATION -> "发音包"
            PACK_TYPE_DICTIONARY -> "词典"
            PACK_TYPE_COMBINED -> "合并包"
            else -> type
        }

    /** Ticket 13: a dictionary-only edition carries no pronunciation table. */
    val hasAudioComponent: Boolean get() = type != PACK_TYPE_DICTIONARY

    /** Ticket 13: a pronunciation-only edition carries no dictionary table. */
    val hasDictionaryComponent: Boolean get() = type != PACK_TYPE_PRONUNCIATION
}

internal sealed interface ManifestParseResult {
    data class Valid(val manifest: PronunciationPackManifest) : ManifestParseResult
    data class Rejected(val reason: String) : ManifestParseResult
}

internal fun parseStandardManifest(text: String): ManifestParseResult {
    val source = text.removePrefix("\uFEFF")
    if (source.isBlank()) return ManifestParseResult.Rejected("manifest.json 为空")
    val root = try {
        Json.parse(source)
    } catch (exception: JsonException) {
        return ManifestParseResult.Rejected(
            "manifest.json 不是有效的 JSON：${exception.message ?: "格式错误"}",
        )
    }
    if (root !is JsonValue.Obj) {
        return ManifestParseResult.Rejected("manifest.json 顶层必须是对象")
    }
    val formatVersion = (root.entries["formatVersion"] as? JsonValue.Num)?.value
        ?: return ManifestParseResult.Rejected("manifest.json 缺少整数 formatVersion")
    if (formatVersion != PACK_FORMAT_VERSION) {
        return ManifestParseResult.Rejected(
            "不支持的资源格式版本：$formatVersion（仅支持 $PACK_FORMAT_VERSION）",
        )
    }
    val packageId = root.stringOrNull("packageId")?.trim().orEmpty()
    if (packageId.isEmpty()) {
        return ManifestParseResult.Rejected("manifest.json 缺少非空 packageId")
    }
    if (packageId.length > MAX_ID_LENGTH || packageId.hasControlChars()) {
        return ManifestParseResult.Rejected("manifest.json 的 packageId 无效")
    }
    val version = root.stringOrNull("version")?.trim().orEmpty()
    if (version.isEmpty()) {
        return ManifestParseResult.Rejected("manifest.json 缺少非空 version")
    }
    if (version.length > MAX_ID_LENGTH || version.hasControlChars()) {
        return ManifestParseResult.Rejected("manifest.json 的 version 无效")
    }
    val name = root.stringOrNull("name")?.trim().orEmpty()
    if (name.isEmpty()) {
        return ManifestParseResult.Rejected("manifest.json 缺少非空 name")
    }
    if (name.length > MAX_LABEL_LENGTH || name.hasControlChars()) {
        return ManifestParseResult.Rejected("manifest.json 的 name 无效")
    }
    val language = root.stringOrNull("language")?.trim().orEmpty()
    if (language != "ja" && language != "en") {
        return ManifestParseResult.Rejected(
            "不支持的资源包语言：${language.ifEmpty { "（缺失）" }}（仅支持 ja、en）",
        )
    }
    val type = root.stringOrNull("type")?.trim().orEmpty()
    if (type != PACK_TYPE_PRONUNCIATION && type != PACK_TYPE_DICTIONARY && type != PACK_TYPE_COMBINED) {
        return ManifestParseResult.Rejected(
            "不支持的资源包类型：${type.ifEmpty { "（缺失）" }}",
        )
    }
    val authorNode = root.entries["author"]
    val author = when (authorNode) {
        null, JsonValue.Null -> null
        is JsonValue.Str -> authorNode.value.trim().takeIf { it.isNotEmpty() }
        else -> return ManifestParseResult.Rejected("manifest.json 的 author 必须是字符串")
    }
    if (author != null && (author.length > MAX_LABEL_LENGTH || author.hasControlChars())) {
        return ManifestParseResult.Rejected("manifest.json 的 author 无效")
    }
    return ManifestParseResult.Valid(
        PronunciationPackManifest(
            formatVersion = formatVersion.toInt(),
            packageId = packageId,
            version = version,
            name = name,
            language = language,
            type = type,
            author = author,
        ),
    )
}

private fun String.hasControlChars(): Boolean = any { it < ' ' || it == '\u007F' }

enum class PronunciationPackErrorKind(val label: String) {
    MISSING_FILE("缺失"),
    UNDECODABLE("无法解码"),
    INVALID_ROW("命名错误"),
    AMBIGUOUS_NAME("名称歧义"),
}

data class PronunciationPackRejectedRow(
    val kind: PronunciationPackErrorKind,
    val sourceRowNumber: Int,
    val recordingId: String?,
    val audioPath: String?,
    val reason: String,
)

data class PronunciationPackAcceptedRecording(
    /**
     * The archive's own recording ID, or null for a simple ZIP, which carries
     * none. An internal identity is never presented as if it came from a file.
     */
    val sourceId: String?,
    val displayHeadword: String = "",
    val normalizedForm: String,
    val readingKey: String?,
    val label: String,
    val sourceOrder: Int,
    val audioPath: String,
    val contentSha256: String,
    val byteSize: Long,
    val durationMs: Long,
)

internal data class ParsedPronunciationRow(
    val dataIndex: Int,
    val sourceRowNumber: Int,
    val recordingId: String,
    val headword: String,
    val normalizedForm: String,
    val readingKey: String?,
    val label: String,
    val audioPath: String,
    val errorKind: PronunciationPackErrorKind? = null,
    val errorReason: String? = null,
)

internal data class PronunciationTableParse(
    val rows: List<ParsedPronunciationRow>,
    val fatalReason: String? = null,
)

internal data class OpenedPronunciationPack(
    val archive: StandardZipArchive,
    val manifest: PronunciationPackManifest,
    val table: PronunciationTableParse,
    val dictionary: ResourceDictionaryParse? = null,
)

internal sealed interface PronunciationPackOpenOutcome {
    data class Opened(val pack: OpenedPronunciationPack) : PronunciationPackOpenOutcome
    data class Rejected(val reason: String) : PronunciationPackOpenOutcome
}

internal fun openStandardPronunciationPack(
    source: ZipByteSource,
    limits: StandardPronunciationZipLimits,
): PronunciationPackOpenOutcome {
    val archive = when (val opened = StandardZipArchive.open(source, limits)) {
        is StandardZipOpenResult.Rejected -> return PronunciationPackOpenOutcome.Rejected(opened.reason)
        is StandardZipOpenResult.Opened -> opened.archive
    }
    return openStandardPronunciationPackFromArchive(archive, limits)
}

/** Reads a standard pack from an archive that is already open. */
internal fun openStandardPronunciationPackFromArchive(
    archive: StandardZipArchive,
    limits: StandardPronunciationZipLimits,
): PronunciationPackOpenOutcome {
    fun reject(reason: String): PronunciationPackOpenOutcome {
        archive.close()
        return PronunciationPackOpenOutcome.Rejected(reason)
    }
    if (PACK_MANIFEST_PATH !in archive.entries) {
        return reject("资源包缺少 manifest.json")
    }
    val manifestText = try {
        val bytes = archive.readEntryBytes(
            PACK_MANIFEST_PATH,
            limits.maxManifestBytes.toLong(),
            "manifest.json",
        )
        decodeStrictUtf8(bytes)
    } catch (exception: ZipFormatException) {
        return reject(exception.message ?: "无法读取 manifest.json")
    } catch (_: ArchiveEntryMissingException) {
        return reject("资源包缺少 manifest.json")
    } catch (_: CharacterCodingException) {
        return reject("manifest.json 不是有效的 UTF-8 文本")
    }
    val manifest = when (val parsed = parseStandardManifest(manifestText)) {
        is ManifestParseResult.Rejected -> return reject(parsed.reason)
        is ManifestParseResult.Valid -> parsed.manifest
    }
    // Ticket 13: `dictionary` editions carry only the text table; `combined`
    // editions carry both and each component is selected independently.
    var dictionary: ResourceDictionaryParse? = null
    if (manifest.hasDictionaryComponent) {
        if (PACK_DICTIONARY_PATH !in archive.entries) {
            return reject("资源包缺少 dictionary.csv")
        }
        val dictionaryBytes = try {
            archive.readEntryBytes(
                PACK_DICTIONARY_PATH,
                limits.maxDictionaryBytes.toLong(),
                PACK_DICTIONARY_PATH,
            )
        } catch (exception: ZipFormatException) {
            return reject(exception.message ?: "无法读取 dictionary.csv")
        } catch (_: ArchiveEntryMissingException) {
            return reject("资源包缺少 dictionary.csv")
        }
        val parsedDictionary = parseResourceDictionaryTable(dictionaryBytes, manifest)
        parsedDictionary.fatalReason?.let { return reject(it) }
        dictionary = parsedDictionary
    }
    if (!manifest.hasAudioComponent) {
        return PronunciationPackOpenOutcome.Opened(
            OpenedPronunciationPack(
                archive = archive,
                manifest = manifest,
                table = PronunciationTableParse(emptyList()),
                dictionary = dictionary,
            ),
        )
    }
    if (PACK_TABLE_PATH !in archive.entries) {
        return reject("资源包缺少 pronunciation.csv")
    }
    val tableBytes = try {
        archive.readEntryBytes(PACK_TABLE_PATH, limits.maxTableBytes.toLong(), "pronunciation.csv")
    } catch (exception: ZipFormatException) {
        return reject(exception.message ?: "无法读取 pronunciation.csv")
    } catch (_: ArchiveEntryMissingException) {
        return reject("资源包缺少 pronunciation.csv")
    }
    val table = parsePronunciationTable(tableBytes, manifest, limits)
    if (table.fatalReason != null) {
        return reject(table.fatalReason)
    }
    return PronunciationPackOpenOutcome.Opened(
        OpenedPronunciationPack(
            archive = archive,
            manifest = manifest,
            table = table,
            dictionary = dictionary,
        ),
    )
}

/**
 * Ticket 14: one entry point for both accepted archive shapes. A `manifest.json`
 * selects the standard reader; anything else is a simple ZIP whose language the
 * learner supplies at preview. A simple archive is never read as a standard pack
 * just because a file looks like a manifest.
 */
internal sealed interface PronunciationArchiveOpenOutcome {
    data class Standard(val pack: OpenedPronunciationPack) : PronunciationArchiveOpenOutcome
    data class Simple(val pack: OpenedSimpleArchive) : PronunciationArchiveOpenOutcome

    data class NeedsLanguage(
        val fileCount: Int,
        val recognizedCount: Int,
    ) : PronunciationArchiveOpenOutcome

    data class Rejected(val reason: String) : PronunciationArchiveOpenOutcome
}

internal fun openPronunciationArchive(
    source: ZipByteSource,
    limits: StandardPronunciationZipLimits,
    simpleLanguage: SupportedLanguage?,
): PronunciationArchiveOpenOutcome {
    val archive = when (val opened = StandardZipArchive.open(source, limits)) {
        is StandardZipOpenResult.Rejected ->
            return PronunciationArchiveOpenOutcome.Rejected(opened.reason)
        is StandardZipOpenResult.Opened -> opened.archive
    }
    if (PACK_MANIFEST_PATH in archive.entries) {
        return when (val outcome = openStandardPronunciationPackFromArchive(archive, limits)) {
            is PronunciationPackOpenOutcome.Rejected ->
                PronunciationArchiveOpenOutcome.Rejected(outcome.reason)
            is PronunciationPackOpenOutcome.Opened ->
                PronunciationArchiveOpenOutcome.Standard(outcome.pack)
        }
    }
    val listing = listSimpleArchiveFiles(archive, limits)
    if (listing.reason != null) {
        archive.close()
        return PronunciationArchiveOpenOutcome.Rejected(listing.reason)
    }
    val recognized = listing.files.count { it.name is SimpleRecordingName.Parsed }
    if (simpleLanguage == null) {
        archive.close()
        return PronunciationArchiveOpenOutcome.NeedsLanguage(
            fileCount = listing.files.size,
            recognizedCount = recognized,
        )
    }
    return PronunciationArchiveOpenOutcome.Simple(
        OpenedSimpleArchive(
            archive = archive,
            language = simpleLanguage,
            files = listing.files,
        ),
    )
}

internal fun parsePronunciationTable(
    bytes: ByteArray,
    manifest: PronunciationPackManifest,
    limits: StandardPronunciationZipLimits,
): PronunciationTableParse {
    val text = try {
        decodeStrictUtf8(bytes)
    } catch (_: CharacterCodingException) {
        return PronunciationTableParse(emptyList(), "pronunciation.csv 不是有效的 UTF-8 文本")
    }
    val source = text.removePrefix("\uFEFF")
    if (source.isBlank()) {
        return PronunciationTableParse(emptyList(), "pronunciation.csv 为空")
    }
    val parsed = when (
        val outcome = VocabularyFileParser.parse(
            text = source,
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
        )
    ) {
        is VocabularyParseOutcome.Failure ->
            return PronunciationTableParse(emptyList(), "pronunciation.csv 解析失败：${outcome.reason}")
        is VocabularyParseOutcome.Success -> outcome.file
    }
    val header = parsed.header ?: return PronunciationTableParse(
        emptyList(),
        "pronunciation.csv 缺少表头",
    )
    val headerCells = header.map { it.trim() }
    if (headerCells.size != TABLE_COLUMNS.size || headerCells.toSet() != TABLE_COLUMNS.toSet()) {
        return PronunciationTableParse(
            emptyList(),
            "pronunciation.csv 表头必须为 ${TABLE_COLUMNS.joinToString(",")}",
        )
    }
    val columnIndex = TABLE_COLUMNS.associateWith { headerCells.indexOf(it) }
    if (parsed.dataRecords.size > limits.maxRecordingRows) {
        return PronunciationTableParse(
            emptyList(),
            "pronunciation.csv 行数过多：${parsed.dataRecords.size}（上限 ${limits.maxRecordingRows}）",
        )
    }
    if (parsed.dataRecords.isEmpty()) {
        return PronunciationTableParse(emptyList(), "pronunciation.csv 没有录音记录")
    }
    val language = manifest.supportedLanguage
    val rows = ArrayList<ParsedPronunciationRow>(parsed.dataRecords.size)
    val seenIds = HashSet<String>()
    parsed.dataRecords.forEachIndexed { dataIndex, record ->
        val cells = record.cells
        fun cell(name: String): String =
            cells.getOrNull(columnIndex.getValue(name))?.trim().orEmpty()
        val recordingId = cell("recording_id")
        if (recordingId.isNotEmpty() && !seenIds.add(recordingId)) {
            return PronunciationTableParse(
                emptyList(),
                "recording_id 重复：$recordingId（第 ${record.sourceRowNumber} 行）",
            )
        }
        val headword = cell("headword")
        val readingRaw = cell("reading")
        val readingKey = readingRaw.trim().let { trimmed ->
            if (trimmed.isEmpty()) null else Normalizer.normalize(trimmed, Normalizer.Form.NFC)
        }
        val label = cell("label")
        val audioRaw = cell("audio")
        var errorKind: PronunciationPackErrorKind? = null
        var errorReason: String? = null
        var normalizedForm = ""
        var audioPath = ""
        if (cells.size != TABLE_COLUMNS.size) {
            errorKind = PronunciationPackErrorKind.INVALID_ROW
            errorReason = "列数不符：期望 ${TABLE_COLUMNS.size} 列，实际 ${cells.size} 列"
        } else if (recordingId.isEmpty()) {
            errorKind = PronunciationPackErrorKind.INVALID_ROW
            errorReason = "缺少 recording_id"
        } else if (recordingId.length > MAX_ID_LENGTH || recordingId.hasControlChars()) {
            errorKind = PronunciationPackErrorKind.INVALID_ROW
            errorReason = "recording_id 无效"
        } else if (headword.isEmpty()) {
            errorKind = PronunciationPackErrorKind.INVALID_ROW
            errorReason = "缺少 headword"
        } else {
            normalizedForm = VocabularyHeadwordNormalizer.normalize(language, headword)
            if (normalizedForm.isBlank()) {
                errorKind = PronunciationPackErrorKind.INVALID_ROW
                errorReason = "无法规范化 headword"
            }
        }
        if (errorKind == null && label.length > MAX_LABEL_LENGTH) {
            errorKind = PronunciationPackErrorKind.INVALID_ROW
            errorReason = "label 过长"
        }
        if (errorKind == null) {
            when (
                val check = checkArchivePath(
                    audioRaw,
                    limits.maxPathLength,
                    allowDirectory = false,
                )
            ) {
                is ArchivePathCheck.Valid -> {
                    audioPath = check.path
                    if (check.path in RESERVED_ROOT_FILES) {
                        errorKind = PronunciationPackErrorKind.INVALID_ROW
                        errorReason = "音频路径与资源包文件冲突：${check.path}"
                    }
                }
                is ArchivePathCheck.Blank -> {
                    errorKind = PronunciationPackErrorKind.INVALID_ROW
                    errorReason = "缺少 audio 路径"
                }
                is ArchivePathCheck.Malformed -> {
                    errorKind = PronunciationPackErrorKind.INVALID_ROW
                    errorReason = "音频路径无效：${check.reason}"
                }
                is ArchivePathCheck.Traversal -> {
                    return PronunciationTableParse(
                        emptyList(),
                        "${check.reason}（第 ${record.sourceRowNumber} 行）",
                    )
                }
            }
        }
        rows += ParsedPronunciationRow(
            dataIndex = dataIndex,
            sourceRowNumber = record.sourceRowNumber,
            recordingId = recordingId,
            headword = headword,
            normalizedForm = normalizedForm,
            readingKey = readingKey,
            label = label,
            audioPath = audioPath,
            errorKind = errorKind,
            errorReason = errorReason,
        )
    }
    return PronunciationTableParse(rows)
}

internal fun decodeStrictUtf8(bytes: ByteArray): String {
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    return decoder.decode(ByteBuffer.wrap(bytes)).toString()
}

fun interface PronunciationAudioProbe {
    fun probe(file: File): PronunciationAudioProbeResult
}

sealed interface PronunciationAudioProbeResult {
    data class Playable(val durationMs: Long) : PronunciationAudioProbeResult
    data class Unplayable(val reason: String) : PronunciationAudioProbeResult
}

data class ExistingInstalledPack(
    val pack: PronunciationPackEntity,
    val recordings: List<PronunciationRecordingEntity>,
    val rootDir: File,
)

data class PlannedPronunciationRecording(
    val accepted: PronunciationPackAcceptedRecording,
    val recordingUuid: String,
    val relativePath: String,
    val preservedExisting: Boolean,
    val copyFromArchive: Boolean,
    /** Ticket 15: keeps its identity and link but its bytes, label or order differ. */
    val changedExisting: Boolean = false,
)

/**
 * Ticket 15: what a whole-pack replacement does to the currently installed
 * recordings. [skipped] counts the archive files the learner acknowledged
 * dropping, [lost] counts each distinct previously playable recording that ends
 * up without a compatible successor.
 */
data class PronunciationRecordingChange(
    val retained: Int = 0,
    val changed: Int = 0,
    val added: Int = 0,
    val removed: Int = 0,
    val skipped: Int = 0,
    val lost: Int = 0,
)

internal fun summarizeRecordingChange(
    existing: List<PronunciationRecordingEntity>,
    planned: List<PlannedPronunciationRecording>,
    skipped: Int,
    wasPlayable: (PronunciationRecordingEntity) -> Boolean = { true },
): PronunciationRecordingChange {
    val preserved = planned.filter { it.preservedExisting }
    val preservedUuids = preserved.map { it.recordingUuid }.toSet()
    val removedRows = existing
        .filter { it.recordingUuid !in preservedUuids }
        .distinctBy { it.recordingUuid }
    return PronunciationRecordingChange(
        retained = preserved.count { !it.changedExisting },
        changed = preserved.count { it.changedExisting },
        added = planned.size - preserved.size,
        removed = removedRows.size,
        skipped = skipped,
        lost = removedRows.count { wasPlayable(it) },
    )
}

/** Ticket 15: an installed simple collection the learner may replace explicitly. */
data class SimpleReplacementTarget(
    val packUuid: String,
    val displayName: String,
    val recordingCount: Int,
    val installedBytes: Long,
)

/**
 * Ticket 13: which components of one edition the learner asks to install.
 * Dictionary and audio are independent; both may be off only long enough to be
 * rejected as an empty selection.
 */
data class ResourceComponentSelection(
    val dictionary: Boolean,
    val audio: Boolean,
) {
    val anySelected: Boolean get() = dictionary || audio

    companion object {
        val NONE = ResourceComponentSelection(dictionary = false, audio = false)
        val DICTIONARY_ONLY = ResourceComponentSelection(dictionary = true, audio = false)
        val AUDIO_ONLY = ResourceComponentSelection(dictionary = false, audio = true)
        val BOTH = ResourceComponentSelection(dictionary = true, audio = true)
    }
}

data class PronunciationPackPreview(
    val archiveFileName: String,
    val archivePath: String,
    val archivePrivateBytes: Long,
    /** Null for a simple ZIP, which carries no manifest and no archive identity. */
    val manifest: PronunciationPackManifest?,
    val simple: SimpleArchivePreview? = null,
    val accepted: List<PronunciationPackAcceptedRecording>,
    val rejected: List<PronunciationPackRejectedRow>,
    val plannedRecordings: List<PlannedPronunciationRecording>,
    val removedRecordingUuids: List<String>,
    val existingPack: PronunciationPackEntity?,
    val existingRecordings: List<PronunciationRecordingEntity>,
    val proposedPackUuid: String,
    val generation: String?,
    val needsNewGeneration: Boolean,
    val isIdentical: Boolean,
    val installedBytes: Long,
    val existingPackBytes: Long,
    val peakBytes: Long,
    val spaceRequiredBytes: Long,
    val spaceAvailableBytes: Long?,
    val spaceBlocked: Boolean,
    val dictionary: ResourceDictionaryParse? = null,
    val dictionaryPlan: VocabularyDictionaryPlan? = null,
    val dictionaryReceipt: DictionaryPackageReceiptEntity? = null,
    val dictionaryRevision: Long = 0L,
    val dictionaryLocalChanges: Boolean = false,
    val dictionaryAppliedFromThisEdition: Boolean = false,
    val audioDefaultSelected: Boolean = true,
    /** Ticket 15: installed simple collections offered as an explicit replacement target. */
    val simpleTargets: List<SimpleReplacementTarget> = emptyList(),
    val selectedSimpleTargetUuid: String? = null,
    val recordingChange: PronunciationRecordingChange = PronunciationRecordingChange(),
) {
    val isSimpleArchive: Boolean get() = simple != null
    val language: SupportedLanguage
        get() = simple?.language ?: requireNotNull(manifest) { "Preview has no language" }.supportedLanguage
    val displayName: String get() = simple?.displayName ?: manifest!!.name
    val originLabel: String
        get() = if (simple != null) {
            "简单 ZIP · ${language.displayName} · 个人收藏"
        } else {
            "v${manifest!!.version} · ${language.displayName} · ${manifest.typeLabel}"
        }
    val hasAudioComponent: Boolean get() = manifest?.hasAudioComponent ?: true
    val hasDictionaryComponent: Boolean get() = dictionary != null
    val validCount: Int get() = accepted.size
    val rejectedCount: Int get() = rejected.size
    val dictionaryValidCount: Int get() = dictionary?.validRows?.size ?: 0
    val dictionaryRejectedCount: Int get() = dictionary?.rejected?.size ?: 0
    val dictionaryAdditions: Int get() = dictionaryPlan?.additions ?: 0
    val dictionaryUpdated: Int get() = dictionaryPlan?.updated ?: 0
    val dictionaryRetained: Int get() = dictionaryPlan?.retained ?: 0
    val dictionaryUnresolved: Int
        get() = (dictionaryPlan?.unresolved ?: 0) + (dictionaryPlan?.unresolvedBindings ?: 0)
    val dictionaryHasChanges: Boolean get() = dictionaryPlan?.hasChanges == true

    /**
     * Ticket 13 preselect rule: only the missing part of a repeated release is
     * checked. Locally changed or enriched text stays unchecked until the
     * learner reviews 查看词典差异 and selects it explicitly.
     */
    val dictionaryDefaultSelected: Boolean
        get() = dictionary != null &&
            dictionaryHasChanges &&
            !dictionaryLocalChanges &&
            !dictionaryAppliedFromThisEdition

    val defaultSelection: ResourceComponentSelection
        get() = ResourceComponentSelection(
            dictionary = dictionaryDefaultSelected,
            audio = hasAudioComponent && audioDefaultSelected,
        )

    fun requiresAcknowledgement(selection: ResourceComponentSelection): Boolean =
        selection.audio && rejected.isNotEmpty()

    val requiresAcknowledgement: Boolean get() = requiresAcknowledgement(defaultSelection)

    /**
     * Ticket 15: replacing an installed audio pack swaps its whole generation, so
     * it needs its own confirmation even when every skip is already acknowledged.
     * A repeat of the identical inventory replaces nothing and needs none.
     */
    fun requiresWholePackConfirmation(selection: ResourceComponentSelection): Boolean =
        selection.audio && existingPack != null && needsNewGeneration

    val requiresWholePackConfirmation: Boolean
        get() = requiresWholePackConfirmation(defaultSelection)

    fun canInstall(selection: ResourceComponentSelection): Boolean {
        if (!selection.anySelected) return false
        if (selection.audio && spaceBlocked) return false
        if (selection.dictionary && dictionaryValidCount == 0) return false
        if (selection.audio && accepted.isEmpty()) return false
        return true
    }

    val canInstall: Boolean get() = canInstall(defaultSelection)

    fun canConfirm(
        selection: ResourceComponentSelection,
        acknowledged: Boolean,
        replaceConfirmed: Boolean,
    ): Boolean {
        if (!canInstall(selection)) return false
        if (requiresAcknowledgement(selection) && !acknowledged) return false
        if (requiresWholePackConfirmation(selection) && !replaceConfirmed) return false
        return true
    }

    fun canConfirm(selection: ResourceComponentSelection, acknowledged: Boolean): Boolean =
        canConfirm(selection, acknowledged, replaceConfirmed = !requiresWholePackConfirmation(selection))

    fun canConfirm(acknowledged: Boolean): Boolean = canConfirm(defaultSelection, acknowledged)

    /** Why confirmation is unavailable for [selection], or null when it is. */
    fun selectionBlocker(selection: ResourceComponentSelection): String? = when {
        !selection.anySelected -> "请至少选择词典或录音中的一项"
        selection.dictionary && dictionaryValidCount == 0 -> "所选资源包没有可用的词典词条"
        selection.audio && accepted.isEmpty() -> "所选资源包没有可用的录音文件"
        selection.audio && spaceBlocked -> "存储空间不足，无法安装所选录音"
        else -> null
    }

    val statusLabel: String
        get() = when {
            isIdentical -> "内容一致，无需更改"
            simple != null -> "新安装 · 简单 ZIP"
            existingPack != null -> "更新已有发音包"
            dictionaryAppliedFromThisEdition -> "更新已安装资源"
            else -> "新安装"
        }

    val additions: Int get() = plannedRecordings.count { !it.preservedExisting }
    val retained: Int get() = plannedRecordings.count { it.preservedExisting }
    val removals: Int get() = removedRecordingUuids.size

    /** Ticket 15: kept unchanged, kept but rewritten, and the distinct loss count. */
    val retainedUnchanged: Int get() = recordingChange.retained
    val changedRecordings: Int get() = recordingChange.changed
    val skippedRecordings: Int get() = recordingChange.skipped
    val lostRecordings: Int get() = recordingChange.lost

    fun rejectionSummary(): String = PronunciationPackErrorKind.entries
        .mapNotNull { kind ->
            val count = rejected.count { it.kind == kind }
            if (count == 0) null else "${kind.label} $count 个"
        }
        .joinToString(" · ")
}

sealed interface PronunciationPackInspectionOutcome {
    data class Preview(val preview: PronunciationPackPreview) : PronunciationPackInspectionOutcome
    data class Rejected(
        val reason: String,
        val details: List<String> = emptyList(),
    ) : PronunciationPackInspectionOutcome

    /**
     * Ticket 14: a simple ZIP was recognised and waits for the language chosen
     * during preview. Nothing has been probed or written yet.
     */
    data class NeedsLanguage(
        val archiveFileName: String,
        val fileCount: Int,
        val recognizedCount: Int,
    ) : PronunciationPackInspectionOutcome
}

data class PronunciationPackAppliedSummary(
    val language: String,
    val packageId: String?,
    val version: String?,
    val displayName: String,
    val packUuid: String? = null,
    val generation: String? = null,
    val recordingCount: Int = 0,
    val installedBytes: Long = 0L,
    val removedRecordings: Int = 0,
    /** Ticket 15: previously playable recordings this replacement did not keep. */
    val lostRecordings: Int = 0,
    val rejectedCount: Int = 0,
    val noChange: Boolean = false,
    val audioApplied: Boolean = false,
    val isSimpleArchive: Boolean = false,
    val dictionaryApplied: Boolean = false,
    val dictionaryAdditions: Int = 0,
    val dictionaryUpdated: Int = 0,
    val dictionaryRetained: Int = 0,
    val dictionaryUnresolved: Int = 0,
    val dictionaryRejectedCount: Int = 0,
    val appliedDictionaryRevision: Long? = null,
)

sealed interface PronunciationPackInstallOutcome {
    data class Applied(val summary: PronunciationPackAppliedSummary) : PronunciationPackInstallOutcome
    data class Stale(val reason: String) : PronunciationPackInstallOutcome
    data class Failed(val reason: String) : PronunciationPackInstallOutcome
}

internal class StandardPronunciationPackInspector(
    private val probe: PronunciationAudioProbe,
    private val limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
) {
    fun inspect(
        opened: OpenedPronunciationPack,
        archiveFileName: String,
        archivePath: String,
        archivePrivateBytes: Long,
        workDir: File,
        existing: ExistingInstalledPack?,
        availableBytes: Long?,
        generateUuid: () -> String = { UUID.randomUUID().toString() },
        dictionary: ResourceDictionaryParse? = opened.dictionary,
        dictionaryPlan: VocabularyDictionaryPlan? = null,
        dictionaryReceipt: DictionaryPackageReceiptEntity? = null,
        dictionaryRevision: Long = 0L,
    ): PronunciationPackInspectionOutcome {
        val manifest = opened.manifest
        val language = manifest.supportedLanguage
        workDir.mkdirs()
        val rejected = ArrayList<PronunciationPackRejectedRow>()
        val accepted = ArrayList<PronunciationPackAcceptedRecording>()
        for (row in opened.table.rows) {
            if (row.errorKind != null) {
                rejected += PronunciationPackRejectedRow(
                    kind = row.errorKind,
                    sourceRowNumber = row.sourceRowNumber,
                    recordingId = row.recordingId.takeIf { it.isNotBlank() },
                    audioPath = row.audioPath.takeIf { it.isNotBlank() },
                    reason = row.errorReason ?: "无效记录",
                )
                continue
            }
            val entry = opened.archive.entries[row.audioPath]
            if (entry == null) {
                rejected += PronunciationPackRejectedRow(
                    kind = PronunciationPackErrorKind.MISSING_FILE,
                    sourceRowNumber = row.sourceRowNumber,
                    recordingId = row.recordingId,
                    audioPath = row.audioPath,
                    reason = "音频文件不存在：${row.audioPath}",
                )
                continue
            }
            if (entry.uncompressedSize > limits.maxSingleAudioBytes) {
                rejected += PronunciationPackRejectedRow(
                    kind = PronunciationPackErrorKind.UNDECODABLE,
                    sourceRowNumber = row.sourceRowNumber,
                    recordingId = row.recordingId,
                    audioPath = row.audioPath,
                    reason = "音频文件超过单个文件大小上限",
                )
                continue
            }
            val temp = File(workDir, "probe-${generateUuid()}.bin")
            val digest = try {
                opened.archive.copyEntryTo(row.audioPath, temp, limits.maxSingleAudioBytes)
            } catch (exception: ZipFormatException) {
                temp.delete()
                return PronunciationPackInspectionOutcome.Rejected(
                    "压缩包条目损坏：${exception.message ?: row.audioPath}",
                )
            } catch (_: ArchiveEntryMissingException) {
                temp.delete()
                rejected += PronunciationPackRejectedRow(
                    kind = PronunciationPackErrorKind.MISSING_FILE,
                    sourceRowNumber = row.sourceRowNumber,
                    recordingId = row.recordingId,
                    audioPath = row.audioPath,
                    reason = "音频文件不存在：${row.audioPath}",
                )
                continue
            }
            val probeResult = try {
                probe.probe(temp)
            } catch (exception: RuntimeException) {
                PronunciationAudioProbeResult.Unplayable(
                    exception.message?.takeIf { it.isNotBlank() } ?: "无法解码音频",
                )
            }
            val byteSize = temp.length()
            temp.delete()
            when (probeResult) {
                is PronunciationAudioProbeResult.Unplayable -> {
                    rejected += PronunciationPackRejectedRow(
                        kind = PronunciationPackErrorKind.UNDECODABLE,
                        sourceRowNumber = row.sourceRowNumber,
                        recordingId = row.recordingId,
                        audioPath = row.audioPath,
                        reason = probeResult.reason,
                    )
                }
                is PronunciationAudioProbeResult.Playable -> {
                    if (probeResult.durationMs <= 0L) {
                        rejected += PronunciationPackRejectedRow(
                            kind = PronunciationPackErrorKind.UNDECODABLE,
                            sourceRowNumber = row.sourceRowNumber,
                            recordingId = row.recordingId,
                            audioPath = row.audioPath,
                            reason = "无法读取音频时长",
                        )
                    } else {
                        accepted += PronunciationPackAcceptedRecording(
                            sourceId = row.recordingId,
                            displayHeadword = row.headword,
                            normalizedForm = row.normalizedForm,
                            readingKey = row.readingKey,
                            label = row.label,
                            sourceOrder = row.dataIndex,
                            audioPath = row.audioPath,
                            contentSha256 = digest.sha256,
                            byteSize = byteSize,
                            durationMs = probeResult.durationMs,
                        )
                    }
                }
            }
        }
        val dictionaryValidCount = dictionary?.validRows?.size ?: 0
        if (!manifest.hasAudioComponent) {
            if (dictionaryValidCount == 0) {
                return PronunciationPackInspectionOutcome.Rejected(
                    reason = "没有可用的词典词条",
                    details = dictionary?.rejected.orEmpty().map { "第 ${it.sourceRowNumber} 行：${it.reason}" },
                )
            }
        } else if (accepted.isEmpty()) {
            // A pronunciation-only edition needs playable audio. A combined
            // edition may still install its valid definitions alone.
            if (manifest.type == PACK_TYPE_PRONUNCIATION || dictionaryValidCount == 0) {
                return PronunciationPackInspectionOutcome.Rejected(
                    reason = "没有可用的录音文件",
                    details = rejected.map { "第 ${it.sourceRowNumber} 行：${it.reason}" },
                )
            }
        }
        val existingPack = if (manifest.hasAudioComponent) existing?.pack else null
        val existingRows = if (manifest.hasAudioComponent) existing?.recordings.orEmpty() else emptyList()
        val existingBySourceId = existingRows
            .filter { it.sourceId != null }
            .associateBy { it.sourceId!! }
        fun compatibleOld(row: PronunciationPackAcceptedRecording): PronunciationRecordingEntity? {
            val sourceId = row.sourceId ?: return null
            val old = existingBySourceId[sourceId] ?: return null
            if (existingPack == null || old.packUuid != existingPack.packUuid) return null
            if (old.normalizedForm != row.normalizedForm) return null
            if (old.readingKey != row.readingKey) return null
            return old
        }
        val preservedUuids = accepted.mapNotNull { compatibleOld(it)?.recordingUuid }.toSet()
        val removed = existingRows.filter { it.recordingUuid !in preservedUuids }
        val anyFileChanged = accepted.any { row ->
            val old = compatibleOld(row)
            old == null ||
                existingPack?.generation == null ||
                old.contentSha256 != row.contentSha256 ||
                old.byteSize != row.byteSize ||
                old.relativePath == null ||
                !isReadableFile(existing!!.rootDir, old.relativePath)
        }
        val needsNewGeneration = manifest.hasAudioComponent && (
            existing == null ||
                existingPack?.generation == null ||
                removed.isNotEmpty() ||
                anyFileChanged
            )
        val generation = if (needsNewGeneration) {
            generateUuid()
        } else {
            existingPack?.generation
        }
        val planned = accepted.map { row ->
            val old = compatibleOld(row)
            val recordingUuid = old?.recordingUuid ?: generateUuid()
            val relativePath = if (needsNewGeneration) {
                buildPackRelativePath(language.tag, generation!!, recordingUuid, row.audioPath)
            } else {
                old!!.relativePath!!
            }
            PlannedPronunciationRecording(
                accepted = row,
                recordingUuid = recordingUuid,
                relativePath = relativePath,
                preservedExisting = old != null,
                copyFromArchive = needsNewGeneration,
                changedExisting = old != null && (
                    old.contentSha256 != row.contentSha256 ||
                        old.byteSize != row.byteSize ||
                        old.label != row.label ||
                        old.durationMs != row.durationMs
                    ),
            )
        }
        val existingPackBytes = existingRows.sumOf { it.byteSize }
        val installedBytes = accepted.sumOf { it.byteSize }
        val stagedBytes = if (needsNewGeneration) installedBytes else 0L
        val peakBytes = existingPackBytes + stagedBytes + archivePrivateBytes.coerceAtLeast(0L)
        val spaceBlocked = availableBytes != null && availableBytes < stagedBytes
        val audioIdentical = !manifest.hasAudioComponent || (
            existingPack != null &&
                !needsNewGeneration &&
                removed.isEmpty() &&
                existingPack.version == manifest.version &&
                existingPack.displayName == manifest.name &&
                existingRows.size == accepted.size &&
                accepted.all { row ->
                    val old = compatibleOld(row)
                    old != null &&
                        old.label == row.label &&
                        old.sourceOrder == row.sourceOrder &&
                        old.contentSha256 == row.contentSha256 &&
                        old.byteSize == row.byteSize &&
                        old.durationMs == row.durationMs
                }
            )
        val dictionaryAppliedFromThisEdition = dictionaryReceipt != null &&
            dictionaryReceipt.version == manifest.version &&
            dictionaryReceipt.appliedRevision == dictionaryRevision
        val dictionaryLocalChanges = dictionaryPlan != null &&
            dictionaryRevision > 0L &&
            (dictionaryReceipt == null || dictionaryReceipt.appliedRevision != dictionaryRevision)
        val dictionaryIdentical = !manifest.hasDictionaryComponent ||
            !(dictionaryPlan?.hasChanges ?: false) || dictionaryAppliedFromThisEdition
        val isIdentical = audioIdentical && dictionaryIdentical
        val audioDefaultSelected = manifest.hasAudioComponent && (
            manifest.type == PACK_TYPE_PRONUNCIATION || !audioIdentical
            )
        val recordingChange = summarizeRecordingChange(
            existing = existingRows,
            planned = planned,
            skipped = rejected.size,
            wasPlayable = { row ->
                val path = row.relativePath
                path != null && existing != null && isReadableFile(existing.rootDir, path)
            },
        )
        val preview = PronunciationPackPreview(
            archiveFileName = archiveFileName,
            archivePath = archivePath,
            archivePrivateBytes = archivePrivateBytes,
            manifest = manifest,
            accepted = accepted,
            rejected = rejected,
            plannedRecordings = planned,
            removedRecordingUuids = removed.map { it.recordingUuid },
            existingPack = existingPack,
            existingRecordings = existingRows,
            proposedPackUuid = existingPack?.packUuid ?: generateUuid(),
            generation = generation,
            needsNewGeneration = needsNewGeneration,
            isIdentical = isIdentical,
            installedBytes = installedBytes,
            existingPackBytes = existingPackBytes,
            peakBytes = peakBytes,
            spaceRequiredBytes = stagedBytes,
            spaceAvailableBytes = availableBytes,
            spaceBlocked = spaceBlocked,
            dictionary = dictionary,
            dictionaryPlan = dictionaryPlan,
            dictionaryReceipt = dictionaryReceipt,
            dictionaryRevision = dictionaryRevision,
            dictionaryLocalChanges = dictionaryLocalChanges,
            dictionaryAppliedFromThisEdition = dictionaryAppliedFromThisEdition,
            audioDefaultSelected = audioDefaultSelected,
            recordingChange = recordingChange,
        )
        return PronunciationPackInspectionOutcome.Preview(preview)
    }
}

internal fun isReadableFile(rootDir: File, relativePath: String): Boolean {
    val file = File(rootDir, relativePath)
    return file.isFile && file.canRead()
}

internal fun buildPackRelativePath(
    language: String,
    generation: String,
    recordingUuid: String,
    archiveAudioPath: String,
): String {
    val fileName = archiveAudioPath.substringAfterLast('/')
    val extension = fileName.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase()
        .takeIf { it.isNotEmpty() && EXTENSION_PATTERN.matches(it) }
        ?: "audio"
    return "packs/$language/$generation/$recordingUuid.$extension"
}
