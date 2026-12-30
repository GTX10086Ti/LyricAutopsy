package com.lyricautopsy.app.migration

import kotlin.annotation.AnnotationRetention
import kotlin.annotation.Retention
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.io.OutputStream
import javax.inject.Qualifier

/** A cancellation the learner asked for; never a corrupted-package failure. */
class MigrationExportCancelled : Exception("导出已取消")

/** An export refusal whose [reason] is safe to show to the learner. */
class MigrationExportException(reason: String) : Exception(reason)

/** Names the directory where a half-written export is kept until it verifies. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class MigrationExportTempDirectory

/** A learner-facing SAF document the controller may publish into or delete. */
interface MigrationExportDestination {
    /** Opens the document for a complete rewrite. */
    @Throws(IOException::class)
    fun openOutput(): OutputStream

    /**
     * Removes a document that was cancelled or failed mid-publish. A false
     * return is a failure: the learner must be told a partial file may remain.
     */
    @Throws(IOException::class)
    fun delete()
}

enum class MigrationExportPhase {
    IDLE,
    PREPARING,
    READY,
    WRITING,
    VERIFYING,
    PUBLISHING,
    SUCCEEDED,
    CANCELLING,
    CANCELLED,
    FAILED,
}

data class MigrationExportProgress(
    val phase: MigrationExportPhase,
    val label: String,
    val completed: Long = 0L,
    val total: Long = 0L,
)

/**
 * Counts and media estimate shown *before* any document is created.
 *
 * The four numbers are read from the T16.8 Manifest, so the preview cannot
 * disagree with the package that is eventually written: both come from the
 * same assembly.
 */
data class MigrationExportPreview(
    val policy: MigrationMediaPolicy,
    val summary: MigrationDataSummary,
    val audioEstimate: MigrationAudioEstimate,
    val includeDictionaries: Boolean = true,
    val pronunciationOptions: MigrationPronunciationExportOptions = MigrationPronunciationExportOptions(),
    val pronunciationEstimate: MigrationPronunciationMediaEstimate = MigrationPronunciationMediaEstimate(0, 0L, 0, 0L, 0),
) {
    fun countsLabel(): String =
        "歌曲 ${summary.tracks} 首 · 词条 ${summary.lexemes} 个 · " +
            "复习事件 ${summary.reviewEvents} 条 · 音频 ${summary.audioFiles} 个"

    fun estimate(): String = audioEstimate.describe()
}

data class MigrationExportUiState(
    val phase: MigrationExportPhase = MigrationExportPhase.IDLE,
    val preview: MigrationExportPreview? = null,
    val progress: MigrationExportProgress? = null,
    val failure: String? = null,
    val canRetry: Boolean = false,
)

/** The public seam the Compose controls drive; no database access lives here. */
interface MigrationExportUiController {
    val state: StateFlow<MigrationExportUiState>
    fun prepare(policy: MigrationMediaPolicy, includeDictionaries: Boolean = true)
    fun start(
        policy: MigrationMediaPolicy,
        destination: MigrationExportDestination,
        includeDictionaries: Boolean = true,
    )

    /** Ticket 28 overload carrying the personal/pack media inclusion choices. */
    fun prepare(
        policy: MigrationMediaPolicy,
        includeDictionaries: Boolean,
        pronunciationOptions: MigrationPronunciationExportOptions,
    ) = prepare(policy, includeDictionaries)

    /** Ticket 28 overload carrying the personal/pack media inclusion choices. */
    fun start(
        policy: MigrationMediaPolicy,
        destination: MigrationExportDestination,
        includeDictionaries: Boolean,
        pronunciationOptions: MigrationPronunciationExportOptions,
    ) = start(policy, destination, includeDictionaries)

    fun cancel()
    fun retry()
}
