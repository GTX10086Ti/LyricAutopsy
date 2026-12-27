package com.lyricautopsy.app.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentApplyOutcome
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentPreview
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentPreviewOutcome
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentRepository
import com.lyricautopsy.app.lexicon.RecognitionDefaultOutcome
import com.lyricautopsy.app.lexicon.ReassignmentPeer
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.ui.SystemBottomSafeBox
import kotlinx.coroutines.launch

private fun languageLabel(language: String): String = if (language == "ja") "日语" else "英语"

private fun readingLabel(peer: ReassignmentPeer): String =
    peer.effectiveReading?.takeIf { it.isNotBlank() } ?: "暂无读音"

/**
 * Ticket 08 · Storyboard A scene 4 · Stories 5, 31–33 · Check 22.
 *
 * Previews one exact occurrence (song, version, line and half-open UTF-16
 * range) before any write. The learner may switch between the line's occurrence
 * targets, choose one same-language, same-headword peer, create a new peer, or
 * open the separate future-recognition default control. Cancel, back and a
 * stale or ambiguous preview write nothing.
 */
@Composable
internal fun OccurrenceReassignmentDialog(
    trackId: Long,
    versionUuid: String?,
    initialOccurrenceId: Long,
    source: OccurrenceReassignmentRepository,
    lexemeLibraryRepository: LexemeLibraryRepository?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var selectedOccurrenceId by remember(trackId, initialOccurrenceId) {
        mutableStateOf(initialOccurrenceId)
    }
    var reloadToken by remember(trackId) { mutableStateOf(0) }
    var outcome by remember(trackId) {
        mutableStateOf<OccurrenceReassignmentPreviewOutcome?>(null)
    }
    var selectedPeerId by remember(trackId) { mutableStateOf<Long?>(null) }
    var pendingSelectPeerId by remember(trackId) { mutableStateOf<Long?>(null) }
    var showConfirm by remember(trackId) { mutableStateOf(false) }
    var showDefaultSheet by remember(trackId) { mutableStateOf(false) }
    var defaultSheetStatus by remember(trackId) { mutableStateOf<String?>(null) }
    var showCreatePeer by remember(trackId) { mutableStateOf(false) }
    var peerReading by remember(trackId) { mutableStateOf("") }
    var peerMeaning by remember(trackId) { mutableStateOf("") }
    var peerCue by remember(trackId) { mutableStateOf("") }
    var peerJoinScope by remember(trackId) { mutableStateOf(true) }
    var peerError by remember(trackId) { mutableStateOf<String?>(null) }
    var busy by remember(trackId) { mutableStateOf(false) }
    var statusMessage by remember(trackId) { mutableStateOf<String?>(null) }

    LaunchedEffect(source, trackId, versionUuid, selectedOccurrenceId, reloadToken) {
        outcome = null
        val loaded = runCatching {
            source.preview(trackId, versionUuid, selectedOccurrenceId)
        }.getOrElse { error ->
            OccurrenceReassignmentPreviewOutcome.Unavailable(
                "无法读取更换关联预览：${error.message ?: "本机数据不可用"}",
            )
        }
        outcome = loaded
        if (loaded is OccurrenceReassignmentPreviewOutcome.Ready) {
            val eligible = loaded.preview.peers.map { it.lexemeId }.toSet()
            val requested = pendingSelectPeerId ?: selectedPeerId
            selectedPeerId = requested?.takeIf { it in eligible }
            pendingSelectPeerId = null
        } else {
            selectedPeerId = null
            pendingSelectPeerId = null
        }
    }

    val preview = (outcome as? OccurrenceReassignmentPreviewOutcome.Ready)?.preview
    val selectedPeer = preview?.peers?.firstOrNull { it.lexemeId == selectedPeerId }
    val selectedTargetIndex = preview?.occurrenceTargets
        ?.indexOfFirst { it.occurrenceId == preview.occurrenceId }
        ?.takeIf { it >= 0 }
        ?: 0

    fun selectTarget(occurrenceId: Long) {
        if (busy || occurrenceId == selectedOccurrenceId) return
        selectedOccurrenceId = occurrenceId
        selectedPeerId = null
        pendingSelectPeerId = null
        statusMessage = null
    }

    fun applyReassignment() {
        val current = preview ?: return
        val targetId = selectedPeerId ?: return
        if (busy) return
        busy = true
        scope.launch {
            val result = runCatching { source.apply(current, targetId) }.getOrElse { error ->
                OccurrenceReassignmentApplyOutcome.Failed(
                    "更换关联失败，未修改任何内容：${error.message ?: "未知错误"}",
                )
            }
            busy = false
            showConfirm = false
            when (result) {
                is OccurrenceReassignmentApplyOutcome.Applied -> {
                    statusMessage = "只更新了第 ${selectedTargetIndex + 1} 处"
                    selectedPeerId = null
                    reloadToken += 1
                }
                is OccurrenceReassignmentApplyOutcome.Stale -> {
                    statusMessage = result.message
                    reloadToken += 1
                }
                is OccurrenceReassignmentApplyOutcome.Failed -> statusMessage = result.message
            }
        }
    }

    fun applyDefault(targetLexemeId: Long) {
        val current = preview ?: return
        if (busy) return
        busy = true
        scope.launch {
            val result = runCatching {
                source.changeRecognitionDefault(
                    language = current.language,
                    normalizedForm = current.normalizedForm,
                    expectedCurrentExternalUuid = current.currentDefaultExternalUuid,
                    targetLexemeId = targetLexemeId,
                )
            }.getOrElse { error ->
                RecognitionDefaultOutcome.Failed(
                    "更改默认匹配词条失败，未修改任何内容：${error.message ?: "未知错误"}",
                )
            }
            busy = false
            when (result) {
                is RecognitionDefaultOutcome.Applied -> {
                    showDefaultSheet = false
                    defaultSheetStatus = null
                    statusMessage = "新歌词默认匹配已更新"
                    reloadToken += 1
                }
                is RecognitionDefaultOutcome.Stale -> defaultSheetStatus = result.message
                is RecognitionDefaultOutcome.Failed -> defaultSheetStatus = result.message
            }
        }
    }

    fun createPeer() {
        val current = preview ?: return
        val repository = lexemeLibraryRepository ?: return
        if (busy) return
        busy = true
        peerError = null
        scope.launch {
            val draft = NewLexemeDraft(
                language = current.language,
                headword = current.normalizedForm,
                meaning = peerMeaning,
                writtenReading = peerReading,
                recallCue = peerCue,
                includeInStudyScope = peerJoinScope,
            )
            val result = runCatching { repository.create(draft) }.getOrElse { error ->
                LexemeCreationOutcome.Failed(
                    "保存词条失败，未写入任何更改：${error.message ?: "未知错误"}",
                )
            }
            busy = false
            when (result) {
                is LexemeCreationOutcome.Created -> {
                    showCreatePeer = false
                    peerReading = ""
                    peerMeaning = ""
                    peerCue = ""
                    peerJoinScope = true
                    pendingSelectPeerId = result.lexemeId
                    selectedPeerId = result.lexemeId
                    statusMessage = "已新建同名词条"
                    reloadToken += 1
                }
                is LexemeCreationOutcome.Invalid -> {
                    peerError = result.validation.languageError
                        ?: result.validation.headwordError
                        ?: "请检查词条内容。"
                }
                is LexemeCreationOutcome.Failed -> peerError = result.reason
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .testTag("reassignment_screen"),
        ) {
            SystemBottomSafeBox {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TextButton(
                        onClick = { if (!busy) onDismiss() },
                        enabled = !busy,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reassignment_back"),
                    ) {
                        Text("返回")
                    }
                    Text(
                        text = "更换关联词条",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("reassignment_title")
                            .semantics { heading() },
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("reassignment_body"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    when (val current = outcome) {
                        null -> Text(
                            text = "正在读取出现位置…",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("reassignment_loading"),
                        )
                        is OccurrenceReassignmentPreviewOutcome.Rejected -> Text(
                            text = current.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("reassignment_rejected"),
                        )
                        is OccurrenceReassignmentPreviewOutcome.Unavailable -> Text(
                            text = current.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("reassignment_unavailable"),
                        )
                        is OccurrenceReassignmentPreviewOutcome.Ready ->
                            ReassignmentPreviewBody(
                                preview = current.preview,
                                selectedPeerId = selectedPeerId,
                                selectedTargetIndex = selectedTargetIndex,
                                busy = busy,
                                statusMessage = statusMessage,
                                canCreatePeer = lexemeLibraryRepository != null,
                                onSelectTarget = ::selectTarget,
                                onSelectPeer = { peerId ->
                                    if (!busy) {
                                        selectedPeerId = peerId
                                        statusMessage = null
                                    }
                                },
                                onOpenDefaultSheet = {
                                    if (!busy) {
                                        defaultSheetStatus = null
                                        showDefaultSheet = true
                                    }
                                },
                                onOpenCreatePeer = {
                                    if (!busy) {
                                        peerError = null
                                        showCreatePeer = true
                                    }
                                },
                            )
                    }
                }
                Button(
                    onClick = { showConfirm = true },
                    enabled = preview != null && selectedPeer != null && !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .heightIn(min = 48.dp)
                        .testTag("reassignment_confirm"),
                ) {
                    Text("确认更换")
                }
            }
            }
        }
    }

    if (showConfirm && preview != null && selectedPeer != null) {
        Dialog(
            onDismissRequest = { if (!busy) showConfirm = false },
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "确认更换关联",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("reassignment_confirm_title"),
                    )
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Text(
                            text = "第 ${selectedTargetIndex + 1} 处 · ${preview.normalizedForm} " +
                                "${readingLabel(preview.current)}　→　${readingLabel(selectedPeer)}",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(12.dp)
                                .testTag("reassignment_confirm_summary"),
                        )
                    }
                    Text(
                        text = "仅更改这一处，保留歌词时间和精听片段。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("reassignment_confirm_note"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { if (!busy) showConfirm = false },
                            enabled = !busy,
                            modifier = Modifier.testTag("reassignment_confirm_cancel"),
                        ) {
                            Text("取消")
                        }
                        Button(
                            onClick = { applyReassignment() },
                            enabled = !busy,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("reassignment_confirm_apply"),
                        ) {
                            Text(if (busy) "正在保存…" else "确认关联")
                        }
                    }
                }
            }
        }
    }

    if (showDefaultSheet && preview != null) {
        Dialog(
            onDismissRequest = { if (!busy) showDefaultSheet = false },
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "默认匹配词条",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.testTag("default_match_title"),
                        )
                        TextButton(
                            onClick = { if (!busy) showDefaultSheet = false },
                            enabled = !busy,
                            modifier = Modifier.testTag("default_match_cancel"),
                        ) {
                            Text("取消")
                        }
                    }
                    Text(
                        text = "只影响未来识别，不改动既有歌词。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("default_match_hint"),
                    )
                    Text(
                        text = "当前默认：${preview.currentDefaultPeer.normalizedForm} · " +
                            readingLabel(preview.currentDefaultPeer),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("default_match_current"),
                    )
                    preview.allGroupPeers.forEach { peer ->
                        val isDefault = peer.lexemeId == preview.currentDefaultLexemeId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = isDefault,
                                    enabled = !busy,
                                    role = Role.RadioButton,
                                    onClick = {
                                        if (isDefault) {
                                            defaultSheetStatus = "所选词条已经是当前默认。"
                                        } else {
                                            applyDefault(peer.lexemeId)
                                        }
                                    },
                                )
                                .padding(vertical = 8.dp)
                                .testTag("default_match_${peer.lexemeId}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (isDefault) "✓" else "○",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "${peer.normalizedForm} · ${readingLabel(peer)}",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isDefault) FontWeight.Bold else FontWeight.Normal,
                                )
                                Text(
                                    text = peer.meaning ?: "暂无释义",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    defaultSheetStatus?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("default_match_status"),
                        )
                    }
                }
            }
        }
    }

    if (showCreatePeer && preview != null && lexemeLibraryRepository != null) {
        Dialog(
            onDismissRequest = { if (!busy) showCreatePeer = false },
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "新建同名词条",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.testTag("new_peer_title"),
                        )
                        TextButton(
                            onClick = { if (!busy) showCreatePeer = false },
                            enabled = !busy,
                            modifier = Modifier.testTag("new_peer_cancel"),
                        ) {
                            Text("取消")
                        }
                    }
                    Text(
                        text = "${languageLabel(preview.language)} · 词头：${preview.normalizedForm}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("new_peer_fixed"),
                    )
                    OutlinedTextField(
                        value = peerReading,
                        onValueChange = {
                            peerReading = it
                            peerError = null
                        },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("默认读音") },
                        placeholder = { Text("可稍后补充") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("new_peer_reading"),
                    )
                    OutlinedTextField(
                        value = peerMeaning,
                        onValueChange = {
                            peerMeaning = it
                            peerError = null
                        },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("释义") },
                        placeholder = { Text("可稍后补充") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("new_peer_meaning"),
                    )
                    OutlinedTextField(
                        value = peerCue,
                        onValueChange = {
                            peerCue = it
                            peerError = null
                        },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text("区分提示") },
                        placeholder = { Text("仅用于区分同名词条") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("new_peer_cue"),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = peerJoinScope,
                                enabled = !busy,
                                role = Role.Checkbox,
                                onValueChange = { peerJoinScope = it },
                            )
                            .testTag("new_peer_scope"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(
                            checked = peerJoinScope,
                            onCheckedChange = null,
                            enabled = !busy,
                        )
                        Text("加入学习范围", style = MaterialTheme.typography.bodyLarge)
                    }
                    peerError?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("new_peer_error"),
                        )
                    }
                    Button(
                        onClick = { createPeer() },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("new_peer_save"),
                    ) {
                        Text(if (busy) "正在保存…" else "保存词条")
                    }
                }
            }
        }
    }
}

