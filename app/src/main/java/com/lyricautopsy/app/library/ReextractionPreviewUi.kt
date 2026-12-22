package com.lyricautopsy.app.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.lyricautopsy.app.ui.SystemBottomSafeBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.lexicon.ReextractionAffectedClip
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionBatchPreview
import com.lyricautopsy.app.lexicon.ReextractionBatchPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionChange
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreview
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.ReextractionSongTarget
import com.lyricautopsy.app.lexicon.ReextractionSpan
import kotlinx.coroutines.launch

/** mm:ss clock used by the preview's line timestamps, matching the storyboard. */
fun formatReextractionClock(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

private sealed interface ReextractionApplyUiState {
    data object Idle : ReextractionApplyUiState
    data object Applying : ReextractionApplyUiState
    data class Applied(val outcome: ReextractionApplyOutcome.Applied) : ReextractionApplyUiState
    data class Stale(val message: String) : ReextractionApplyUiState
    data class Error(val message: String) : ReextractionApplyUiState
}

/**
 * Ticket 19/20 · S5.07 · Stories 23, 34, 45 · T09 · Database §5.
 *
 * Comparison of the Song's active Lyric version. It lists proposed additions,
 * replacements, removals, unresolved overlaps and affected clips. Preview and
 * cancel never write; only the explicit 确认替换 confirmation applies the
 * reviewed changes through [ReextractionPreviewSource.apply].
 */
@Composable
fun ReextractionPreviewScreen(
    source: ReextractionPreviewSource,
    trackId: Long,
    expectedVersionUuid: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    currentActiveVersionUuid: String? = null,
) {
    var reloadToken by remember(trackId, expectedVersionUuid) { mutableStateOf(0) }
    var outcome by remember(trackId, expectedVersionUuid) {
        mutableStateOf<ReextractionPreviewOutcome?>(null)
    }
    var applyState by remember(trackId, expectedVersionUuid) {
        mutableStateOf<ReextractionApplyUiState>(ReextractionApplyUiState.Idle)
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(source, trackId, expectedVersionUuid, reloadToken) {
        outcome = null
        applyState = ReextractionApplyUiState.Idle
        outcome = runCatching { source.preview(trackId, expectedVersionUuid) }
            .getOrElse { error ->
                ReextractionPreviewOutcome.Unavailable(
                    "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
                )
            }
    }

    val ready = (outcome as? ReextractionPreviewOutcome.Ready)?.preview
    val staleByVersion = ready != null &&
        !currentActiveVersionUuid.isNullOrBlank() &&
        currentActiveVersionUuid != ready.versionUuid
    val applying = applyState is ReextractionApplyUiState.Applying

    fun confirm() {
        val preview = ready ?: return
        if (applying) return
        applyState = ReextractionApplyUiState.Applying
        scope.launch {
            val result = runCatching { source.apply(ReextractionBatchPreview(listOf(preview))) }
                .getOrElse { error ->
                    ReextractionApplyOutcome.Failed(
                        "应用重新提取失败，未修改任何内容：${error.message ?: "未知错误"}",
                    )
                }
            applyState = when (result) {
                is ReextractionApplyOutcome.Applied -> ReextractionApplyUiState.Applied(result)
                is ReextractionApplyOutcome.Stale -> ReextractionApplyUiState.Stale(result.message)
                is ReextractionApplyOutcome.Failed -> ReextractionApplyUiState.Error(result.message)
                is ReextractionApplyOutcome.Unavailable -> ReextractionApplyUiState.Error(result.message)
            }
        }
    }

    SystemBottomSafeBox(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("reextraction_preview_screen"),
    ) {
    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onBack,
                enabled = !applying,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reextraction_preview_back"),
            ) {
                Text("返回歌曲")
            }
            Text(
                text = "重新提取词条",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .testTag("reextraction_preview_title")
                    .semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("reextraction_preview_body"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "仅当前歌词版本 · 只读对比；取消不会修改歌词位置、片段或学习记录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reextraction_preview_readonly_hint"),
            )
            when (val state = outcome) {
                null -> Text(
                    text = "正在读取当前歌词版本…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("reextraction_preview_loading"),
                )
                is ReextractionPreviewOutcome.Unavailable -> PreviewMessageCard(
                    message = state.message,
                    tag = "reextraction_preview_unavailable",
                )
                is ReextractionPreviewOutcome.Stale -> PreviewMessageCard(
                    message = state.message,
                    tag = "reextraction_preview_stale",
                )
                is ReextractionPreviewOutcome.Ready -> ReextractionSongPreviewContent(
                    preview = state.preview,
                    staleNotice = if (staleByVersion) {
                        "当前歌词版本已切换，此预览已失效，不会修改任何数据。请返回歌曲后重新打开。"
                    } else {
                        null
                    },
                    tagPrefix = "reextraction",
                )
            }
            when (val state = applyState) {
                ReextractionApplyUiState.Idle -> Unit
                ReextractionApplyUiState.Applying -> Text(
                    text = "正在应用更改…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("reextraction_apply_progress"),
                )
                is ReextractionApplyUiState.Applied -> AppliedSummaryCard(
                    outcome = state.outcome,
                    tag = "reextraction_apply_applied",
                )
                is ReextractionApplyUiState.Stale -> Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PreviewMessageCard(
                        message = state.message,
                        tag = "reextraction_apply_stale",
                    )
                    OutlinedButton(
                        onClick = { reloadToken += 1 },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("reextraction_apply_refresh"),
                    ) { Text("重新预览") }
                }
                is ReextractionApplyUiState.Error -> PreviewMessageCard(
                    message = "${state.message} 可再次点击确认重试。",
                    tag = "reextraction_apply_error",
                )
            }
            Text(
                text = "取消后返回歌曲；预览阶段不会修改任何数据，确认后才会应用所列更改。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reextraction_preview_return_hint"),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = onBack,
                enabled = !applying,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("reextraction_preview_cancel"),
            ) {
                Text(if (applyState is ReextractionApplyUiState.Applied) "返回歌曲" else "取消")
            }
            if (ready != null &&
                ready.hasApplicableChanges &&
                applyState !is ReextractionApplyUiState.Applied
            ) {
                Button(
                    onClick = { confirm() },
                    enabled = !staleByVersion &&
                        !applying &&
                        applyState !is ReextractionApplyUiState.Stale,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reextraction_preview_confirm"),
                ) {
                    Text(
                        if (applying) {
                            "正在应用…"
                        } else {
                            "确认替换 ${ready.pendingChangeCount} 处"
                        },
                    )
                }
            }
        }
    }
    }
}

