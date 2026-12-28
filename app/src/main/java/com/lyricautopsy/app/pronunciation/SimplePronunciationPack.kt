package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import java.io.File
import java.text.Normalizer
import java.util.UUID

/**
 * Ticket 14: a simple ZIP carries named recordings instead of a manifest.
 *
 * `<headword>【<reading>】@<label>.mp3` supplies the matching keys only. The name
 * is never an authoritative package or recording ID, and an absent reading stays
 * absent so a later resolver can confirm it instead of inheriting a voice from
 * the spelling.
 */
private const val MAX_SIMPLE_NAME_LENGTH = 200
private val SIMPLE_EXTENSION = Regex("[A-Za-z0-9]{1,8}")

sealed interface SimpleRecordingName {
    data class Parsed(
        val headword: String,
        val readingKey: String?,
        val label: String,
    ) : SimpleRecordingName

    data class Ambiguous(val reason: String) : SimpleRecordingName

    data class Malformed(val reason: String) : SimpleRecordingName
}

/**
 * Splits one archive entry name into headword, optional reading and optional
 * label. Only the file name takes part; an extension is removed when it is a
 * short alphanumeric suffix and never establishes playability.
 */
internal fun parseSimpleRecordingName(rawFileName: String): SimpleRecordingName {
    val fileName = rawFileName.substringAfterLast('/').trim()
    if (fileName.isEmpty()) return SimpleRecordingName.Malformed("文件名为空")
    val stem = stripSimpleExtension(fileName)
    if (stem.isEmpty()) return SimpleRecordingName.Malformed("文件名为空")
    if (stem.length > MAX_SIMPLE_NAME_LENGTH) {
        return SimpleRecordingName.Malformed("文件名过长（上限 $MAX_SIMPLE_NAME_LENGTH 字符）")
    }
    if (stem.any { it < ' ' || it == '\u007F' }) {
        return SimpleRecordingName.Malformed("文件名包含控制字符")
    }
    val atCount = stem.count { it == '@' }
    if (atCount > 1) {
        return SimpleRecordingName.Ambiguous("文件名包含多个 @，无法区分标签")
    }
    val namePart: String
    val label: String
    if (atCount == 1) {
        namePart = stem.substringBefore('@').trim()
        label = stem.substringAfter('@').trim()
        if (label.isEmpty()) return SimpleRecordingName.Malformed("标签为空")
        if (label.length > MAX_SIMPLE_NAME_LENGTH) {
            return SimpleRecordingName.Malformed("标签过长")
        }
    } else {
        namePart = stem.trim()
        label = ""
    }
    if (namePart.isEmpty()) return SimpleRecordingName.Malformed("缺少词条")
    val openCount = namePart.count { it == '【' }
    val closeCount = namePart.count { it == '】' }
    if (openCount != closeCount) return SimpleRecordingName.Malformed("读音括号不完整")
    if (openCount > 1) {
        return SimpleRecordingName.Ambiguous("词条包含多段读音，无法确定读音")
    }
    if (openCount == 0) {
        return SimpleRecordingName.Parsed(headword = namePart, readingKey = null, label = label)
    }
    if (!namePart.endsWith('】')) {
        return SimpleRecordingName.Malformed("读音括号后还有文字")
    }
    val open = namePart.indexOf('【')
    if (open < 0) return SimpleRecordingName.Malformed("读音括号顺序错误")
    val headword = namePart.substring(0, open).trim()
    val reading = namePart.substring(open + 1, namePart.length - 1).trim()
    if (headword.isEmpty()) return SimpleRecordingName.Malformed("缺少词条")
    if (reading.isEmpty()) return SimpleRecordingName.Malformed("读音为空")
    return SimpleRecordingName.Parsed(
        headword = headword,
        readingKey = Normalizer.normalize(reading, Normalizer.Form.NFC),
        label = label,
    )
}

private fun stripSimpleExtension(fileName: String): String {
    val dot = fileName.lastIndexOf('.')
    if (dot < 0) return fileName
    if (dot == 0) return ""
    val extension = fileName.substring(dot + 1)
    return if (SIMPLE_EXTENSION.matches(extension)) fileName.substring(0, dot) else fileName
}