@Composable
private fun ReassignmentPreviewBody(
    preview: OccurrenceReassignmentPreview,
    selectedPeerId: Long?,
    selectedTargetIndex: Int,
    busy: Boolean,
    statusMessage: String?,
    canCreatePeer: Boolean,
    onSelectTarget: (Long) -> Unit,
    onSelectPeer: (Long) -> Unit,
    onOpenDefaultSheet: () -> Unit,
    onOpenCreatePeer: () -> Unit,
) {
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val otherTargetStyle = SpanStyle(
        background = MaterialTheme.colorScheme.secondaryContainer,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
    )
    val position = preview.position
    val highlightedLine = remember(
        preview.lineText,
        preview.occurrenceTargets,
        preview.occurrenceId,
        highlightStyle,
        otherTargetStyle,
    ) {
        val lineText = preview.lineText.ifBlank { "（空行）" }
        buildAnnotatedString {
            append(lineText)
            preview.occurrenceTargets.forEach { target ->
                val style = if (target.occurrenceId == preview.occurrenceId) {
                    highlightStyle
                } else {
                    otherTargetStyle
                }
                validHighlightRanges(
                    lineText,
                    listOf(LexemeHighlightSpan(target.utf16Start, target.utf16End)),
                ).forEach { range ->
                    addStyle(style, range.first, range.last + 1)
                }
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "歌词中的出现位置",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .weight(1f)
                .testTag("reassignment_position_section"),
        )
        Text(
            text = languageLabel(preview.language),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reassignment_language"),
        )
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("reassignment_position_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = highlightedLine,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("reassignment_line_text"),
            )
            preview.translationText?.trim()?.takeIf { it.isNotEmpty() }?.let { translation ->
                Text(
                    text = translation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reassignment_line_translation"),
                )
            }
            Text(
                text = "第 ${preview.lineOrder} 句 · 偏移 ${position.utf16Start}–${position.utf16End} · " +
                    "「${position.surface}」",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("reassignment_target_context"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                preview.occurrenceTargets.forEachIndexed { index, target ->
                    StudyChoiceChip(
                        label = "第 ${index + 1} 处 · ${target.currentReading ?: "暂无读音"}",
                        selected = target.occurrenceId == preview.occurrenceId,
                        onClick = { onSelectTarget(target.occurrenceId) },
                        enabled = !busy,
                        modifier = Modifier
                            .testTag("reassignment_target_${target.occurrenceId}")
                            .semantics {
                                contentDescription = "第 ${index + 1} 处，第 ${target.lineOrder} 句，" +
                                    "偏移 ${target.utf16Start}–${target.utf16End}，${target.surface}"
                            },
                    )
                }
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "仅修改第 ${selectedTargetIndex + 1} 处",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "原关联 · ${readingLabel(preview.current)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reassignment_original_link"),
        )
    }
    if (preview.peers.isEmpty()) {
        Text(
            text = "暂无其他同名词条，可新建同名词条后选择。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("reassignment_no_peers"),
        )
    }
    preview.peers.forEach { peer ->
        val selected = peer.lexemeId == selectedPeerId
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    enabled = !busy,
                    role = Role.RadioButton,
                    onClick = { onSelectPeer(peer.lexemeId) },
                )
                .testTag("reassignment_peer_${peer.lexemeId}")
                .semantics {
                    contentDescription = "选择词条 ${peer.normalizedForm} ${readingLabel(peer)}"
                },
            colors = if (selected) {
                CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                )
            } else {
                CardDefaults.cardColors()
            },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (selected) "✓" else "○",
                    style = MaterialTheme.typography.titleMedium,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "${peer.normalizedForm}　${readingLabel(peer)}",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = peer.meaning ?: "暂无释义",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (peer.learnerCreated) {
                    Text(
                        text = "自建词条",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
    if (canCreatePeer) {
        TextButton(
            onClick = onOpenCreatePeer,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("reassignment_new_peer"),
        ) {
            Text("＋ 新建同名词条")
        }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !busy, onClick = onOpenDefaultSheet)
            .testTag("reassignment_default_match"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "新歌词默认匹配 · ${readingLabel(preview.currentDefaultPeer)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "不会改变已有的歌词位置",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = "›",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    statusMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("reassignment_status"),
        )
    }
}