/**
 * Ticket 20 · S5.07 · Stories 23, 34, 45, 49 · T09 · Database §5.
 *
 * Management entry for selecting multiple existing Songs, inspecting their
 * active versions and applying reviewed changes together. Selection and
 * preview write nothing; only 确认替换 commits the whole batch or rolls back.
 */
@Composable
fun ReextractionBatchScreen(
    source: ReextractionPreviewSource,
    initialLanguage: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onApplied: (ReextractionApplyOutcome.Applied) -> Unit = {},
) {
    var songs by remember(source) { mutableStateOf<List<ReextractionSongTarget>?>(null) }
    var loadError by remember(source) { mutableStateOf<String?>(null) }
    LaunchedEffect(source) {
        songs = null
        loadError = null
        runCatching { source.availableSongs() }
            .onSuccess { songs = it }
            .onFailure {
                loadError = "无法读取歌曲列表：${it.message ?: "本机数据不可用"}"
                songs = emptyList()
            }
    }
    var languageFilter by rememberSaveable {
        mutableStateOf(if (initialLanguage == "ja") "ja" else "en")
    }
    var selectedIds by remember { mutableStateOf(emptyList<Long>()) }
    var previewStage by remember { mutableStateOf(false) }
    var previewing by remember { mutableStateOf(false) }
    var previewOutcome by remember {
        mutableStateOf<ReextractionBatchPreviewOutcome?>(null)
    }
    var applyState by remember {
        mutableStateOf<ReextractionApplyUiState>(ReextractionApplyUiState.Idle)
    }
    val scope = rememberCoroutineScope()
    val selectedSet = selectedIds.toSet()
    val applying = applyState is ReextractionApplyUiState.Applying

    fun toggle(trackId: Long) {
        if (applying) return
        selectedIds = if (trackId in selectedSet) {
            selectedIds.filterNot { it == trackId }
        } else {
            selectedIds + trackId
        }
    }

    fun runPreview() {
        val ids = selectedIds
        if (ids.isEmpty() || previewing) return
        previewStage = true
        previewing = true
        previewOutcome = null
        applyState = ReextractionApplyUiState.Idle
        scope.launch {
            val result = runCatching { source.previewSongs(ids) }
                .getOrElse { error ->
                    ReextractionBatchPreviewOutcome.Unavailable(
                        "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
                    )
                }
            previewOutcome = result
            previewing = false
        }
    }

    fun confirm() {
        val batch = (previewOutcome as? ReextractionBatchPreviewOutcome.Ready)?.batch ?: return
        if (applying) return
        applyState = ReextractionApplyUiState.Applying
        scope.launch {
            val result = runCatching { source.apply(batch) }
                .getOrElse { error ->
                    ReextractionApplyOutcome.Failed(
                        "应用重新提取失败，未修改任何内容：${error.message ?: "未知错误"}",
                    )
                }
            applyState = when (result) {
                is ReextractionApplyOutcome.Applied -> ReextractionApplyUiState.Applied(result)
                is ReextractionApplyOutcome.Stale -> ReextractionApplyUiState.Stale(result.message)
                is ReextractionApplyOutcome.Failed -> ReextractionApplyUiState.Error(result.message)
                is ReextractionApplyOutcome.Unavailable -> ReextractionApplyUiState.Error(result.message)
            }
        }
    }

    fun backAction() {
        if (applying) return
        if (previewStage) {
            previewStage = false
            previewOutcome = null
            applyState = ReextractionApplyUiState.Idle
        } else {
            onBack()
        }
    }

    SystemBottomSafeBox(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("reextraction_batch_screen"),
    ) {
    Column(
        modifier = Modifier.fillMaxSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = { backAction() },
                enabled = !applying,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reextraction_batch_back"),
            ) {
                Text(if (previewStage) "返回选择" else "返回词库")
            }
            Text(
                text = "重新提取词条",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .testTag("reextraction_batch_title")
                    .semantics { heading() },
            )
        }
        if (!previewStage) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("reextraction_batch_selection"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "已选 ${selectedIds.size} 首歌曲 · 仅当前歌词版本",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reextraction_batch_selection_summary"),
                )
                Text(
                    text = "选择要检查的歌曲；只比较每首歌当前启用的歌词版本，取消不会修改任何数据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = languageFilter == "en",
                        onClick = { languageFilter = "en" },
                        label = { Text("英语") },
                        modifier = Modifier.testTag("reextraction_filter_en"),
                    )
                    FilterChip(
                        selected = languageFilter == "ja",
                        onClick = { languageFilter = "ja" },
                        label = { Text("日语") },
                        modifier = Modifier.testTag("reextraction_filter_ja"),
                    )
                    FilterChip(
                        selected = languageFilter == "all",
                        onClick = { languageFilter = "all" },
                        label = { Text("全部") },
                        modifier = Modifier.testTag("reextraction_filter_all"),
                    )
                }
                val loaded = songs
                when {
                    loadError != null -> PreviewMessageCard(
                        message = loadError.orEmpty(),
                        tag = "reextraction_batch_load_error",
                    )
                    loaded == null -> Text(
                        text = "正在读取歌曲列表…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("reextraction_batch_loading"),
                    )
                    else -> {
                        val visible = loaded.filter {
                            languageFilter == "all" || it.languageTag == languageFilter
                        }
                        if (visible.isEmpty()) {
                            Text(
                                text = "当前语言还没有带启用歌词版本的歌曲。",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("reextraction_batch_empty"),
                            )
                        }
                        visible.forEach { song ->
                            val checked = song.trackId in selectedSet
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !applying) { toggle(song.trackId) }
                                    .testTag("reextraction_song_${song.trackId}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { toggle(song.trackId) },
                                    enabled = !applying,
                                    modifier = Modifier.testTag(
                                        "reextraction_song_select_${song.trackId}",
                                    ),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = song.songTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.testTag(
                                            "reextraction_song_title_${song.trackId}",
                                        ),
                                    )
                                    Text(
                                        text = "启用版本：${song.activeVersionName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag(
                                            "reextraction_song_version_${song.trackId}",
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reextraction_batch_cancel"),
                ) { Text("取消") }
                Button(
                    onClick = { runPreview() },
                    enabled = selectedIds.isNotEmpty() && !previewing,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("reextraction_batch_preview"),
                ) {
                    Text(if (previewing) "正在预览…" else "预览所选更改")
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("reextraction_batch_body"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "已选 ${selectedIds.size} 首歌曲 · 仅当前歌词版本",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reextraction_batch_selection_summary"),
                )
                val state = previewOutcome
                when {
                    previewing || state == null -> Text(
                        text = "正在读取所选歌曲的当前歌词版本…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("reextraction_batch_loading"),
                    )
                    state is ReextractionBatchPreviewOutcome.Unavailable -> PreviewMessageCard(
                        message = state.message,
                        tag = "reextraction_batch_unavailable",
                    )
                    state is ReextractionBatchPreviewOutcome.Ready -> {
                        val batch = state.batch
                        BatchSummaryCard(batch = batch)
                        if (!batch.hasApplicableChanges) {
                            PreviewMessageCard(
                                message = "没有新的变化。原位置、练习片段、笔记与复习记录保持不变。",
                                tag = "reextraction_batch_no_changes",
                            )
                        }
                        batch.songs.forEach { song ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reextraction_batch_song_${song.trackId}"),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ReextractionSongPreviewContent(
                                    preview = song,
                                    staleNotice = null,
                                    tagPrefix = "reextraction_song_${song.trackId}",
                                )
                            }
                        }
                    }
                }
                when (val apply = applyState) {
                    ReextractionApplyUiState.Idle -> Unit
                    ReextractionApplyUiState.Applying -> Text(
                        text = "正在应用更改…",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("reextraction_batch_progress"),
                    )
                    is ReextractionApplyUiState.Applied -> AppliedSummaryCard(
                        outcome = apply.outcome,
                        tag = "reextraction_batch_applied",
                    )
                    is ReextractionApplyUiState.Stale -> Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PreviewMessageCard(
                            message = apply.message,
                            tag = "reextraction_batch_stale",
                        )
                        OutlinedButton(
                            onClick = { runPreview() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("reextraction_batch_refresh"),
                        ) { Text("重新预览") }
                    }
                    is ReextractionApplyUiState.Error -> PreviewMessageCard(
                        message = "${apply.message} 可再次点击确认重试。",
                        tag = "reextraction_batch_error",
                    )
                }
                Text(
                    text = "取消后返回词库管理；预览阶段不会修改任何数据，确认后才会应用所列更改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reextraction_batch_return_hint"),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (val apply = applyState) {
                    is ReextractionApplyUiState.Applied -> Button(
                        onClick = { onApplied(apply.outcome) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("reextraction_batch_done"),
                    ) { Text("返回词库管理") }
                    else -> {
                        OutlinedButton(
                            onClick = onBack,
                            enabled = !applying,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("reextraction_batch_cancel"),
                        ) { Text("取消") }
                        val batch = (previewOutcome as? ReextractionBatchPreviewOutcome.Ready)?.batch
                        if (batch != null && batch.hasApplicableChanges) {
                            Button(
                                onClick = { confirm() },
                                enabled = !applying && applyState !is ReextractionApplyUiState.Stale,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("reextraction_batch_confirm"),
                            ) {
                                Text(
                                    if (applying) {
                                        "正在应用…"
                                    } else {
                                        "确认替换 ${batch.totalChanges} 处"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun BatchSummaryCard(batch: ReextractionBatchPreview) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag("reextraction_batch_summary"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "已选 ${batch.songCount} 首歌曲 · 仅当前歌词版本",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "共 ${batch.totalChanges} 处更改",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("reextraction_batch_total_changes"),
            )
            Text(
                text = "新增 ${batch.additions} · 替换 ${batch.replacements} · " +
                    "移除 ${batch.removals} · 未解决重叠 ${batch.unresolved}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "${batch.affectedClips.size} 个精听片段受影响；确认后仅解除旧位置关联，" +
                    "保留原文、时间和录音。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reextraction_batch_affected_clips"),
            )
        }
    }
}

@Composable
private fun AppliedSummaryCard(
    outcome: ReextractionApplyOutcome.Applied,
    tag: String,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(tag),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "已应用 ${outcome.changeCount} 处更改（${outcome.songCount} 首歌曲）",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Text(
                text = "新词条 ${outcome.newLexemes} 个 · 解除 ${outcome.affectedClipsDetached} 个" +
                    "精听片段的旧位置关联；原位置、歌词、录音与学习记录保持不变。",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun PreviewMessageCard(
    message: String,
    tag: String,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(tag),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun ReextractionSongPreviewContent(
    preview: ReextractionPreview,
    staleNotice: String?,
    tagPrefix: String,
) {
    if (staleNotice != null) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("${tagPrefix}_preview_stale_banner"),
        ) {
            Text(
                text = staleNotice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    Text(
        text = preview.songTitle,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_preview_song_title")
            .semantics { heading() },
    )
    Text(
        text = "歌词版本：${preview.versionName}",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_preview_version"),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PreviewCount(
            label = "新增位置",
            count = preview.additions.size,
            tag = "${tagPrefix}_count_additions",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "替换位置",
            count = preview.replacements.size,
            tag = "${tagPrefix}_count_replacements",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "移除位置",
            count = preview.removals.size,
            tag = "${tagPrefix}_count_removals",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "未解决重叠",
            count = preview.unresolved.size,
            tag = "${tagPrefix}_count_unresolved",
            modifier = Modifier.weight(1f),
        )
    }
    if (preview.unavailableLanguages.isNotEmpty()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("${tagPrefix}_unavailable_languages"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "部分语言数据不可用，相关行保持原样",
                    style = MaterialTheme.typography.titleMedium,
                )
                preview.unavailableLanguages.forEach { language ->
                    Text(
                        text = language.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag(
                            "${tagPrefix}_unavailable_${language.languageTag ?: "unknown"}",
                        ),
                    )
                }
            }
        }
    }
    if (!preview.hasApplicableChanges) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("${tagPrefix}_no_changes"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "没有新的变化",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "原位置、练习片段、笔记与复习记录保持不变。可直接返回歌曲。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    val affectedClips = preview.affectedClips
    if (affectedClips.isNotEmpty()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("${tagPrefix}_affected_clips_summary"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${affectedClips.size} 个精听片段受影响",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "仅预览，不会修改；确认后也只解除旧位置关联，保留原文、时间和录音。" +
                        "原词条的笔记与复习记录留在原词条上。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    preview.changes.forEachIndexed { index, change ->
        PreviewChangeCard(
            change = change,
            index = index,
            tagPrefix = tagPrefix,
        )
    }
}

@Composable
private fun PreviewCount(
    label: String,
    count: Int,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

@Composable
private fun PreviewChangeCard(
    change: ReextractionChange,
    index: Int,
    tagPrefix: String,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_change_$index"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "第 ${change.lineOrder} 句",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("${tagPrefix}_change_${index}_line_number"),
                )
                Text(
                    text = formatReextractionClock(change.startTimeMs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("${tagPrefix}_change_${index}_time"),
                )
            }
            Text(
                text = change.kind.label,
                style = MaterialTheme.typography.labelLarge,
                color = when (change.kind) {
                    ReextractionChangeKind.UNRESOLVED_OVERLAP -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.testTag("${tagPrefix}_change_${index}_kind"),
            )
            Text(
                text = "原句：${change.originalText}",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("${tagPrefix}_change_${index}_line"),
            )
            Text(
                text = "当前：${change.before?.let(::spanLabel) ?: "无"}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("${tagPrefix}_change_${index}_before"),
            )
            Text(
                text = "确认后：${change.proposed?.let(::spanLabel) ?: "无"}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("${tagPrefix}_change_${index}_proposed"),
            )
            change.proposed?.let { proposed ->
                val meta = buildList {
                    proposed.reading?.let { add(it) }
                    proposed.ipa?.takeIf { proposed.reading == null }?.let { add(it) }
                    proposed.meaning?.let { add(it) }
                    proposed.source?.let { add(it.label) }
                }.joinToString(" · ")
                Text(
                    text = meta.ifEmpty { "—" },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("${tagPrefix}_change_${index}_meta"),
                )
            }
            change.before?.let { before ->
                val beforeReading = before.reading ?: before.ipa
                if (beforeReading != null) {
                    Text(
                        text = "当前读音：$beforeReading",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(
                            "${tagPrefix}_change_${index}_before_reading",
                        ),
                    )
                }
            }
            change.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("${tagPrefix}_change_${index}_note"),
                )
            }
            change.affectedClips.forEach { clip ->
                Text(
                    text = "片段「${clip.name}」 " +
                        "${formatReextractionClock(clip.startMs)}–${formatReextractionClock(clip.endMs)}" +
                        " · 解除旧位置关联，保留原文、时间和录音",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(
                        "${tagPrefix}_change_${index}_clip_${clip.clipId}",
                    ),
                )
            }
        }
    }
}

private fun spanLabel(span: ReextractionSpan): String =
    "${span.surface}（位置 ${span.rangeLabel}，词条 ${span.normalizedForm}）"
