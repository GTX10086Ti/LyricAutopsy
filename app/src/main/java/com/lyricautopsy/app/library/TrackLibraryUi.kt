package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.language.LanguageGate
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.formatTrackDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Import progress card. Each of the five states has a distinct label, progress
 * line and test tag, and a failure also states its next action.
 */
@Composable
fun ImportStatusSection(
    importState: ImportState,
    modifier: Modifier = Modifier,
) {
    val nextAction = importState.nextActionText()
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("import_status_section"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "导入进度",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = importState.progressText(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(importState.stateTag()),
            )
            Text(
                text = "当前状态：${importState.stateLabel()}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("import_current_state")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (nextAction != null) {
                Text(
                    text = nextAction,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("import_failure_next_action")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** Save action plus the local library list, both hosted inside Song Learning. */
@Composable
fun TrackImportPersistenceSection(
    bundle: TrackBundle?,
    repository: TrackImportRepository,
    importState: ImportState,
    onImportStateChange: (ImportState) -> Unit,
    onReselectFiles: () -> Unit,
    onRelinkTrack: (Long) -> Unit = {},
    // Opens the per-line detail browser for a saved track.
    onOpenTrack: (LibraryTrack) -> Unit = {},
    /**
     * T14.10: optional per-track grammar state source. Null (previews, tests that
     * predate the state) renders no badge, so the existing library layout and
     * assertions are unchanged.
     */
    grammarStateSource: GrammarPackStateSource? = null,
    onCancelImport: () -> Unit = {},
    onRetryRelink: () -> Unit = {},
    onPersistJob: (Job) -> Unit = {},
    cancellationGate: ImportCancellationGate? = null,
    /**
     * Language confirmation gate. When non-null and not confirmed, saving is
     * blocked with a visible reason. Null keeps pre-T03 behavior for callers
     * that do not host the language step.
     */
    languageGate: LanguageGate? = null,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { repository.refreshLibraryMediaHealth() }
    val library by repository.library.collectAsState(initial = emptyList())
    val isSaving = importState is ImportState.Writing
    val hasFailed = importState is ImportState.Failure
    val failure = importState as? ImportState.Failure
    val languageReady = languageGate?.isConfirmed ?: true
    val scope = rememberCoroutineScope()
    val statusText = importState.statusText()
    val fallbackGate = remember { ImportCancellationGate() }
    val gate = cancellationGate ?: fallbackGate

    fun performSave(force: Boolean = false) {
        val currentBundle = bundle ?: return
        if (isSaving || (hasFailed && !force) || !languageReady) return
        onImportStateChange(ImportState.Writing)
        val job = scope.launch {
            try {
                // A cancelled run never reaches the transactional write, and a
                // write that finished after cancellation is discarded here.
                val message = gate.runIfActive {
                    when (
                        val result = repository.persist(
                            bundle = currentBundle,
                            primaryLanguage = languageGate?.primaryLanguage?.tag,
                            isMixedLanguage = languageGate?.isMixedLanguage ?: false,
                            lineLanguages = languageGate?.lineLanguages,
                        )
                    ) {
                        is TrackImportResult.Saved ->
                            "已保存到本机曲库：${result.externalUuid}"
                        is TrackImportResult.Duplicate ->
                            "该歌曲已存在，已复用原记录：${result.reason.displayLabel()}。"
                    }
                } ?: return@launch
                currentCoroutineContext().ensureActive()
                onImportStateChange(ImportState.Success(message))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (currentCoroutineContext().isActive && !gate.isCancelled) {
                    onImportStateChange(
                        ImportState.Failure(
                            stage = ImportStage.WRITING,
                            reason = exception.message ?: "未知错误",
                            recovery = ImportRecoveryAction.RETRY,
                        ),
                    )
                }
            }
        }
        onPersistJob(job)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ImportStatusSection(importState = importState)
        Button(
            onClick = { performSave() },
            enabled = bundle != null && !isSaving && !hasFailed && languageReady,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("save_track_to_library"),
        ) {
            Text("保存到本机曲库")
        }
        if (bundle != null && !languageReady) {
            Text(
                text = "请先确认语言后再保存到曲库。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("save_blocked_by_language_reason"),
            )
        }
        if (statusText != null) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_import_status"),
            )
        }
        if (importState.canCancel()) {
            TextButton(
                onClick = onCancelImport,
                modifier = Modifier.testTag("cancel_import"),
            ) {
                Text("取消导入")
            }
        }
        if (hasFailed) {
            TextButton(
                onClick = {
                    onImportStateChange(ImportState.Waiting)
                    onReselectFiles()
                },
                modifier = Modifier.testTag("reselect_files_after_failure"),
            ) {
                Text("重新选择文件")
            }
            if (failure?.recovery == ImportRecoveryAction.RETRY && bundle != null) {
                TextButton(
                    onClick = {
                        onImportStateChange(ImportState.Waiting)
                        performSave(force = true)
                    },
                    modifier = Modifier.testTag("retry_import_after_failure"),
                ) {
                    Text("重试导入")
                }
            }
            if (failure?.recovery == ImportRecoveryAction.RELINK_AUDIO) {
                TextButton(
                    onClick = onRetryRelink,
                    modifier = Modifier.testTag("relink_after_failure"),
                ) {
                    Text("重新关联音频")
                }
            }
        }
        TrackLibrarySection(
            items = library,
            onRelinkTrack = onRelinkTrack,
            onOpenTrack = onOpenTrack,
            grammarStateSource = grammarStateSource,
        )
    }
}

@Composable
fun TrackLibrarySection(
    items: List<LibraryTrack>,
    onRelinkTrack: (Long) -> Unit = {},
    onOpenTrack: (LibraryTrack) -> Unit = {},
    /** T14.10 per-track state badge; null keeps the pre-state list unchanged. */
    grammarStateSource: GrammarPackStateSource? = null,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("track_library_section"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "本机曲库",
                style = MaterialTheme.typography.titleMedium,
            )
            if (items.isEmpty()) {
                Text(
                    text = "曲库暂无歌曲；导入并保存后会出现在这里。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("track_library_empty"),
                )
            } else {
                items.forEach { item ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("library_track_${item.trackId}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "标题：${item.title ?: "未知标题"}",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "歌手：${item.artist ?: "未知歌手"}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "时长：${formatTrackDuration(item.durationMs)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "语言：${item.primaryLanguage.languageLabel()}" +
                                    if (item.isMixedLanguage) "（混合语言）" else "",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "外部 ID：${item.externalUuid}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "来源指纹：${item.sourceFingerprint.take(12)}…（媒体 URI + 歌词）",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("library_fingerprint_${item.trackId}"),
                            )
                            Text(
                                text = "媒体：${item.mediaHealthState.healthLabel()}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("library_media_health_${item.trackId}"),
                            )
                            if (grammarStateSource != null) {
                                // Per-track state, derived by the source (never a
                                // query inside this composable). One badge per
                                // song so the whole library is scannable.
                                GrammarPackStateBadge(
                                    source = grammarStateSource,
                                    trackId = item.trackId,
                                )
                            }
                            if (!item.mediaHealthState.isHealthy()) {
                                Button(
                                    onClick = { onRelinkTrack(item.trackId) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("relink_audio_${item.trackId}"),
                                ) {
                                    Text("重新关联音频")
                                }
                            }
                            TextButton(
                                onClick = { onOpenTrack(item) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("open_track_${item.trackId}"),
                            ) {
                                Text("逐句浏览")
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One short T14.10 grammar state line on a library card (Song screen entry).
 *
 * It collects the state flow [GrammarPackStateSource] already assembled from
 * storage — this composable never queries Room itself — and reuses the shared
 * [GrammarPackState.label] wording, so the badge and the detail card agree.
 */
@Composable
private fun GrammarPackStateBadge(
    source: GrammarPackStateSource,
    trackId: Long,
) {
    val stateFlow = remember(trackId, source) { source.observeState(trackId) }
    val state by stateFlow.collectAsState(initial = GrammarPackState.NONE)
    Text(
        text = state.label,
        style = MaterialTheme.typography.labelSmall,
        color = grammarPackStateColor(state),
        modifier = Modifier
            .testTag("grammar_state_badge_$trackId")
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun String?.languageLabel(): String {
    if (this == null) return "未知（待检测）"
    val language = SupportedLanguage.fromTag(this)
    return if (language == null) this else "${language.displayName}（$this）"
}

private fun String?.healthLabel(): String = when (this) {
    MediaHealthState.HEALTHY.storageKey -> "健康"
    MediaHealthState.STALE_PERMISSION.storageKey -> "读取权限已失效，需重新关联"
    MediaHealthState.NOT_PERSISTABLE.storageKey -> "无法持久保存读取权限"
    MediaHealthState.ERROR.storageKey -> "不可用（错误）"
    MediaHealthState.PENDING.storageKey -> "检查中"
    else -> "未知"
}

private fun String?.isHealthy(): Boolean = this == MediaHealthState.HEALTHY.storageKey
