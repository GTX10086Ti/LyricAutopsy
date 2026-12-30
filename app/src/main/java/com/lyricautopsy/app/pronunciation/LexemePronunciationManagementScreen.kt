package com.lyricautopsy.app.pronunciation

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.library.formatPronunciationDuration
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LexemePronunciationManagementScreen(
    owner: LexemePronunciationOwner,
    displayForm: String,
    effectiveReading: String?,
    repository: PersonalPronunciationRepository,
    pronunciation: LexemePronunciation?,
    preferences: LexemePronunciationPreferences?,
    resolveDisplayName: (String) -> String,
    onOpenPronunciationLibrary: (String) -> Unit,
    onBack: () -> Unit,
    requestFilePickerOnLaunch: Boolean = false,
    onFilePickerConsumed: () -> Unit = {},
    onPersonalAttachmentsChanged: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var state by remember(owner) { mutableStateOf<PersonalPronunciationManagementState?>(null) }
    var statusMessage by remember(owner) { mutableStateOf<String?>(null) }
    var batchSummary by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<ManagedPersonalAttachmentRow?>(null) }
    var renameDraft by remember(renameTarget) { mutableStateOf(renameTarget?.displayLabel.orEmpty()) }
    var unlinkTarget by remember { mutableStateOf<ManagedPersonalAttachmentRow?>(null) }
    var replaceTargetUuid by remember { mutableStateOf<String?>(null) }
    var speakingUuid by remember { mutableStateOf<String?>(null) }
    var shareDialogOpen by remember { mutableStateOf(false) }
    var shareCandidates by remember { mutableStateOf<List<ShareablePersonalRecordingRow>>(emptyList()) }
    var pendingRows by remember(owner) { mutableStateOf<List<AmbiguousPackRecording>>(emptyList()) }
    var pendingBusy by remember { mutableStateOf(false) }

    suspend fun reload(notifyAvailability: Boolean = false) {
        state = repository.loadManagementState(owner, displayForm, effectiveReading)
        pendingRows = pronunciation?.ambiguousPackRecordings(owner).orEmpty()
        if (notifyAvailability) {
            onPersonalAttachmentsChanged()
        }
    }

    LaunchedEffect(owner) { reload() }

    val multiPicker = rememberLauncherForActivityResult(OpenPersonalAudioDocuments()) { results ->
        if (results.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val batch = repository.importFromUris(
                owner = owner,
                displayForm = displayForm,
                uriStrings = results.map { it.uriString },
                resolveName = resolveDisplayName,
            )
            reload(notifyAvailability = batch.accepted.isNotEmpty())
            when {
                batch.accepted.isNotEmpty() && batch.rejected.isEmpty() ->
                    batchSummary = "已添加 ${batch.accepted.size} 个文件"
                batch.accepted.isNotEmpty() ->
                    batchSummary = "已添加 ${batch.accepted.size} 个，跳过 ${batch.rejected.size} 个"
                else ->
                    statusMessage = batch.rejected.firstOrNull()?.reason ?: "未添加任何文件"
            }
        }
    }

    val replacePicker = rememberLauncherForActivityResult(OpenPersonalAudioDocuments()) { results ->
        val uuid = replaceTargetUuid ?: return@rememberLauncherForActivityResult
        val uri = results.firstOrNull()?.uriString ?: return@rememberLauncherForActivityResult
        replaceTargetUuid = null
        scope.launch {
            when (
                val outcome = repository.replaceAttachment(
                    owner,
                    displayForm,
                    uuid,
                    uri,
                    resolveDisplayName,
                )
            ) {
                is PersonalPronunciationOutcome.Updated -> {
                    reload(notifyAvailability = true)
                    batchSummary = "已替换录音"
                }
                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
            }
        }
    }

    LaunchedEffect(requestFilePickerOnLaunch) {
        if (requestFilePickerOnLaunch) {
            multiPicker.launch(Unit)
            onFilePickerConsumed()
        }
    }

    fun launchAdd() {
        multiPicker.launch(Unit)
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("lexeme_pronunciation_manage_screen"),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "管理发音",
                        modifier = Modifier.testTag("lexeme_pronunciation_manage_title"),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .testTag("lexeme_pronunciation_manage_back")
                            .semantics { contentDescription = "返回" },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            scope.launch {
                                shareCandidates = repository.listShareableRecordings(owner)
                                shareDialogOpen = true
                            }
                        },
                        modifier = Modifier.testTag("lexeme_pronunciation_manage_share"),
                    ) { Text("链接已有") }
                    TextButton(
                        onClick = { launchAdd() },
                        modifier = Modifier.testTag("lexeme_pronunciation_manage_add"),
                    ) { Text("添加文件") }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .testTag("lexeme_pronunciation_manage_scroll"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = buildString {
                    append(displayForm)
                    effectiveReading?.let { append(" · ").append(it) }
                },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_headword"),
            )
            batchSummary?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_batch_summary"),
                )
            }
            statusMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_status"),
                )
            }
            if (pendingRows.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lexeme_pronunciation_manage_pending_section"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "待确认发音",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "读音存在多个可能或尚未标注。确认后仅归入本词条，不改变默认发音。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    pendingRows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = row.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = "${row.sourceLabel} · " +
                                        "${formatPronunciationDuration(row.durationMs)} · 待确认",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(
                                onClick = {
                                    val prefs = preferences ?: return@TextButton
                                    if (pendingBusy) return@TextButton
                                    pendingBusy = true
                                    scope.launch {
                                        prefs.confirmPackRecording(owner, row.recordingUuid, displayForm)
                                        reload(notifyAvailability = true)
                                        pendingBusy = false
                                    }
                                },
                                enabled = preferences != null && !pendingBusy,
                                modifier = Modifier.testTag(
                                    "lexeme_pronunciation_manage_confirm_${row.recordingUuid}",
                                ),
                            ) { Text("确认归属") }
                        }
                    }
                }
            }
            val attachments = state?.attachments.orEmpty()
            if (attachments.isEmpty()) {
                Text(
                    text = "尚未添加个人录音。可导入本地音频文件；取消选择不会改动任何内容。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_empty"),
                )
            }
            attachments.forEachIndexed { index, row ->
                ManagedPersonalAttachmentCard(
                    row = row,
                    index = index,
                    lastIndex = attachments.lastIndex,
                    speaking = speakingUuid == row.recordingUuid,
                    starEnabled = preferences != null,
                    onPreview = {
                        if (pronunciation == null || !row.playable) return@ManagedPersonalAttachmentCard
                        scope.launch {
                            speakingUuid = row.recordingUuid
                            when (val result = pronunciation.play(owner, row.recordingUuid)) {
                                is PronunciationPlayResult.Played -> Unit
                                is PronunciationPlayResult.Failed -> statusMessage = result.reason
                                else -> Unit
                            }
                            speakingUuid = null
                        }
                    },
                    onToggleStar = { starred ->
                        if (preferences == null) return@ManagedPersonalAttachmentCard
                        scope.launch {
                            val outcome = repository.setPreferred(
                                owner,
                                row.recordingUuid,
                                starred,
                                preferences,
                            )
                            when (outcome) {
                                is PersonalPronunciationOutcome.Updated -> reload(notifyAvailability = true)
                                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
                            }
                        }
                    },
                    onMoveUp = {
                        scope.launch {
                            val outcome = repository.moveToPosition(owner, row.recordingUuid, index - 1)
                            when (outcome) {
                                is PersonalPronunciationOutcome.Updated -> reload(notifyAvailability = true)
                                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
                            }
                        }
                    },
                    onMoveDown = {
                        scope.launch {
                            val outcome = repository.moveToPosition(owner, row.recordingUuid, index + 1)
                            when (outcome) {
                                is PersonalPronunciationOutcome.Updated -> reload(notifyAvailability = true)
                                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
                            }
                        }
                    },
                    onRename = {
                        renameTarget = row
                        renameDraft = row.displayLabel
                    },
                    onReplace = {
                        replaceTargetUuid = row.recordingUuid
                        replacePicker.launch(Unit)
                    },
                    onUnlink = { unlinkTarget = row },
                )
            }
            TextButton(
                onClick = { onOpenPronunciationLibrary(owner.language) },
                modifier = Modifier.testTag("lexeme_pronunciation_manage_open_library"),
            ) { Text("管理发音包") }
            Text(
                text = "个人录音仅保存在本机私有目录，不会删除你选择的原始文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("编辑名称") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_rename_field"),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val uuid = target.recordingUuid
                        scope.launch {
                            val outcome = repository.renameLabel(owner, uuid, renameDraft)
                            when (outcome) {
                                is PersonalPronunciationOutcome.Updated -> {
                                    renameTarget = null
                                    reload()
                                }
                                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
                            }
                        }
                    },
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_rename_save"),
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }

    if (shareDialogOpen) {
        AlertDialog(
            onDismissRequest = { shareDialogOpen = false },
            title = { Text("链接已有文件") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (shareCandidates.isEmpty()) {
                        Text(
                            text = "没有其他可链接的个人录音。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("lexeme_pronunciation_manage_share_empty"),
                        )
                    }
                    shareCandidates.forEach { candidate ->
                        TextButton(
                            onClick = {
                                scope.launch {
                                    when (
                                        val outcome = repository.shareExistingRecording(
                                            owner,
                                            displayForm,
                                            candidate.recordingUuid,
                                        )
                                    ) {
                                        is PersonalPronunciationOutcome.Updated -> {
                                            shareDialogOpen = false
                                            reload(notifyAvailability = true)
                                            batchSummary = "已链接 ${candidate.label}"
                                        }
                                        is PersonalPronunciationOutcome.Failed ->
                                            statusMessage = outcome.reason
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lexeme_pronunciation_manage_share_pick_${candidate.recordingUuid}"),
                        ) {
                            val meta = buildString {
                                append(candidate.label)
                                append(" · ")
                                append(formatPronunciationDuration(candidate.durationMs))
                                if (candidate.linkCount > 0) append(" · 已用于 ${candidate.linkCount} 处")
                            }
                            Text(meta)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { shareDialogOpen = false },
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_share_cancel"),
                ) { Text("关闭") }
            },
        )
    }

    unlinkTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { unlinkTarget = null },
            title = { Text("解除绑定") },
            text = {
                Text(
                    if (target.sharedWithOtherTargets) {
                        "仅解除本词条与此录音的关联，其他词条仍可播放原文件。"
                    } else {
                        "解除绑定后，若没有其他词条使用，将清理本机副本。"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val outcome = repository.unlink(owner, target.recordingUuid)
                            when (outcome) {
                                is PersonalPronunciationOutcome.Updated -> {
                                    unlinkTarget = null
                                    reload(notifyAvailability = true)
                                }
                                is PersonalPronunciationOutcome.Failed -> statusMessage = outcome.reason
                            }
                        }
                    },
                    modifier = Modifier.testTag("lexeme_pronunciation_manage_unlink_confirm"),
                ) { Text("解除绑定") }
            },
            dismissButton = {
                TextButton(onClick = { unlinkTarget = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ManagedPersonalAttachmentCard(
    row: ManagedPersonalAttachmentRow,
    index: Int,
    lastIndex: Int,
    speaking: Boolean,
    starEnabled: Boolean,
    onPreview: () -> Unit,
    onToggleStar: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onReplace: () -> Unit,
    onUnlink: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_pronunciation_manage_row_${row.recordingUuid}"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = row.displayLabel, style = MaterialTheme.typography.bodyLarge)
                val meta = buildString {
                    append("个人录音")
                    append(" · ")
                    append(formatPronunciationDuration(row.durationMs))
                    if (!row.playable) append(" · 不可用")
                    if (row.sharedWithOtherTargets) append(" · 已共享")
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!row.playable) {
                    Text(
                        text = "音频未随备份还原；可在「替换」中重新选择对应文件，或重新导入兼容发音包。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_pronunciation_manage_missing_guidance"),
                    )
                }
                if (speaking) {
                    Text(
                        text = "试听中",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            TextButton(
                onClick = onPreview,
                enabled = row.playable,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_preview_${row.recordingUuid}"),
            ) { Text("试听") }
            IconButton(
                onClick = { if (starEnabled) onToggleStar(!row.preferred) },
                enabled = starEnabled && row.playable,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_star_${row.recordingUuid}"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Star,
                    contentDescription = if (row.preferred) "取消默认" else "设为默认",
                    tint = if (row.preferred) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
            TextButton(
                onClick = onMoveUp,
                enabled = index > 0,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_up_${row.recordingUuid}"),
            ) { Text("上移") }
            TextButton(
                onClick = onMoveDown,
                enabled = index < lastIndex,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_down_${row.recordingUuid}"),
            ) { Text("下移") }
            TextButton(
                onClick = onRename,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_rename_${row.recordingUuid}"),
            ) { Text("改名") }
            TextButton(
                onClick = onReplace,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_replace_${row.recordingUuid}"),
            ) { Text("替换") }
            TextButton(
                onClick = onUnlink,
                modifier = Modifier.testTag("lexeme_pronunciation_manage_unlink_${row.recordingUuid}"),
            ) { Text("解除") }
        }
    }
}