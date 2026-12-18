package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.language.LanguageGate
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.formatTrackDuration
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.SecondaryStudyButton
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Import progress card. Each of the five states has a distinct label, progress
 * line and test tag, and a failure also states its next action.
 */
@Composable
fun ImportStatusSection(
    importState: ImportState,
    modifier: Modifier = Modifier,
    awaitingLanguageConfirmation: Boolean = false,
) {
    StudySectionCard(modifier = modifier.testTag("import_status_section")) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("导入进度", style = MaterialTheme.typography.titleSmall)
            Text(
                text = if (awaitingLanguageConfirmation) "歌词已解析。" else importState.progressText(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag(importState.stateTag()),
            )
            Text(
                text = "当前状态：${importState.stateLabel()}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("import_current_state")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            importState.nextActionText()?.let { action ->
                Text(
                    text = action,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("import_failure_next_action")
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
    /** Ticket 18: library row overflow → 歌词管理 for that same Song. */
    onOpenLyricManagement: (LibraryTrack) -> Unit = {},
    /**
     * T14.10: optional per-track grammar state source. Null (previews, tests that
     * predate the state) renders no badge, so the existing library layout and
     * assertions are unchanged.
     */
    grammarStateSource: GrammarPackStateSource? = null,
    onCancelImport: () -> Unit = {},
    onRetryRelink: () -> Unit = {},
    relinkFeedbackState: ImportState? = null,
    onStartAnother: () -> Unit = onReselectFiles,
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
    val libraryFlow = remember(repository) {
        repository.library.map { tracks -> tracks as List<LibraryTrack>? }
    }
    val library by libraryFlow
        .collectAsState(initial = null)
    val isSaving = importState is ImportState.Writing
    val isEditingBlocked = importState.isImportOperationInFlight()
    val hasFailed = importState is ImportState.Failure || importState is ImportState.Interrupted
    val failure = importState as? ImportState.Failure
    val languageReady = languageGate?.isConfirmed ?: true
    val languageBlocked = bundle != null && !languageReady
    val scope = rememberCoroutineScope()
    val saveLock = remember(bundle) { AtomicBoolean(false) }
    val statusText = importState.statusText()
    val fallbackGate = remember { ImportCancellationGate() }
    val gate = cancellationGate ?: fallbackGate

    fun performSave(force: Boolean = false) {
        val currentBundle = bundle ?: return
        if (isEditingBlocked || importState is ImportState.Success ||
            importState is ImportState.ActionSuccess ||
            (hasFailed && !force) || !languageReady || !saveLock.compareAndSet(false, true)
        ) return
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
                            ImportState.Success("歌曲已保存到本机曲库。", result.trackId)
                        is TrackImportResult.Duplicate ->
                            ImportState.Success("已找到这首歌曲的本机记录。", result.trackId)
                    }
                } ?: run {
                    saveLock.set(false)
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                onImportStateChange(message)
            } catch (cancellation: CancellationException) {
                saveLock.set(false)
                throw cancellation
            } catch (exception: RuntimeException) {
                saveLock.set(false)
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
        ImportStatusSection(
            importState = importState,
            awaitingLanguageConfirmation = languageBlocked,
        )
        if (importState is ImportState.Success) {
            StudySectionCard(
                modifier = Modifier.testTag("import_success_card"),
            ) {
                Text(
                    text = importState.message,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("import_success_confirmation"),
                )
            }
        }
        if (importState is ImportState.Success) {
            val savedTrack = library?.firstOrNull { it.trackId == importState.trackId }
            PrimaryStudyButton(
                onClick = { savedTrack?.let(onOpenTrack) },
                enabled = savedTrack != null,
                modifier = Modifier.fillMaxWidth().testTag("open_saved_track"),
            ) { Text("打开歌曲") }
            SecondaryStudyButton(
                onClick = {
                    onImportStateChange(ImportState.Waiting)
                    onStartAnother()
                },
                modifier = Modifier.fillMaxWidth().testTag("import_another_song"),
            ) { Text("导入另一首") }
        } else {
            PrimaryStudyButton(
                onClick = { performSave() },
                enabled = bundle != null && !isEditingBlocked && !hasFailed &&
                    importState !is ImportState.Success &&
                    importState !is ImportState.ActionSuccess && languageReady,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_track_to_library"),
            ) {
                Text("保存到本机曲库")
            }
        }
        if (languageBlocked) {
            Text(
                text = "请先确认语言后再保存到曲库。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("save_blocked_by_language_reason"),
            )
        }
        if (statusText != null && importState !is ImportState.Success && !languageBlocked) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_import_status"),
            )
        }
        val relinkStatusText = relinkFeedbackState?.statusText()
        if (relinkStatusText != null) {
            Text(
                text = relinkStatusText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("relink_status"),
            )
            if ((relinkFeedbackState as? ImportState.Failure)?.recovery ==
                ImportRecoveryAction.RELINK_AUDIO
            ) {
                TextButton(
                    onClick = onRetryRelink,
                    modifier = Modifier.testTag("retry_relink"),
                ) {
                    Text("重试重新关联")
                }
            }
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
            TertiaryStudyButton(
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
        if (importState !is ImportState.Success) {
            TrackLibrarySection(
                items = library.orEmpty(),
                isLoading = library == null,
                onRelinkTrack = onRelinkTrack,
                onOpenTrack = onOpenTrack,
                onOpenLyricManagement = onOpenLyricManagement,
                grammarStateSource = grammarStateSource,
                interactionsEnabled = !isEditingBlocked,
            )
        }
    }
}

@Composable
fun TrackLibrarySection(
    items: List<LibraryTrack>,
    isLoading: Boolean = false,
    onRelinkTrack: (Long) -> Unit = {},
    onOpenTrack: (LibraryTrack) -> Unit = {},
    /** Ticket 18: library row overflow links to 歌词管理 for that Song. */
    onOpenLyricManagement: (LibraryTrack) -> Unit = {},
    /** T14.10 per-track state badge; null keeps the pre-state list unchanged. */
    grammarStateSource: GrammarPackStateSource? = null,
    interactionsEnabled: Boolean = true,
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
            if (isLoading) {
                Text(
                    text = "正在读取本机曲库…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("track_library_loading"),
                )
            } else if (items.isEmpty()) {
                Text(
                    text = "曲库暂无歌曲。导入并保存歌曲后，可从这里打开并逐句学习。",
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
                        var overflowExpanded by remember(item.trackId) { mutableStateOf(false) }
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = SongDisplayName.title(item.title),
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f),
                                )
                                // Ticket 18/S1.07: rows stay free of version labels,
                                // counts and switching controls. Only the overflow
                                // menu links to the same 歌词管理 destination.
                                Box {
                                    IconButton(
                                        onClick = { overflowExpanded = true },
                                        enabled = interactionsEnabled,
                                        modifier = Modifier
                                            .testTag("library_overflow_${item.trackId}")
                                            .semantics { contentDescription = "歌曲更多操作" },
                                    ) {
                                        Text("⋮", style = MaterialTheme.typography.titleLarge)
                                    }
                                    DropdownMenu(
                                        expanded = overflowExpanded,
                                        onDismissRequest = { overflowExpanded = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("歌词管理") },
                                            onClick = {
                                                overflowExpanded = false
                                                if (interactionsEnabled) onOpenLyricManagement(item)
                                            },
                                            modifier = Modifier.testTag(
                                                "library_menu_lyric_management_${item.trackId}",
                                            ),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "歌手：${SongDisplayName.artist(item.artist)}",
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
                            if (grammarStateSource != null) {
                                // Per-track state, derived by the source (never a
                                // query inside this composable). One badge per
                                // song so the whole library is scannable.
                                GrammarPackStateBadge(
                                    source = grammarStateSource,
                                    trackId = item.trackId,
                                )
                            }
                            val healthDecision = remember(
                                item.mediaHealthState,
                                item.mediaPermissionState,
                                item.mediaPermissionDetail,
                                item.audioLocator,
                            ) {
                                evaluateMediaHealth(
                                    locator = item.audioLocator,
                                    healthState = item.mediaHealthState,
                                    permissionState = item.mediaPermissionState,
                                    permissionDetail = item.mediaPermissionDetail,
                                )
                            }
                            if (healthDecision.isUnavailable) {
                                Text(
                                    text = MEDIA_UNAVAILABLE_TITLE,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .testTag("library_media_unavailable_${item.trackId}")
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                Button(
                                    onClick = {
                                        if (interactionsEnabled) onRelinkTrack(item.trackId)
                                    },
                                    enabled = interactionsEnabled,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("relink_audio_${item.trackId}"),
                                ) {
                                    Text("重新关联音频")
                                }
                            } else if (healthDecision.isTemporary) {
                                Text(
                                    text = healthDecision.warning ?: MEDIA_TEMPORARY_WARNING,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .testTag("library_media_temporary_${item.trackId}")
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            if (!healthDecision.isUnavailable) {
                                TextButton(
                                    onClick = { if (interactionsEnabled) onRelinkTrack(item.trackId) },
                                    enabled = interactionsEnabled,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("replace_audio_${item.trackId}"),
                                ) { Text("更换音频") }
                            }
                            TextButton(
                                onClick = { if (interactionsEnabled) onOpenTrack(item) },
                                enabled = interactionsEnabled,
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