/**
 * One accepted simple recording identified by what it actually contains. A
 * reused file name alone never identifies a recording.
 */
data class SimpleRecordingIdentity(
    val contentSha256: String,
    val normalizedForm: String,
    val readingKey: String?,
    val label: String,
)

/** Sorted, multiplicity-preserving inventory used for the repeat-import check. */
internal fun simpleInventory(identities: Iterable<SimpleRecordingIdentity>): List<String> =
    identities.map { identity ->
        listOf(
            identity.contentSha256,
            identity.normalizedForm,
            identity.readingKey.orEmpty(),
            identity.label,
        ).joinToString("\u0001")
    }.sorted()

internal fun PronunciationRecordingEntity.simpleIdentity(): SimpleRecordingIdentity =
    SimpleRecordingIdentity(
        contentSha256 = contentSha256,
        normalizedForm = normalizedForm.orEmpty(),
        readingKey = readingKey,
        label = label,
    )

internal fun PronunciationPackAcceptedRecording.simpleIdentity(): SimpleRecordingIdentity =
    SimpleRecordingIdentity(
        contentSha256 = contentSha256,
        normalizedForm = normalizedForm,
        readingKey = readingKey,
        label = label,
    )

/** One file of a simple archive with its parsed name or the reason it failed. */
internal data class SimpleArchiveFile(
    val archivePath: String,
    val name: SimpleRecordingName,
)

internal data class OpenedSimpleArchive(
    val archive: StandardZipArchive,
    val language: SupportedLanguage,
    val files: List<SimpleArchiveFile>,
)

internal data class SimpleListing(
    val files: List<SimpleArchiveFile>,
    val reason: String? = null,
)

internal fun listSimpleArchiveFiles(
    archive: StandardZipArchive,
    limits: StandardPronunciationZipLimits,
): SimpleListing {
    val files = archive.entries.keys.map { path ->
        SimpleArchiveFile(archivePath = path, name = parseSimpleRecordingName(path))
    }
    if (files.isEmpty()) return SimpleListing(files, "压缩包没有可导入的录音文件")
    if (files.size > limits.maxRecordingRows) {
        return SimpleListing(
            files,
            "压缩包文件过多：${files.size}（上限 ${limits.maxRecordingRows}）",
        )
    }
    if (files.none { it.name is SimpleRecordingName.Parsed }) {
        return SimpleListing(files, "没有按文件名可识别的录音")
    }
    return SimpleListing(files)
}

/** What the preview shows for a simple archive; none of it is an archive ID. */
data class SimpleArchivePreview(
    val language: SupportedLanguage,
    val displayName: String,
    val fileCount: Int,
    val recordingCount: Int,
    val missingReadingCount: Int,
    val voiceCount: Int,
)

/** Display-only name taken from the picked file; never used as identity. */
internal fun simpleDisplayName(archiveFileName: String): String {
    val trimmed = archiveFileName.trim()
    if (trimmed.isEmpty()) return "个人收藏"
    val stem = trimmed.removeSuffix(".ZIP").removeSuffix(".zip")
    return stem.ifBlank { "个人收藏" }
}

/**
 * Inspects accepted files of a simple archive: probe every entry with the device
 * decoder, report malformed, ambiguous and undecodable files one by one, and
 * match an already installed simple pack by its complete inventory.
 */
