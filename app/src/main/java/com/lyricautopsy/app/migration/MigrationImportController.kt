package com.lyricautopsy.app.migration

import java.io.InputStream
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class MigrationImportPhase {
    IDLE,
    PREPARING,
    READY,
    WRITING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
}

data class MigrationImportUiState(
    val phase: MigrationImportPhase = MigrationImportPhase.IDLE,
    val preview: MigrationImportPreview? = null,
    val result: MigrationImportResult? = null,
    val failure: String? = null,
    val canRetry: Boolean = false,
)

/** The seam the Compose controls drive; it owns no database and no file handles. */
interface MigrationImportUiController {
    val state: StateFlow<MigrationImportUiState>
    fun prepare(openStream: () -> InputStream)

    /**
     * Writes only after an explicit confirm. [occurrenceChoices] carries the
     * learner's decisions for previewed conflicting lyric positions; an empty
     * map keeps every local link.
     */
    fun confirm(
        mode: MigrationImportMode,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice> = emptyMap(),
    )
    fun cancel()
    fun retry()
}

/**
 * Holds the verified preview until the learner explicitly confirms.
 *
 * [prepare] only reads; [confirm] is the sole caller of the service's write
 * path. A cancel clears both the prepared value and the last retry request, so
 * no later [retry] can resurrect a cancelled import. A failed confirm keeps the
 * same prepared snapshot and mode: re-running is idempotent at the DAO seam.
 */
class MigrationImportController @Inject constructor(
    private val service: MigrationImportService,
    private val scope: CoroutineScope,
) : MigrationImportUiController {
    private val _state = MutableStateFlow(MigrationImportUiState())
    override val state: StateFlow<MigrationImportUiState> = _state.asStateFlow()

    private var job: Job? = null
    private var prepared: MigrationImportPrepared? = null
    private var lastPreview: (() -> InputStream)? = null
    private var lastConfirm: Triple<
        MigrationImportPrepared,
        MigrationImportMode,
        Map<String, MigrationOccurrenceChoice>,
    >? = null

    override fun prepare(openStream: () -> InputStream) {
        stopActive()
        prepared = null
        lastConfirm = null
        lastPreview = openStream
        publish(MigrationImportUiState(phase = MigrationImportPhase.PREPARING))
        job = scope.launch {
            try {
                when (val read = service.preview(openStream)) {
                    is MigrationImportRead.Ready -> {
                        prepared = MigrationImportPrepared(
                            read = read,
                            openStream = openStream,
                        )
                        publish(
                            MigrationImportUiState(
                                phase = MigrationImportPhase.READY,
                                preview = read.preview,
                            ),
                        )
                    }
                    is MigrationImportRead.Rejected -> publish(
                        MigrationImportUiState(
                            phase = MigrationImportPhase.FAILED,
                            failure = read.reason,
                            canRetry = true,
                        ),
                    )
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException) return@launch
                publish(
                    MigrationImportUiState(
                        phase = MigrationImportPhase.FAILED,
                        failure = failure.message ?: "读取迁移包失败",
                        canRetry = true,
                    ),
                )
            }
        }
    }

    override fun confirm(
        mode: MigrationImportMode,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice>,
    ) {
        val pending = prepared ?: return
        if (pending.read.preview.isBlocked) return
        runConfirm(pending, mode, occurrenceChoices)
    }

    private fun runConfirm(
        pending: MigrationImportPrepared,
        mode: MigrationImportMode,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice> = emptyMap(),
    ) {
        stopActive()
        lastConfirm = Triple(pending, mode, occurrenceChoices)
        publish(
            MigrationImportUiState(
                phase = MigrationImportPhase.WRITING,
                preview = pending.read.preview,
            ),
        )
        job = scope.launch {
            try {
                val result = service.confirm(pending, mode, occurrenceChoices)
                publish(
                    MigrationImportUiState(
                        phase = MigrationImportPhase.SUCCEEDED,
                        preview = pending.read.preview,
                        result = result,
                    ),
                )
            } catch (failure: Throwable) {
                if (failure is CancellationException) return@launch
                publish(
                    MigrationImportUiState(
                        phase = MigrationImportPhase.FAILED,
                        preview = pending.read.preview,
                        failure = failure.message ?: "导入失败，请重试",
                        canRetry = true,
                    ),
                )
            }
        }
    }

    override fun cancel() {
        stopActive()
        prepared = null
        lastConfirm = null
        lastPreview = null
        publish(MigrationImportUiState(phase = MigrationImportPhase.CANCELLED))
    }

    override fun retry() {
        lastConfirm?.let { (pending, mode, choices) ->
            runConfirm(pending, mode, choices)
            return
        }
        lastPreview?.let(::prepare)
    }

    private fun stopActive() {
        job?.cancel(CancellationException("新的导入已开始"))
        job = null
    }

    private fun publish(next: MigrationImportUiState) {
        _state.value = next
    }
}
