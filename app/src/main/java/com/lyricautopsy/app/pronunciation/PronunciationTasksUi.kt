package com.lyricautopsy.app.pronunciation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.PendingPronunciationEntity
import com.lyricautopsy.app.data.PendingPronunciationRow
import com.lyricautopsy.app.library.AndroidSelectionClipboard
import com.lyricautopsy.app.library.SelectionClipboard
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val PRONUNCIATION_TASKS_TAB_ISSUES = "issues"
const val PRONUNCIATION_TASKS_TAB_PENDING = "pending"

/**
 * Ticket 26 · Stories 47, 48, 50 · Storyboard A 08 `发音清单`.
 *
 * Two tabs: **发音存疑 N** (the independent Ticket 24 flag/note list) and
 * **待补充发音 M** (literal pending requests addressed by `requestUuid`).
 * The pending tab supports subset/all batch copy and RFC-4180 CSV export.
 * It never creates lexemes, never mutates flags and never deletes requests on
 * copy, export, cancel or export failure. Binding audio to a target belongs to
 * Ticket 27 and is intentionally not offered here.
 */
@Composable
fun PronunciationTasksScreen(
    pendingRepository: PendingPronunciationRepository,
    modifier: Modifier = Modifier,
    flagRepository: PronunciationFlagRepository? = null,
    selectionClipboard: SelectionClipboard? = null,
    csvExportSink: ((String) -> Unit)? = null,
    initialTab: String = PRONUNCIATION_TASKS_TAB_PENDING,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val fallbackClipboard = remember(context) { AndroidSelectionClipboard(context) }
    val clipboard = selectionClipboard ?: fallbackClipboard
    val scope = rememberCoroutineScope()

    var activeTab by rememberSaveable(initialTab) {
        mutableStateOf(if (initialTab == PRONUNCIATION_TASKS_TAB_ISSUES) PRONUNCIATION_TASKS_TAB_ISSUES else PRONUNCIATION_TASKS_TAB_PENDING)
    }
    val pendingRows by remember(pendingRepository) { pendingRepository.observePending() }
        .collectAsState(initial = emptyList())
    val flaggedFlow = remember(flagRepository) {
        flagRepository?.observeFlaggedTargets() ?: flowOf(emptyList<FlaggedPronunciationEntry>())
    }
    val flaggedEntries by flaggedFlow.collectAsState(initial = emptyList())
    val flaggedVisible = remember(flaggedEntries) { filterFlaggedPronunciations(flaggedEntries, "") }

    // Null means "all currently loaded rows selected" until the learner first
    // changes selection explicitly. Identity is always requestUuid, never text.
    var explicitSelection by remember { mutableStateOf<Set<String>?>(null) }
    val selectedIds = remember(pendingRows, explicitSelection) {
        val allIds = pendingRows.map { it.requestUuid }.toSet()
        (explicitSelection ?: allIds).filter { it in allIds }.toSet()
    }
    val selectedRows = remember(pendingRows, selectedIds) {
        pendingRows.filter { it.requestUuid in selectedIds }.map { row ->
            PendingPronunciationEntity(
                requestUuid = row.requestUuid,
                language = row.language,
                selectedText = row.selectedText,
                lexemeId = row.lexemeId,
                trackExternalUuid = row.trackExternalUuid,
                versionUuid = row.versionUuid,
                lineKey = row.lineKey,
                contextText = row.contextText,
                createdAt = row.createdAt,
            )
        }
    }
    val allSelected = selectedRows.size == pendingRows.size && pendingRows.isNotEmpty()
    var exportStatus by remember { mutableStateOf<String?>(null) }
    val currentSelectedRows by rememberUpdatedState(selectedRows)

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PENDING_CSV_MIME_TYPE),
    ) { uri ->
        val rowsSnapshot = currentSelectedRows
        scope.launch {
            val result = performPendingCsvSafWrite(
                uri = uri,
                rows = rowsSnapshot,
                writeCsv = { targetUri, bytes ->
                    withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openOutputStream(targetUri)
                            ?: error("无法写入所选文件")
                        stream.use { it.write(bytes) }
                    }
                },
            )
            exportStatus = result.statusMessage
        }
    }

    fun beginExportCsv() {
        val rowsSnapshot = currentSelectedRows
        if (rowsSnapshot.isEmpty()) return
        val sink = csvExportSink
        if (sink != null) {
            scope.launch {
                exportStatus = runCatching {
                    val csv = buildPendingPronunciationsCsv(rowsSnapshot)
                    sink(csv)
                    "已导出 ${rowsSnapshot.size} 条待补充发音"
                }.getOrElse { "导出失败，请重试。请求已保留" }
            }
        } else {
            createDocument.launch(PENDING_CSV_FILE_NAME)
        }
    }

    BackHandler(onBack = onBack)
    Surface(
        modifier = modifier
            .fillMaxSize()
            .systemBarsPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("pronunciation_tasks_dialog"),
        ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pronunciation_tasks_back")
                            .semantics { contentDescription = "返回" },
                    ) {
                        Text("← 返回", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "发音清单",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                            .testTag("pronunciation_tasks_title")
                            .semantics { heading() },
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(modifier = Modifier.padding(4.dp)) {
                        TasksTabButton(
                            label = "发音存疑 ${flaggedVisible.size}",
                            selected = activeTab == PRONUNCIATION_TASKS_TAB_ISSUES,
                            onClick = { activeTab = PRONUNCIATION_TASKS_TAB_ISSUES },
                            tag = "tasks_tab_issues",
                            modifier = Modifier.weight(1f),
                        )
                        TasksTabButton(
                            label = "待补充发音 ${pendingRows.size}",
                            selected = activeTab == PRONUNCIATION_TASKS_TAB_PENDING,
                            onClick = { activeTab = PRONUNCIATION_TASKS_TAB_PENDING },
                            tag = "tasks_tab_pending",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (activeTab == PRONUNCIATION_TASKS_TAB_PENDING) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Text(
                                text = "在外部准备录音后，回到这里选择绑定目标。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "音频绑定稍后开放；当前可先批量复制或导出 CSV 准备录音。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (pendingRows.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "待补充列表已清空",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("pending_empty_state"),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("pending_list"),
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(items = pendingRows, key = { it.requestUuid }) { item ->
                                    PendingRequestCard(
                                        item = item,
                                        selected = item.requestUuid in selectedIds,
                                        onToggle = {
                                            explicitSelection =
                                                togglePendingSelection(selectedIds, item.requestUuid)
                                        },
                                    )
                                }
                            }
                        }

                        Surface(
                            tonalElevation = 3.dp,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            explicitSelection = pendingSelectAllTarget(
                                                currentSelected = selectedIds,
                                                allIds = pendingRows.map { it.requestUuid }.toSet(),
                                            )
                                        },
                                        enabled = pendingRows.isNotEmpty(),
                                        modifier = Modifier
                                            .heightIn(min = 40.dp)
                                            .testTag("pending_select_all"),
                                    ) {
                                        Text(if (allSelected) "取消全选" else "全选")
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = "已选 ${selectedRows.size} / ${pendingRows.size}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("pending_selection_count"),
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            if (selectedRows.isEmpty()) return@OutlinedButton
                                            clipboard.copy(buildPendingPronunciationsCopyText(selectedRows))
                                            exportStatus = "已复制 ${selectedRows.size} 条待补充发音"
                                        },
                                        enabled = selectedRows.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("pending_copy_selected"),
                                    ) {
                                        Text(
                                            text = if (allSelected) "复制全部" else "复制所选",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Button(
                                        onClick = { beginExportCsv() },
                                        enabled = selectedRows.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("pending_export_csv"),
                                    ) {
                                        Text(
                                            text = "导出 CSV",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                exportStatus?.let { message ->
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .testTag("pending_export_status"),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        Text(
                            text = "与搜索页的「发音存疑」筛选同步；存疑标记、读音备注与待补充请求互不影响。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        if (flaggedVisible.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "暂时没有存疑词条",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("issues_empty_state"),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(items = flaggedVisible, key = { it.ownerKey }) { entry ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        tonalElevation = 1.dp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text(
                                                text = entry.displayForm,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            val langLabel = SupportedLanguage.fromTag(entry.language)
                                                ?.displayName ?: entry.language
                                            Text(
                                                text = listOfNotNull(langLabel, entry.reading?.takeIf { r -> r.isNotBlank() })
                                                    .joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = entry.readingNote ?: "尚未填写备注",
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.padding(top = 4.dp),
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
}

@Composable
private fun TasksTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = modifier
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .heightIn(min = 40.dp)
                .padding(horizontal = 6.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PendingRequestCard(
    item: PendingPronunciationRow,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val langLabel = SupportedLanguage.fromTag(item.language)?.displayName ?: item.language
    val missingSource = item.trackExternalUuid != null && item.trackTitle == null
    val sourceLabel = when {
        item.trackExternalUuid != null && item.trackTitle != null -> item.trackTitle
        missingSource -> "原歌曲已删除"
        else -> "无关联歌曲"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("pending_card_${item.requestUuid}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag("pending_item_checkbox_${item.requestUuid}"),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = item.selectedText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("pending_item_text_${item.requestUuid}"),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "$langLabel · $sourceLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (missingSource) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("pending_item_source_${item.requestUuid}"),
                )
                if (!item.contextText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "原句：${item.contextText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("pending_item_context_${item.requestUuid}"),
                    )
                }
            }
        }
    }
}