internal class SimplePronunciationPackInspector(
    private val probe: PronunciationAudioProbe,
    private val limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
) {
    fun inspect(
        opened: OpenedSimpleArchive,
        archiveFileName: String,
        archivePath: String,
        archivePrivateBytes: Long,
        workDir: File,
        candidates: List<ExistingInstalledPack>,
        availableBytes: Long?,
        generateUuid: () -> String = { UUID.randomUUID().toString() },
    ): PronunciationPackInspectionOutcome {
        val language = opened.language
        workDir.mkdirs()
        val rejected = ArrayList<PronunciationPackRejectedRow>()
        val parsedKeys = opened.files.mapNotNull { file ->
            (file.name as? SimpleRecordingName.Parsed)?.let { name ->
                val normalized = VocabularyHeadwordNormalizer.normalize(language, name.headword)
                Triple(normalized, name.readingKey, name.label)
            }
        }
        val duplicated = parsedKeys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val accepted = ArrayList<PronunciationPackAcceptedRecording>()
        opened.files.forEachIndexed { index, file ->
            val sourceRow = index + 1
            fun reject(kind: PronunciationPackErrorKind, reason: String) {
                rejected += PronunciationPackRejectedRow(
                    kind = kind,
                    sourceRowNumber = sourceRow,
                    recordingId = null,
                    audioPath = file.archivePath,
                    reason = reason,
                )
            }
            when (val name = file.name) {
                is SimpleRecordingName.Ambiguous -> reject(
                    PronunciationPackErrorKind.AMBIGUOUS_NAME,
                    name.reason,
                )

                is SimpleRecordingName.Malformed -> reject(
                    PronunciationPackErrorKind.INVALID_ROW,
                    name.reason,
                )

                is SimpleRecordingName.Parsed -> {
                    val normalized = VocabularyHeadwordNormalizer.normalize(
                        language,
                        name.headword,
                    )
                    if (normalized.isBlank()) {
                        reject(PronunciationPackErrorKind.INVALID_ROW, "无法规范化词条")
                        return@forEachIndexed
                    }
                    if (Triple(normalized, name.readingKey, name.label) in duplicated) {
                        reject(
                            PronunciationPackErrorKind.AMBIGUOUS_NAME,
                            "同一词条、读音和标签出现多次，无法区分这些文件",
                        )
                        return@forEachIndexed
                    }
                    val entry = opened.archive.entries[file.archivePath]
                    if (entry == null) {
                        reject(
                            PronunciationPackErrorKind.MISSING_FILE,
                            "压缩包缺少文件：${file.archivePath}",
                        )
                        return@forEachIndexed
                    }
                    if (entry.uncompressedSize > limits.maxSingleAudioBytes) {
                        reject(
                            PronunciationPackErrorKind.UNDECODABLE,
                            "音频文件超过单个文件大小上限",
                        )
                        return@forEachIndexed
                    }
                    val temp = File(workDir, "probe-${generateUuid()}.bin")
                    val digest = try {
                        opened.archive.copyEntryTo(
                            file.archivePath,
                            temp,
                            limits.maxSingleAudioBytes,
                        )
                    } catch (_: ArchiveEntryMissingException) {
                        temp.delete()
                        reject(
                            PronunciationPackErrorKind.MISSING_FILE,
                            "压缩包缺少文件：${file.archivePath}",
                        )
                        return@forEachIndexed
                    } catch (exception: ZipFormatException) {
                        temp.delete()
                        return PronunciationPackInspectionOutcome.Rejected(
                            "压缩包条目损坏：${exception.message ?: file.archivePath}",
                        )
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
                        is PronunciationAudioProbeResult.Unplayable -> reject(
                            PronunciationPackErrorKind.UNDECODABLE,
                            probeResult.reason,
                        )

                        is PronunciationAudioProbeResult.Playable -> {
                            if (probeResult.durationMs <= 0L) {
                                reject(
                                    PronunciationPackErrorKind.UNDECODABLE,
                                    "无法读取音频时长",
                                )
                            } else {
                                accepted += PronunciationPackAcceptedRecording(
                                    sourceId = null,
                                    displayHeadword = name.headword,
                                    normalizedForm = normalized,
                                    readingKey = name.readingKey,
                                    label = name.label,
                                    sourceOrder = index,
                                    audioPath = file.archivePath,
                                    contentSha256 = digest.sha256,
                                    byteSize = byteSize,
                                    durationMs = probeResult.durationMs,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (accepted.isEmpty()) {
            return PronunciationPackInspectionOutcome.Rejected(
                reason = "没有可用的录音文件",
                details = rejected.map { "${it.audioPath}：${it.reason}" },
            )
        }
        val ordered = accepted
            .sortedWith(
                compareBy(
                    { it.normalizedForm },
                    { it.readingKey.orEmpty() },
                    { it.label },
                    { it.contentSha256 },
                ),
            )
            .mapIndexed { index, row -> row.copy(sourceOrder = index) }
        val identityKeys = simpleInventory(ordered.map { it.simpleIdentity() })
        val existing = candidates.firstOrNull { candidate ->
            simpleInventory(candidate.recordings.map { it.simpleIdentity() }) == identityKeys
        }
        val existingRows = existing?.recordings.orEmpty()
        val availableByOld = existingRows
            .groupBy { it.simpleIdentity() }
            .mapValues { (_, rows) -> rows.sortedBy { it.recordingUuid }.toMutableList() }
        val preserved = ArrayList<PronunciationRecordingEntity?>(ordered.size)
        ordered.forEach { row ->
            val bucket = availableByOld[row.simpleIdentity()]
            preserved += if (bucket.isNullOrEmpty()) null else bucket.removeAt(0)
        }
        val preservedUuids = preserved.filterNotNull().map { it.recordingUuid }.toSet()
        val removed = existingRows.filter { it.recordingUuid !in preservedUuids }
        val anyFileChanged = ordered.indices.any { index ->
            val old = preserved[index]
            val row = ordered[index]
            old == null ||
                existing?.pack?.generation == null ||
                old.contentSha256 != row.contentSha256 ||
                old.byteSize != row.byteSize ||
                old.relativePath == null ||
                !isReadableFile(existing!!.rootDir, old.relativePath)
        }
        val needsNewGeneration = existing == null ||
            existing.pack.generation == null ||
            removed.isNotEmpty() ||
            anyFileChanged
        val generation = if (needsNewGeneration) generateUuid() else existing?.pack?.generation
        val planned = ordered.mapIndexed { index, row ->
            val old = preserved[index]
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
            )
        }
        val existingPackBytes = existingRows.sumOf { it.byteSize }
        val installedBytes = ordered.sumOf { it.byteSize }
        val stagedBytes = if (needsNewGeneration) installedBytes else 0L
        val spaceBlocked = availableBytes != null && availableBytes < stagedBytes
        val isIdentical = existing != null &&
            !needsNewGeneration &&
            removed.isEmpty() &&
            existingRows.size == ordered.size &&
            ordered.indices.all { index ->
                val old = preserved[index] ?: return@all false
                val row = ordered[index]
                old.label == row.label &&
                    old.sourceOrder == row.sourceOrder &&
                    old.contentSha256 == row.contentSha256 &&
                    old.byteSize == row.byteSize &&
                    old.durationMs == row.durationMs
            }
        val preview = PronunciationPackPreview(
            archiveFileName = archiveFileName,
            archivePath = archivePath,
            archivePrivateBytes = archivePrivateBytes,
            manifest = null,
            simple = SimpleArchivePreview(
                language = language,
                displayName = simpleDisplayName(archiveFileName),
                fileCount = opened.files.size,
                recordingCount = ordered.size,
                missingReadingCount = ordered.count { it.readingKey == null },
                voiceCount = ordered.map { it.normalizedForm to it.readingKey }.distinct().size,
            ),
            accepted = ordered,
            rejected = rejected,
            plannedRecordings = planned,
            removedRecordingUuids = removed.map { it.recordingUuid },
            existingPack = existing?.pack,
            existingRecordings = existingRows,
            proposedPackUuid = existing?.pack?.packUuid ?: generateUuid(),
            generation = generation,
            needsNewGeneration = needsNewGeneration,
            isIdentical = isIdentical,
            installedBytes = installedBytes,
            existingPackBytes = existingPackBytes,
            peakBytes = existingPackBytes + stagedBytes + archivePrivateBytes.coerceAtLeast(0L),
            spaceRequiredBytes = stagedBytes,
            spaceAvailableBytes = availableBytes,
            spaceBlocked = spaceBlocked,
        )
        return PronunciationPackInspectionOutcome.Preview(preview)
    }
}
