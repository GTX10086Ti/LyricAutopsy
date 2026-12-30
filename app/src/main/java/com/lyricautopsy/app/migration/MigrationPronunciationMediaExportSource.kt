package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import javax.inject.Inject

/** Options controlling whether pronunciation media bytes travel in a backup. */
data class MigrationPronunciationExportOptions(
    /** Shared personal files are included once by default; uncheck to omit bytes. */
    val includePersonalMediaBytes: Boolean = true,
    /** Large installed packs are opt-in; their metadata and links still travel. */
    val includePackMediaBytes: Boolean = false,
)

/** Advisory size breakdown shown before the backup is written. */
data class MigrationPronunciationMediaEstimate(
    val personalFileCount: Int,
    val personalBytes: Long,
    val packFileCount: Int,
    val packBytes: Long,
    val packCount: Int,
) {
    fun describe(): String = buildString {
        append("个人发音文件 ")
        append(if (personalFileCount > 0) "$personalFileCount 个（约 ${human(personalBytes)}）" else "0 个")
        append("；发音包 ")
        append(if (packCount > 0) "$packCount 个" else "0 个")
        if (packFileCount > 0) append("（含 $packFileCount 条音频，约 ${human(packBytes)}）")
        append("。")
    }

    private fun human(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

/** Read-only snapshot of the portable pronunciation sections plus media to copy. */
data class MigrationPronunciationMediaCollection(
    val packs: List<ExportedPronunciationPack> = emptyList(),
    val recordings: List<ExportedPronunciationRecording> = emptyList(),
    val links: List<ExportedPronunciationLink> = emptyList(),
    val audioEntries: List<ExportedAudioFile> = emptyList(),
    val includedAudio: List<IncludedAudio> = emptyList(),
    val estimate: MigrationPronunciationMediaEstimate = MigrationPronunciationMediaEstimate(0, 0L, 0, 0L, 0),
)

/** Read-only seam for Ticket 28's three optional v4 pronunciation sections. */
interface MigrationPronunciationMediaExportSource {
    suspend fun snapshot(
        options: MigrationPronunciationExportOptions = MigrationPronunciationExportOptions(),
        isCancelled: () -> Boolean = { false },
    ): MigrationPronunciationMediaCollection
}

object EmptyMigrationPronunciationMediaExportSource : MigrationPronunciationMediaExportSource {
    override suspend fun snapshot(
        options: MigrationPronunciationExportOptions,
        isCancelled: () -> Boolean,
    ): MigrationPronunciationMediaCollection = MigrationPronunciationMediaCollection()
}

/**
 * Exports every shared personal recording exactly once (primary key is
 * `recordingUuid`, so a file shared by several owners still yields one row and
 * one archive entry), plus portable pack metadata, links and preferences.
 *
 * Bundled assets are never read: only managed files referenced by
 * `pronunciation_recordings.relativePath` under the private pronunciation root
 * are candidates. A missing or mismatched managed file is exported as metadata
 * without bytes so the backup never claims a file it cannot deliver.
 */
class RoomMigrationPronunciationMediaExportSource @Inject constructor(
    private val database: LyricAutopsyDatabase,
    private val environment: PronunciationPackEnvironment,
) : MigrationPronunciationMediaExportSource {
    private val dao get() = database.pronunciationPackDao()

    override suspend fun snapshot(
        options: MigrationPronunciationExportOptions,
        isCancelled: () -> Boolean,
    ): MigrationPronunciationMediaCollection {
        fun checkCancelled() {
            if (isCancelled()) throw MigrationExportCancelled()
        }
        checkCancelled()
        val packs = dao.allPacksForExport().sortedWith(compareBy({ it.language }, { it.packUuid }))
            .map { pack ->
                ExportedPronunciationPack(
                    packUuid = pack.packUuid,
                    language = pack.language,
                    packageId = pack.packageId,
                    version = pack.version,
                    displayName = pack.displayName,
                    enabled = pack.enabled,
                    priority = pack.priority,
                )
            }
        checkCancelled()
        val rawRecordings = dao.allRecordingsForExport()
        val links = dao.allLinksForExport().map { row ->
            if (row.lexemeId != null && row.lexemeExternalUuid.isNullOrBlank()) {
                throw IllegalStateException("发音关联引用的词条缺少 externalUuid，无法安全导出")
            }
            ExportedPronunciationLink(
                lexemeExternalUuid = row.lexemeExternalUuid?.takeIf { it.isNotBlank() },
                dictionarySource = if (row.lexemeId == null) row.dictionarySource else null,
                language = row.language,
                normalizedForm = row.normalizedForm,
                displayForm = row.displayForm,
                recordingUuid = row.recordingUuid,
                kind = row.kind,
                customLabel = row.customLabel,
                sortOrder = row.sortOrder,
                preferred = row.preferred,
            )
        }
        checkCancelled()
        val root = environment.pronunciationRoot()
        val recordings = mutableListOf<ExportedPronunciationRecording>()
        val audioEntries = mutableListOf<ExportedAudioFile>()
        val includedAudio = mutableListOf<IncludedAudio>()
        var personalBytes = 0L
        var packBytes = 0L
        var personalFiles = 0
        var packFiles = 0

        for (recording in rawRecordings.sortedBy { it.recordingUuid }) {
            checkCancelled()
            val wantsBytes = if (recording.packUuid == null) {
                options.includePersonalMediaBytes
            } else {
                options.includePackMediaBytes
            }
            val file = if (wantsBytes) {
                audioFileFor(root, recording.relativePath, recording.contentSha256, recording.byteSize)
            } else {
                null
            }
            val include = file != null
            if (file != null) {
                val ext = file.name.substringAfterLast('.', "").lowercase()
                    .takeIf { it in AUDIO_EXTENSIONS && it.isNotBlank() } ?: "bin"
                val entryName = MigrationPronunciationMedia.entryName(recording.recordingUuid, ext)
                val locator = "file://" + file.absolutePath
                val entry = ExportedAudioFile(
                    trackUuid = recording.recordingUuid,
                    sourceKind = MigrationPronunciationMedia.SOURCE_KIND,
                    sourceLocator = ExportedLocator(
                        value = "pronunciation://${recording.recordingUuid}",
                        locatorKind = MigrationTrackExport.REMOTE_URI_KIND,
                        portable = false,
                        relinkRequired = true,
                        note = "发音媒体字节以归档条目 $entryName 为准",
                    ),
                    originalFileName = file.name,
                    entryName = entryName,
                    byteSize = file.length(),
                    sha256 = recording.contentSha256,
                    status = MigrationAudioExport.INCLUDED,
                    reason = null,
                )
                audioEntries += entry
                includedAudio += IncludedAudio(
                    trackUuid = recording.recordingUuid,
                    locator = locator,
                    entryName = entryName,
                    sha256 = recording.contentSha256,
                    byteSize = file.length(),
                )
                if (recording.packUuid == null) {
                    personalFiles++
                    personalBytes += file.length()
                } else {
                    packFiles++
                    packBytes += file.length()
                }
            }
            recordings += ExportedPronunciationRecording(
                recordingUuid = recording.recordingUuid,
                packUuid = recording.packUuid,
                sourceId = recording.sourceId,
                normalizedForm = recording.normalizedForm,
                readingKey = recording.readingKey,
                label = recording.label,
                sourceOrder = recording.sourceOrder,
                contentSha256 = recording.contentSha256,
                byteSize = recording.byteSize,
                durationMs = recording.durationMs,
                mediaIncluded = include,
            )
        }
        checkCancelled()
        MigrationPronunciationPacks.rejectionReason(packs)
            ?.let { throw IllegalStateException(it) }
        MigrationPronunciationRecordings.rejectionReason(
            recordings,
            allowedPackUuids = packs.map { it.packUuid }.toSet(),
        )?.let { throw IllegalStateException(it) }
        MigrationPronunciationLinks.rejectionReason(
            links,
            allowedRecordingUuids = recordings.map { it.recordingUuid }.toSet(),
            allowedLexemeUuids = null,
        )?.let { throw IllegalStateException(it) }
        MigrationAudioExport.rejectionReason(audioEntries)
            ?.let { throw IllegalStateException(it) }
        return MigrationPronunciationMediaCollection(
            packs = packs,
            recordings = recordings,
            links = links,
            audioEntries = audioEntries,
            includedAudio = includedAudio.sortedWith(compareBy({ it.trackUuid }, { it.entryName })),
            estimate = MigrationPronunciationMediaEstimate(
                personalFileCount = personalFiles,
                personalBytes = personalBytes,
                packFileCount = packFiles,
                packBytes = packBytes,
                packCount = packs.size,
            ),
        )
    }

    /** Never follows a path outside the private pronunciation root. */
    private fun audioFileFor(
        root: File,
        relativePath: String?,
        expectedSha256: String,
        expectedByteSize: Long,
    ): File? {
        if (relativePath.isNullOrBlank() || relativePath.startsWith("/") || relativePath.contains("..")) {
            return null
        }
        val file = File(root, relativePath)
        if (!file.isFile || file.length() <= 0L || file.length() != expectedByteSize) return null
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return if (digest.digest().joinToString("") { "%02x".format(it) } == expectedSha256) {
            file
        } else {
            null
        }
    }

    private companion object {
        val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "m4a", "m4b", "mp4", "aac", "ogg", "oga", "opus", "wav",
            "wma", "ape", "aiff", "aif", "alac", "amr", "3gp",
        )
    }
}
