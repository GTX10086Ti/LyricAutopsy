package com.lyricautopsy.app.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the local document picker handed back to the preview. */
sealed interface ExternalAnnotationFileRead {
    data class Text(val json: String) : ExternalAnnotationFileRead
    data object Cancelled : ExternalAnnotationFileRead
    data class Unreadable(val reason: String) : ExternalAnnotationFileRead
}

/**
 * The only way the preview obtains a file. Production supplies a SAF picker;
 * device tests supply the same mixed fixture without opening a system dialog.
 */
fun interface ExternalAnnotationDocumentSource {
    fun pick(onResult: (ExternalAnnotationFileRead) -> Unit)
}

/** A learner's explicit choice for a passage whose text repeats in its line. */
internal sealed interface ExternalMatchChoice {
    data class Occurrence(val matchIndex: Int) : ExternalMatchChoice
    data object LineLevel : ExternalMatchChoice
}

/**
 * Ticket 14 / storyboard `external()`: scope selection, repeated-context target
 * chips, a read-only prompt preview and the two explicit copy buttons.
 *
 * Ticket 15 adds the second card: choose a local annotation JSON, inspect every
 * proposed passage, audition or omit it. Nothing here writes library data; a
 * confirmed apply belongs to a later ticket.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExternalAnnotationDialog(
    track: TrackDetailIdentity,
    lines: List<LyricLineEntity>,
    lexemes: List<LineLexeme>,
    clipboard: ExternalPromptClipboard? = null,
    documentSource: ExternalAnnotationDocumentSource? = null,
    playback: PlaybackController? = null,
    audioUri: String? = null,
    /** Ticket 16: null keeps the preview strictly read-only. */
    clipDao: PracticeClipDao? = null,
    existingClips: List<PracticeClipEntity> = emptyList(),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val fileScope = rememberCoroutineScope()
    val fallbackClipboard = remember(context) { AndroidExternalPromptClipboard(context) }
    val sink = clipboard ?: fallbackClipboard

    var scope by remember { mutableStateOf(ExternalAnnotationScope.ALL) }
    val targets = remember(lines, lexemes) { buildExternalAnnotationTargets(lines, lexemes) }
    // No key: a later occurrence emission must not clear the learner's chips.
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    val selectedTargets = remember(targets, selectedIds) {
        targets.filter { it.stableId in selectedIds }
    }
    val song = remember(track) {
        ExternalAnnotationSong(
            title = track.displayTitle,
            artist = SongDisplayName.artistOrNull(track.artist),
            durationMs = track.trackDurationMs?.takeIf { it > 0L },
        )
    }
    val canCopy = scope == ExternalAnnotationScope.ALL || selectedTargets.isNotEmpty()
    val preview = if (scope == ExternalAnnotationScope.TARGETED && selectedTargets.isEmpty()) {
        "请先选择至少一个目标词条。"
    } else {
        buildExternalAnnotationPrompt(
            scope = scope,
            song = song,
            lines = lines,
            targets = selectedTargets,
            includeLyrics = true,
        )
    }

    val orderedLines = remember(lines) { lines.sortedBy { it.lineOrder } }
    var parseResult by remember { mutableStateOf<ExternalAnnotationParse?>(null) }
    var fileStatus by remember { mutableStateOf("") }
    var omitted by remember { mutableStateOf(emptySet<Int>()) }
    var matchChoices by remember { mutableStateOf(emptyMap<Int, ExternalMatchChoice>()) }
    var includedAlternatives by remember { mutableStateOf(emptySet<Int>()) }
    var applySummary by remember { mutableStateOf<ExternalApplyCounts?>(null) }
    var auditioningRow by remember { mutableStateOf<Int?>(null) }
    var pendingCallback by remember { mutableStateOf<((ExternalAnnotationFileRead) -> Unit)?>(null) }

    val decisions = remember(
        parseResult, orderedLines, existingClips, omitted, includedAlternatives, matchChoices,
    ) {
        val rows = (parseResult as? ExternalAnnotationParse.Preview)?.rows.orEmpty()
        planExternalAnnotationApply(
            rows = rows,
            lines = orderedLines,
            trackId = track.trackId,
            existingClips = existingClips,
            omitted = omitted,
            includedAlternatives = includedAlternatives,
            matchChoices = matchChoices,
            createdAt = 0L,
        )
    }
    val decisionByIndex = remember(decisions) { decisions.decisions.associateBy { it.row.index } }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callback = pendingCallback
        pendingCallback = null
        if (uri == null) {
            callback?.invoke(ExternalAnnotationFileRead.Cancelled)
            return@rememberLauncherForActivityResult
        }
        fileScope.launch {
            val read = withContext(Dispatchers.IO) {
                try {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    ExternalAnnotationFileRead.Text(stream.use(::readExternalAnnotationText))
                } catch (exception: Exception) {
                    ExternalAnnotationFileRead.Unreadable(
                        "无法读取所选文件：${exception.message ?: "请重试"}",
                    )
                }
            }
            callback?.invoke(read)
        }
    }
    val platformSource = remember(launcher) {
        ExternalAnnotationDocumentSource { callback ->
            pendingCallback = callback
            launcher.launch(arrayOf("application/json", "application/*+json", "text/plain"))
        }
    }
    val picker = documentSource ?: platformSource

    fun handleRead(read: ExternalAnnotationFileRead) {
        when (read) {
            is ExternalAnnotationFileRead.Cancelled ->
                fileStatus = "已取消选择；歌词、片段与学习数据未改动。"
            is ExternalAnnotationFileRead.Unreadable -> fileStatus = read.reason
            is ExternalAnnotationFileRead.Text -> {
                parseResult = ExternalAnnotationFileParser.parse(
                    text = read.json,
                    lines = orderedLines,
                    durationMs = song.durationMs,
                )
                omitted = emptySet()
                matchChoices = emptyMap()
                includedAlternatives = emptySet()
                applySummary = null
                auditioningRow = null
                fileStatus = when (parseResult) {
                    is ExternalAnnotationParse.Rejected -> "标注文件无法预览。"
                    else -> ""
                }
            }
        }
    }

    fun audition(row: ExternalAnnotationRow) {
        val uri = audioUri
        val start = row.startMs
        val end = row.endMs
        if (!row.canBeApplied || uri == null || start == null || end == null || playback == null) {
            fileStatus = "此条无法试听：录音或有效时间范围不可用。"
            return
        }
        val lineId = orderedLines.getOrNull(row.line?.minus(1) ?: -1)?.lyricLineId ?: 0L
        // One request at a time: stop the previous preview before starting this
        // row. PRACTICE playback parks the interrupted song; nothing resumes it.
        playback.stopPreview()
        auditioningRow = row.index
        playback.previewLine(
            PreviewRequest(
                trackId = track.trackId,
                lineId = lineId,
                uri = uri,
                startMs = start,
                endMs = end,
                loop = false,
                purpose = PlaybackPurpose.PRACTICE,
            ),
        )
    }

    fun omit(row: ExternalAnnotationRow) {
        omitted = omitted + row.index
        if (auditioningRow == row.index) {
            playback?.stopPreview()
            auditioningRow = null
        }
    }

    /** Ticket 16: one confirm writes every included row in one DAO transaction. */
    fun confirmApply() {
        val dao = clipDao
        if (dao == null) {
            fileStatus = "无法写入：练习片段存储不可用。"
            return
        }
        playback?.stopPreview()
        auditioningRow = null
        fileScope.launch {
            try {
                dao.insertAll(decisions.clips)
                applySummary = decisions.counts
                fileStatus = "已确认导入：${decisions.counts.label}。"
            } catch (exception: Exception) {
                // All-or-nothing: a failed write leaves both the clip list and
                // the word timings derived from it exactly where they were.
                applySummary = null
                fileStatus = "写入失败（${exception.message ?: "请重试"}）；未添加任何片段，" +
                    "原句、已有片段与学习记录未改动。"
            }
        }
    }

    DisposableEffect(playback) {
        onDispose { playback?.stopPreview() }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().testTag("external_annotation_dialog")) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "外部标注 · 准备提示词",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("external_annotation_close"),
                    ) { Text("关闭") }
                }
                Text(
                    text = "复制后自行交给外部工具；应用不联网、不上传音频，文件仅在本地读取。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("范围", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scope == ExternalAnnotationScope.ALL,
                        onClick = { scope = ExternalAnnotationScope.ALL },
                        label = { Text("全部词条") },
                        modifier = Modifier.testTag("external_scope_all"),
                    )
                    FilterChip(
                        selected = scope == ExternalAnnotationScope.TARGETED,
                        onClick = { scope = ExternalAnnotationScope.TARGETED },
                        label = { Text("指定词条") },
                        modifier = Modifier.testTag("external_scope_targeted"),
                    )
                }
                if (scope == ExternalAnnotationScope.TARGETED) {
                    Text(
                        text = if (selectedTargets.isEmpty()) {
                            "至少选择一个词条。重复出现按所在句与本句序号区分。"
                        } else {
                            "已选 ${selectedTargets.size} 项 · 保留原句词形和大小写"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        targets.forEach { target ->
                            FilterChip(
                                selected = target.stableId in selectedIds,
                                onClick = {
                                    selectedIds = if (target.stableId in selectedIds) {
                                        selectedIds - target.stableId
                                    } else {
                                        selectedIds + target.stableId
                                    }
                                },
                                label = { Text(target.chipLabel) },
                                modifier = Modifier.testTag("external_target_${target.stableId}"),
                            )
                        }
                    }
                }
                Text(
                    text = "提示词预览（只读）",
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("external_prompt_preview"),
                )
                Text(
                    text = "预览含歌词；「仅复制提示词」不含歌词，「连同歌词复制」包含编号原句。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("external_copy_scope_note"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            sink.copyPrompt(
                                buildExternalAnnotationPrompt(
                                    scope = scope,
                                    song = song,
                                    lines = lines,
                                    targets = selectedTargets,
                                    includeLyrics = false,
                                ),
                            )
                        },
                        enabled = canCopy,
                        modifier = Modifier.testTag("external_copy_prompt"),
                    ) { Text("仅复制提示词") }
                    Button(
                        onClick = {
                            sink.copyPrompt(
                                buildExternalAnnotationPrompt(
                                    scope = scope,
                                    song = song,
                                    lines = lines,
                                    targets = selectedTargets,
                                    includeLyrics = true,
                                ),
                            )
                        },
                        enabled = canCopy,
                        modifier = Modifier.testTag("external_copy_with_lyrics"),
                    ) { Text("连同歌词复制") }
                }

                Text("导入标注（只读预览）", style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.testTag("external_import_section"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { picker.pick(::handleRead) },
                        modifier = Modifier.testTag("external_pick_file"),
                    ) { Text("选择 JSON") }
                }
                Text(
                    text = "文件只在本地读取；预览、试听与跳过都不保存任何内容。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (fileStatus.isNotEmpty()) {
                    Text(
                        text = fileStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("external_file_status"),
                    )
                }
                val rejection = parseResult as? ExternalAnnotationParse.Rejected
                if (rejection != null) {
                    Text(
                        text = rejection.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("external_file_error"),
                    )
                }
                val rows = (parseResult as? ExternalAnnotationParse.Preview)?.rows.orEmpty()
                if (rows.isNotEmpty()) {
                    Text(
                        text = "待预览 · ${rows.size - omitted.size} 段（已跳过 ${omitted.size}）",
                        modifier = Modifier.testTag("external_pending_count"),
                    )
                    Text(
                        text = "本次确认：${decisions.counts.label}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("external_apply_preview_counts"),
                    )
                }
                applySummary?.let { summary ->
                    Text(
                        text = "已写入 · ${summary.label}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("external_apply_summary"),
                    )
                }
                rows.forEach { row ->
                    val isOmitted = row.index in omitted
                    val decision = decisionByIndex[row.index]
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("external_row_${row.index}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "第 ${row.line ?: "?"} 句 · ${row.text ?: "无有效节选"}",
                                modifier = Modifier.testTag("external_row_text_${row.index}"),
                            )
                            Text(
                                text = if (row.startMs != null && row.endMs != null) {
                                    "${formatEditorTime(row.startMs)} – ${formatEditorTime(row.endMs)} · " +
                                        "%.3fs".format(java.util.Locale.ROOT, (row.durationMs ?: 0L) / 1000.0)
                                } else {
                                    "时间不可用"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("external_row_time_${row.index}"),
                            )
                            Text(
                                text = "${row.sourceLabel} · ${row.verificationLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("external_row_source_${row.index}"),
                            )
                            row.issues.forEach { issue ->
                                val advisory = row.repeatedInFileWith != null && issue.contains("重复")
                                Text(
                                    text = if (advisory) "重复提示：$issue" else "不可添加：$issue",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (advisory) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("external_row_issue_${row.index}"),
                                )
                            }
                            decision?.let {
                                Text(
                                    text = it.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("external_row_decision_${row.index}"),
                                )
                            }
                            if (decision?.outcome == ExternalRowOutcome.ALTERNATIVE) {
                                FilterChip(
                                    selected = row.index in includedAlternatives,
                                    onClick = {
                                        includedAlternatives = if (row.index in includedAlternatives) {
                                            includedAlternatives - row.index
                                        } else {
                                            includedAlternatives + row.index
                                        }
                                    },
                                    label = { Text("加入此备选时间") },
                                    modifier = Modifier.testTag("external_row_include_${row.index}"),
                                )
                            }
                            if (row.repeatedTextInLine) {
                                Text(
                                    text = "本句有多处相同文本；请选择具体出现，或保留整句片段。",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("external_row_repeat_${row.index}"),
                                )
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    row.matches.forEachIndexed { ordinal, match ->
                                        FilterChip(
                                            selected = matchChoices[row.index] ==
                                                ExternalMatchChoice.Occurrence(ordinal),
                                            onClick = {
                                                matchChoices = matchChoices + (
                                                    row.index to ExternalMatchChoice.Occurrence(ordinal)
                                                )
                                            },
                                            label = { Text(match.label) },
                                            modifier = Modifier.testTag(
                                                "external_row_match_${row.index}_$ordinal",
                                            ),
                                        )
                                    }
                                    FilterChip(
                                        selected = matchChoices[row.index] ==
                                            ExternalMatchChoice.LineLevel,
                                        onClick = {
                                            matchChoices = matchChoices +
                                                (row.index to ExternalMatchChoice.LineLevel)
                                        },
                                        label = { Text("整句（不绑定词语）") },
                                        modifier = Modifier.testTag("external_row_match_line_${row.index}"),
                                    )
                                }
                            }
                            if (isOmitted) {
                                Text(
                                    text = "已跳过此条 · 未保存",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("external_row_omitted_${row.index}"),
                                )
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { audition(row) },
                                        enabled = decision?.outcome != ExternalRowOutcome.REJECTED &&
                                            decision?.outcome != ExternalRowOutcome.OMITTED &&
                                            row.startMs != null && row.endMs != null &&
                                            audioUri != null,
                                        modifier = Modifier.testTag("external_row_audition_${row.index}"),
                                    ) { Text(if (auditioningRow == row.index) "试听中" else "试听标注") }
                                    TextButton(
                                        onClick = { omit(row) },
                                        modifier = Modifier.testTag("external_row_omit_${row.index}"),
                                    ) { Text("跳过此条") }
                                }
                            }
                        }
                    }
                }
                if (rows.isNotEmpty() && clipDao != null) {
                    Button(
                        onClick = ::confirmApply,
                        enabled = decisions.counts.added > 0,
                        modifier = Modifier.fillMaxWidth().testTag("external_apply"),
                    ) {
                        Text("确认添加 ${decisions.counts.added} 个片段")
                    }
                    Text(
                        text = "一次确认只写入本次新增；原句、已有片段与学习记录不变。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("external_preview_close"),
                ) { Text("返回歌曲（不保存）") }
            }
        }
    }
}
