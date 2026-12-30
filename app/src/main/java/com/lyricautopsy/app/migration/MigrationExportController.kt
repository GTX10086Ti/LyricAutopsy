package com.lyricautopsy.app.migration

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BUFFER_SIZE = 64 * 1024

/**
 * T16.9's local migration export service.
 *
 * Every export is a three-phase pipeline:
 * 1. assemble the package in memory — [MigrationPackageAssembler] has already
 *    made it self-consistent, and the Manifest counts are shown as the preview;
 * 2. write it to an app-private temp file, with audio copied through the
 *    streaming ZIP writer and the finished bytes re-verified by T16.8's
 *    verifier;
 * 3. only then open the SAF document and copy the *complete* file.
 *
 * Cancellation is checked in every phase. A cancelled or failed export deletes
 * the temp file and, if publishing had already begun, deletes the partial SAF
 * document; the controller only reports CANCELLED once that cleanup succeeded.
 * A failure keeps the last request, so [retry] re-runs the same export without
 * making the learner repeat the preview.
 */
class MigrationExportController @Inject constructor(
    private val assembler: MigrationPackageAssembler,
    private val packager: MigrationAudioPackager,
    @MigrationExportTempDirectory private val tempDir: File,
    private val scope: CoroutineScope,
) : MigrationExportUiController {
    private val _state = MutableStateFlow(MigrationExportUiState())
    override val state: StateFlow<MigrationExportUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var gate: RunGate? = null
    private var pending: Pending? = null
    private var lastRequest: Request? = null

    override fun prepare(policy: MigrationMediaPolicy, includeDictionaries: Boolean) =
        prepare(policy, includeDictionaries, MigrationPronunciationExportOptions())

    override fun prepare(
        policy: MigrationMediaPolicy,
        includeDictionaries: Boolean,
        pronunciationOptions: MigrationPronunciationExportOptions,
    ) {
        stopActive()
        val run = startRun()
        lastRequest = null
        pending = null
        publishState(
            MigrationExportUiState(
                phase = MigrationExportPhase.PREPARING,
                progress = MigrationExportProgress(
                    MigrationExportPhase.PREPARING,
                    "正在读取本地数据",
                    0L,
                    1L,
                ),
            ),
        )
        job = scope.launch {
            try {
                val assembly = assemble(policy, includeDictionaries, run, pronunciationOptions)
                pending = Pending(policy, includeDictionaries, pronunciationOptions, assembly)
                publishState(
                    MigrationExportUiState(
                        phase = MigrationExportPhase.READY,
                        preview = previewOf(policy, includeDictionaries, pronunciationOptions, assembly),
                    ),
                )
            } catch (failure: Throwable) {
                finishFailure(failure, run)
            }
        }
    }

    override fun start(
        policy: MigrationMediaPolicy,
        destination: MigrationExportDestination,
        includeDictionaries: Boolean,
    ) = start(policy, destination, includeDictionaries, MigrationPronunciationExportOptions())

    override fun start(
        policy: MigrationMediaPolicy,
        destination: MigrationExportDestination,
        includeDictionaries: Boolean,
        pronunciationOptions: MigrationPronunciationExportOptions,
    ) {
        stopActive()
        val run = startRun()
        lastRequest = Request(policy, includeDictionaries, pronunciationOptions, destination)
        job = scope.launch {
            var temp: File? = null
            try {
                val assembly = pending
                    ?.takeIf {
                        it.policy == policy && it.includeDictionaries == includeDictionaries &&
                            it.pronunciationOptions == pronunciationOptions
                    }
                    ?.assembly
                    ?: assemble(policy, includeDictionaries, run, pronunciationOptions)
                        .also { pending = Pending(policy, includeDictionaries, pronunciationOptions, it) }
                val preview = previewOf(policy, includeDictionaries, pronunciationOptions, assembly)
                publishState(
                    MigrationExportUiState(
                        phase = MigrationExportPhase.PREPARING,
                        preview = preview,
                    ),
                )

                temp = writeTemp(assembly, run)
                verify(temp, run)
                publish(temp, destination, run)

                // Cleanup happens before the terminal state is observable, so
                // "cancelled" and "failed" never promise a cleaned-up export
                // that is still being deleted on another thread.
                temp?.delete()
                temp = null
                publishState(
                    MigrationExportUiState(
                        phase = MigrationExportPhase.SUCCEEDED,
                        preview = preview,
                        progress = MigrationExportProgress(
                            MigrationExportPhase.SUCCEEDED,
                            "导出完成",
                            1L,
                            1L,
                        ),
                    ),
                )
            } catch (failure: Throwable) {
                temp?.delete()
                temp = null
                finishFailure(failure, run)
            }
        }
    }

    override fun cancel() {
        if (!isRunning()) return
        val run = gate ?: return
        run.cancelled = true
        job?.cancel(CancellationException("导出已取消"))
        publishState(
            current().copy(
                phase = MigrationExportPhase.CANCELLING,
                progress = MigrationExportProgress(
                    MigrationExportPhase.CANCELLING,
                    "正在清理未完成的导出",
                ),
                failure = null,
                canRetry = lastRequest != null,
            ),
        )
    }

    override fun retry() {
        val request = lastRequest ?: return
        start(request.policy, request.destination, request.includeDictionaries, request.pronunciationOptions)
    }

    private fun startRun(): RunGate = RunGate().also { gate = it }

    private fun isRunning(): Boolean = when (current().phase) {
        MigrationExportPhase.PREPARING,
        MigrationExportPhase.WRITING,
        MigrationExportPhase.VERIFYING,
        MigrationExportPhase.PUBLISHING,
        -> true
        else -> false
    }

    private fun stopActive() {
        gate?.cancelled = true
        job?.cancel(CancellationException("新的导出已开始"))
        job = null
        gate = null
    }

    private suspend fun assemble(
        policy: MigrationMediaPolicy,
        includeDictionaries: Boolean,
        run: RunGate,
        pronunciationOptions: MigrationPronunciationExportOptions,
    ): MigrationPackageAssembly {
        checkCancelled(run)
        val result = assembler.assemble(
            policy = policy,
            includeDictionaries = includeDictionaries,
            onProgress = { label, completed, total ->
                checkCancelled(run)
                publishState(
                    current().copy(
                        phase = MigrationExportPhase.PREPARING,
                        progress = MigrationExportProgress(
                            MigrationExportPhase.PREPARING,
                            label,
                            completed.toLong(),
                            total.toLong(),
                        ),
                    ),
                )
            },
            isCancelled = { run.cancelled },
            pronunciationOptions = pronunciationOptions,
        )
        return when (result) {
            is MigrationPackageAssemblyResult.Ready -> {
                checkCancelled(run)
                result.assembly
            }
            is MigrationPackageAssemblyResult.Rejected ->
                throw MigrationExportException(result.reason)
        }
    }

    private suspend fun writeTemp(
        assembly: MigrationPackageAssembly,
        run: RunGate,
    ): File = withContext(Dispatchers.IO) {
        checkCancelled(run)
        val file = File.createTempFile("migration-export-", ".tmp", tempDir)
        try {
            FileOutputStream(file).use { output ->
                progress(MigrationExportPhase.WRITING, "正在写入迁移包数据", 0L, 1L, run)
                if (assembly.audio.included.isEmpty()) {
                    output.write(assembly.packageText.toByteArray(Charsets.UTF_8))
                    output.flush()
                    progress(MigrationExportPhase.WRITING, "迁移包数据已写入", 1L, 1L, run)
                } else {
                    val writer = MigrationPackageContainer.openZip(output, assembly.packageText)
                    try {
                        packager.copyIncluded(
                            collection = assembly.audio,
                            sink = { name, bytes ->
                                checkCancelled(run)
                                writer.writeAudio(name, bytes)
                            },
                            onProgress = { copied, total ->
                                progress(
                                    MigrationExportPhase.WRITING,
                                    "正在写入音频文件",
                                    copied,
                                    total,
                                    run,
                                )
                            },
                            isCancelled = { run.cancelled },
                        )
                    } finally {
                        writer.close()
                    }
                }
            }
            checkCancelled(run)
            file
        } catch (failure: Throwable) {
            file.delete()
            throw failure
        }
    }

    private suspend fun verify(file: File, run: RunGate) {
        progress(MigrationExportPhase.VERIFYING, "正在校验迁移包", 0L, 1L, run)
        checkCancelled(run)
        val verification = withContext(Dispatchers.IO) {
            MigrationPackageVerifier.verifyStream(
                openStream = { FileInputStream(file) },
                isCancelled = { run.cancelled },
            )
        }
        if (verification is MigrationPackageVerification.Rejected) {
            throw MigrationExportException(verification.reason)
        }
        progress(MigrationExportPhase.VERIFYING, "迁移包校验通过", 1L, 1L, run)
    }

    private suspend fun publish(
        file: File,
        destination: MigrationExportDestination,
        run: RunGate,
    ) = withContext(Dispatchers.IO) {
        val total = file.length()
        progress(MigrationExportPhase.PUBLISHING, "正在写入所选文件", 0L, total, run)
        var published = false
        try {
            destination.openOutput().use { output ->
                published = true
                FileInputStream(file).use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        checkCancelled(run)
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                        progress(MigrationExportPhase.PUBLISHING, "正在写入所选文件", copied, total, run)
                    }
                }
                output.flush()
            }
            checkCancelled(run)
        } catch (failure: Throwable) {
            if (published) {
                try {
                    destination.delete()
                } catch (deleteFailure: Throwable) {
                    throw MigrationExportException(
                        (failure.message ?: "导出未完成") +
                            "；清理所选文件时也失败：${deleteFailure.message ?: "未知错误"}，" +
                            "请手动删除该文件后重试",
                    )
                }
            }
            throw failure
        }
    }

    private fun previewOf(
        policy: MigrationMediaPolicy,
        includeDictionaries: Boolean,
        pronunciationOptions: MigrationPronunciationExportOptions,
        assembly: MigrationPackageAssembly,
    ): MigrationExportPreview = MigrationExportPreview(
        policy = policy,
        summary = assembly.packageValue.manifest.dataSummary,
        audioEstimate = assembly.audio.estimate,
        includeDictionaries = includeDictionaries,
        pronunciationOptions = pronunciationOptions,
        pronunciationEstimate = pronunciationMediaEstimateOf(assembly),
    )

    /** Counts included pronunciation bytes from the assembled archive entries. */
    private fun pronunciationMediaEstimateOf(
        assembly: MigrationPackageAssembly,
    ): MigrationPronunciationMediaEstimate {
        val byUuid = assembly.audio.included.associateBy { it.trackUuid }
        val personal = assembly.packageValue.sections[MigrationSections.PRONUNCIATION_RECORDINGS]
            ?.let(MigrationPronunciationRecordings::decodeSection)
            .orEmpty()
        var personalBytes = 0L
        var packBytes = 0L
        var personalFiles = 0
        var packFiles = 0
        for (row in personal) {
            val size = byUuid[row.recordingUuid]?.byteSize ?: 0L
            if (row.packUuid == null) {
                if (size > 0L) {
                    personalFiles++
                    personalBytes += size
                }
            } else if (size > 0L) {
                packFiles++
                packBytes += size
            }
        }
        val packCount = assembly.packageValue.sections[MigrationSections.PRONUNCIATION_PACKS]
            ?.let(MigrationPronunciationPacks::decodeSection)
            ?.size ?: 0
        return MigrationPronunciationMediaEstimate(
            personalFileCount = personalFiles,
            personalBytes = personalBytes,
            packFileCount = packFiles,
            packBytes = packBytes,
            packCount = packCount,
        )
    }

    private fun progress(
        phase: MigrationExportPhase,
        label: String,
        completed: Long,
        total: Long,
        run: RunGate,
    ) {
        checkCancelled(run)
        publishState(
            current().copy(
                phase = phase,
                progress = MigrationExportProgress(phase, label, completed, total),
            ),
        )
    }

    private fun checkCancelled(run: RunGate) {
        if (run.cancelled) throw MigrationExportCancelled()
    }

    private fun current(): MigrationExportUiState = _state.value

    private fun publishState(next: MigrationExportUiState) {
        _state.value = next
    }

    private fun finishFailure(failure: Throwable, run: RunGate) {
        if (gate !== run) return // superseded by a newer preview/export
        when {
            failure is MigrationExportCancelled -> publishState(cancelledState())
            failure is CancellationException && run.cancelled -> publishState(cancelledState())
            failure is CancellationException -> Unit
            else -> publishState(
                current().copy(
                    phase = MigrationExportPhase.FAILED,
                    progress = null,
                    failure = failure.message ?: "导出失败，请重试",
                    canRetry = lastRequest != null,
                ),
            )
        }
    }

    private fun cancelledState(): MigrationExportUiState = current().copy(
        phase = MigrationExportPhase.CANCELLED,
        progress = MigrationExportProgress(MigrationExportPhase.CANCELLED, "导出已取消"),
        failure = null,
        canRetry = lastRequest != null,
    )

    private class RunGate {
        @Volatile
        var cancelled: Boolean = false
    }

    private data class Pending(
        val policy: MigrationMediaPolicy,
        val includeDictionaries: Boolean,
        val pronunciationOptions: MigrationPronunciationExportOptions,
        val assembly: MigrationPackageAssembly,
    )

    private data class Request(
        val policy: MigrationMediaPolicy,
        val includeDictionaries: Boolean,
        val pronunciationOptions: MigrationPronunciationExportOptions,
        val destination: MigrationExportDestination,
    )
}
