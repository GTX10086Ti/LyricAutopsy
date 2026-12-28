package com.lyricautopsy.app.library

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
import androidx.compose.material3.ButtonDefaults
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
import com.lyricautopsy.app.lexicon.DeletionAudioImpact
import com.lyricautopsy.app.lexicon.DeletionClipImpact
import com.lyricautopsy.app.lexicon.DeletionOccurrenceImpact
import com.lyricautopsy.app.lexicon.DeletionPersonalImpact
import com.lyricautopsy.app.lexicon.DeletionSongImpact
import com.lyricautopsy.app.lexicon.LexemeDeletionApplyOutcome
import com.lyricautopsy.app.lexicon.LexemeDeletionLinkPlan
import com.lyricautopsy.app.lexicon.LexemeDeletionPolicy
import com.lyricautopsy.app.lexicon.LexemeDeletionPreview
import com.lyricautopsy.app.lexicon.LexemeDeletionPreviewOutcome
import com.lyricautopsy.app.lexicon.LexemeDeletionRepository
import com.lyricautopsy.app.lexicon.LexemeDeletionRequest
import com.lyricautopsy.app.lexicon.ReassignmentPeer
import com.lyricautopsy.app.ui.SystemBottomSafeBox
import kotlinx.coroutines.launch

private enum class DeletionLinkKind { UNLINK, REASSIGN }

private enum class CreatePeerPurpose { SUCCESSOR, REASSIGN }

private fun deletionLanguageLabel(language: String): String = if (language == "ja") "日语" else "英语"

private fun deletionReadingLabel(peer: ReassignmentPeer): String =
    peer.effectiveReading?.takeIf { it.isNotBlank() } ?: "暂无读音"

private fun deletionPeerLabel(normalizedForm: String, peer: ReassignmentPeer): String =
    "$normalizedForm · ${deletionReadingLabel(peer)}"

private fun familiarityLabel(key: String): String = when (key) {
    "LEARNING" -> "学习中"
    "KNOWN" -> "已掌握"
    "UNKNOWN" -> "未知"
    else -> key
}

private fun preferenceLabel(key: String?): String = when (key) {
    "FORCE" -> "强制学习"
    "IGNORE" -> "忽略"
    else -> "跟随分组"
}

private fun correctionFieldLabel(field: String): String = when (field) {
    "MEANING" -> "释义"
    "IPA" -> "IPA"
    "READING" -> "读音"
    else -> field
}

private fun audioKindLabel(kind: String): String = when (kind) {
    "PERSONAL" -> "个人文件"
    "CONFIRMED" -> "已确认录音"
    "AUTO_STAR" -> "星标录音"
    else -> kind
}

private fun personalSummary(personal: DeletionPersonalImpact): String = buildList {
    personal.note?.let { add("笔记") }
    personal.familiarity?.let { add("熟悉度") }
    if (personal.hidden) add("列表隐藏")
    if (personal.corrections.isNotEmpty()) add("纠正 ${personal.corrections.size} 项")
    if (personal.tags.isNotEmpty()) add("标签 ${personal.tags.size} 个")
    add("学习偏好")
    if (personal.pronunciationFlagged) add("发音存疑")
    if (personal.readingNote != null) add("读音备注")
    if (personal.pendingRequestCount > 0) add("待补充发音 ${personal.pendingRequestCount} 条")
}.joinToString("、")

/**
 * Ticket 09 · Stories 32, 34–36 · Checks 23, 39.
 *
 * Full-screen deletion preview. It shows every affected song/version,
 * occurrence, practice clip, personal annotation, review history and audio
 * link before any write. The learner explicitly chooses to reassign all links
 * to a peer or unlink them all, picks a required default successor when needed
 * (independently of moving links), and confirms a destructive summary. Cancel
 * writes nothing; a stale impact reloads instead of applying.
 */
@Composable
internal fun LexemeDeletionDialog(
    lexemeId: Long,
    source: LexemeDeletionRepository,
    lexemeLibraryRepository: LexemeLibraryRepository?,
    onDismiss: () -> Unit,
    onDeleted: (LexemeDeletionApplyOutcome.Deleted) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var reloadToken by remember(lexemeId) { mutableStateOf(0) }
    var outcome by remember(lexemeId) { mutableStateOf<LexemeDeletionPreviewOutcome?>(null) }
    var selectedSuccessorId by remember(lexemeId) { mutableStateOf<Long?>(null) }
    var pendingSuccessorId by remember(lexemeId) { mutableStateOf<Long?>(null) }
    var linkKind by remember(lexemeId) { mutableStateOf<DeletionLinkKind?>(null) }
    var reassignTargetId by remember(lexemeId) { mutableStateOf<Long?>(null) }
    var pendingReassignTargetId by remember(lexemeId) { mutableStateOf<Long?>(null) }
    var showConfirm by remember(lexemeId) { mutableStateOf(false) }
    var showCreatePeer by remember(lexemeId) { mutableStateOf(false) }
    var createPeerPurpose by remember(lexemeId) { mutableStateOf(CreatePeerPurpose.SUCCESSOR) }
    var peerReading by remember(lexemeId) { mutableStateOf("") }
    var peerMeaning by remember(lexemeId) { mutableStateOf("") }
    var peerCue by remember(lexemeId) { mutableStateOf("") }
    var peerJoinScope by remember(lexemeId) { mutableStateOf(true) }
    var peerError by remember(lexemeId) { mutableStateOf<String?>(null) }
    var busy by remember(lexemeId) { mutableStateOf(false) }
    var statusMessage by remember(lexemeId) { mutableStateOf<String?>(null) }

    LaunchedEffect(source, lexemeId, reloadToken) {
        outcome = null
        val loaded = runCatching { source.preview(lexemeId) }.getOrElse { error ->
            LexemeDeletionPreviewOutcome.Unavailable(
                "无法读取删除预览：${error.message ?: "本机数据不可用"}",
            )
        }
        outcome = loaded
        if (loaded is LexemeDeletionPreviewOutcome.Ready) {
            val preview = loaded.preview
            val peerIds = preview.peers.map { it.lexemeId }.toSet()
            val pendingSuccessor = pendingSuccessorId
            if (pendingSuccessor != null) {
                if (pendingSuccessor in peerIds) selectedSuccessorId = pendingSuccessor
                pendingSuccessorId = null
            } else {
                selectedSuccessorId = selectedSuccessorId?.takeIf { it in peerIds }
            }
            val pendingReassign = pendingReassignTargetId
            if (pendingReassign != null) {
                if (pendingReassign in peerIds) {
                    linkKind = DeletionLinkKind.REASSIGN
                    reassignTargetId = pendingReassign
                }
                pendingReassignTargetId = null
            }
            if (preview.occurrences.isEmpty()) {
                linkKind = null
                reassignTargetId = null
            } else if (linkKind == DeletionLinkKind.REASSIGN) {
                reassignTargetId = reassignTargetId?.takeIf { it in peerIds }
            } else if (linkKind == DeletionLinkKind.UNLINK) {
                reassignTargetId = null
            }
        } else {
            selectedSuccessorId = null
            pendingSuccessorId = null
            linkKind = null
            reassignTargetId = null
            pendingReassignTargetId = null
        }
    }

    val preview = (outcome as? LexemeDeletionPreviewOutcome.Ready)?.preview
    val successorPeer = preview?.peers?.firstOrNull { it.lexemeId == selectedSuccessorId }
    val reassignPeer = preview?.peers?.firstOrNull { it.lexemeId == reassignTargetId }
    val candidatePlan: LexemeDeletionLinkPlan? = when {
        preview == null -> null
        preview.occurrences.isEmpty() -> LexemeDeletionLinkPlan.UnlinkAll
        linkKind == DeletionLinkKind.UNLINK -> LexemeDeletionLinkPlan.UnlinkAll
        linkKind == DeletionLinkKind.REASSIGN && reassignTargetId != null ->
            LexemeDeletionLinkPlan.ReassignAll(reassignTargetId!!)
        else -> null
    }
    val candidateSuccessorId = if (preview?.requiresSuccessor == true) selectedSuccessorId else null
    val requestValid = preview != null && candidatePlan != null &&
        LexemeDeletionPolicy.validateRequest(
            preview,
            candidatePlan,
            candidateSuccessorId,
        ) is LexemeDeletionPolicy.RequestValidation.Valid
    val commitLabel = when {
        preview == null -> "删除自建词条"
        preview.occurrences.isEmpty() -> "删除自建词条"
        linkKind == DeletionLinkKind.UNLINK -> "解除全部歌词关联并删除"
        linkKind == DeletionLinkKind.REASSIGN && reassignPeer != null -> {
            val peerLabel = deletionReadingLabel(reassignPeer)
            "改关联到「$peerLabel」并删除"
        }
        else -> "删除自建词条"
    }

    fun performDeletion() {
        val current = preview ?: return
        val plan = candidatePlan ?: return
        if (busy) return
        busy = true
        statusMessage = null
        scope.launch {
            val result = runCatching {
                source.delete(
                    LexemeDeletionRequest(
                        preview = current,
                        linkPlan = plan,
                        successorLexemeId = candidateSuccessorId,
                    ),
                )
            }.getOrElse { error ->
                LexemeDeletionApplyOutcome.Failed(
                    "删除自建词条失败，未删除任何内容：${error.message ?: "未知错误"}",
                )
            }
            busy = false
            showConfirm = false
            when (result) {
                is LexemeDeletionApplyOutcome.Deleted -> onDeleted(result)
                is LexemeDeletionApplyOutcome.Stale -> {
                    statusMessage = result.message
                    reloadToken += 1
                }
                is LexemeDeletionApplyOutcome.Rejected -> statusMessage = result.message
                is LexemeDeletionApplyOutcome.Failed -> statusMessage = result.message
            }
        }
    }

    fun openCreatePeer(purpose: CreatePeerPurpose) {
        if (busy) return
        createPeerPurpose = purpose
        peerReading = ""
        peerMeaning = ""
        peerCue = ""
        peerJoinScope = true
        peerError = null
        showCreatePeer = true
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
                    if (createPeerPurpose == CreatePeerPurpose.SUCCESSOR) {
                        pendingSuccessorId = result.lexemeId
                        selectedSuccessorId = result.lexemeId
                    } else {
                        pendingReassignTargetId = result.lexemeId
                        reassignTargetId = result.lexemeId
                        linkKind = DeletionLinkKind.REASSIGN
                    }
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
                .testTag("deletion_screen"),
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
                                .testTag("deletion_back"),
                        ) {
                            Text("返回")
                        }
                        Text(
                            text = "删除自建词条",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("deletion_title")
                                .semantics { heading() },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .testTag("deletion_body"),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when (val current = outcome) {
                            null -> Text(
                                text = "正在读取删除影响…",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("deletion_loading"),
                            )
                            is LexemeDeletionPreviewOutcome.Rejected -> Text(
                                text = current.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("deletion_rejected"),
                            )
                            is LexemeDeletionPreviewOutcome.Unavailable -> Text(
                                text = current.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("deletion_unavailable"),
                            )
                            is LexemeDeletionPreviewOutcome.Ready -> DeletionPreviewBody(
                                preview = current.preview,
                                selectedSuccessorId = selectedSuccessorId,
                                linkKind = linkKind,
                                reassignTargetId = reassignTargetId,
                                busy = busy,
                                statusMessage = statusMessage,
                                canCreatePeer = lexemeLibraryRepository != null,
                                onSelectSuccessor = { peerId ->
                                    if (!busy) {
                                        selectedSuccessorId = peerId
                                        statusMessage = null
                                    }
                                },
                                onSelectLinkKind = { kind ->
                                    if (!busy) {
                                        linkKind = kind
                                        if (kind == DeletionLinkKind.UNLINK) {
                                            reassignTargetId = null
                                        }
                                        statusMessage = null
                                    }
                                },
                                onSelectReassignTarget = { peerId ->
                                    if (!busy) {
                                        linkKind = DeletionLinkKind.REASSIGN
                                        reassignTargetId = peerId
                                        statusMessage = null
                                    }
                                },
                                onCreateSuccessor = { openCreatePeer(CreatePeerPurpose.SUCCESSOR) },
                                onCreateReassignPeer = { openCreatePeer(CreatePeerPurpose.REASSIGN) },
                            )
                        }
                    }
                    Button(
                        onClick = { if (requestValid && !busy) showConfirm = true },
                        enabled = requestValid && !busy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .heightIn(min = 48.dp)
                            .testTag("deletion_commit"),
                    ) {
                        Text(commitLabel)
                    }
                }
            }
        }
    }

    if (showConfirm && preview != null && candidatePlan != null) {
        val plan = candidatePlan
        Dialog(
            onDismissRequest = { if (!busy) showConfirm = false },
        ) {
            Card(
                Modifier
                    .fillMaxWidth()
                    .testTag("deletion_confirm_dialog"),
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "确认删除自建词条",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("deletion_confirm_title"),
                    )
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "${preview.displayForm} · ${
                                    deletionReadingLabel(
                                        ReassignmentPeer(
                                            lexemeId = preview.lexemeId,
                                            externalUuid = preview.externalUuid,
                                            displayForm = preview.displayForm,
                                            normalizedForm = preview.normalizedForm,
                                            language = preview.language,
                                            reading = preview.reading,
                                            ipa = preview.ipa,
                                            meaning = preview.meaning,
                                            learnerCreated = preview.learnerCreated,
                                            isRecognitionDefault = preview.isRecognitionDefault,
                                        ),
                                    )
                                }",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("deletion_confirm_summary"),
                            )
                            Text(
                                text = "受影响歌词位置：${preview.occurrences.size} 处" +
                                    "（当前版本 ${preview.activeOccurrenceCount} · " +
                                    "非当前版本 ${preview.inactiveOccurrenceCount}）",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("deletion_confirm_occurrences"),
                            )
                            Text(
                                text = when (plan) {
                                    LexemeDeletionLinkPlan.UnlinkAll -> if (
                                        preview.occurrences.isEmpty()
                                    ) {
                                        "没有歌词关联；将直接删除词条。"
                                    } else {
                                        "解除全部歌词关联；原句、翻译、时间与精听片段保留。"
                                    }
                                    is LexemeDeletionLinkPlan.ReassignAll ->
                                        "全部歌词关联改到「${
                                            deletionPeerLabel(
                                                preview.normalizedForm,
                                                reassignPeer ?: preview.peers.firstOrNull {
                                                    it.lexemeId == plan.targetLexemeId
                                                } ?: preview.peers.first(),
                                            )
                                        }」；原位置、时间与精听片段保留。"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("deletion_confirm_plan"),
                            )
                            Text(
                                text = when {
                                    preview.requiresSuccessor -> {
                                        val successor = successorPeer
                                        "默认匹配词条转移给「${
                                            if (successor != null) {
                                                deletionPeerLabel(preview.normalizedForm, successor)
                                            } else {
                                                "所选继任者"
                                            }
                                        }」。"
                                    }
                                    preview.isRecognitionDefault ->
                                        "删除后该词头不再保留默认匹配词条。"
                                    else -> "当前默认匹配词条保持不变。"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("deletion_confirm_default"),
                            )
                            Text(
                                text = "个人数据（${personalSummary(preview.personal)}）、" +
                                    "复习历史 ${preview.history.reviewEventCount} 次与音频关联随词条删除。",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("deletion_confirm_personal"),
                            )
                        }
                    }
                    Text(
                        text = "此操作不可撤销；已安装发音包与其他词条的数据不受影响。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("deletion_confirm_note"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { if (!busy) showConfirm = false },
                            enabled = !busy,
                            modifier = Modifier.testTag("deletion_confirm_cancel"),
                        ) {
                            Text("取消")
                        }
                        Button(
                            onClick = { performDeletion() },
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("deletion_confirm_apply"),
                        ) {
                            Text(if (busy) "正在删除…" else "确认删除")
                        }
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
                            modifier = Modifier.testTag("deletion_new_peer_title"),
                        )
                        TextButton(
                            onClick = { if (!busy) showCreatePeer = false },
                            enabled = !busy,
                            modifier = Modifier.testTag("deletion_new_peer_cancel"),
                        ) {
                            Text("取消")
                        }
                    }
                    Text(
                        text = "${deletionLanguageLabel(preview.language)} · 词头：${preview.normalizedForm}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("deletion_new_peer_fixed"),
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
                            .testTag("deletion_new_peer_reading"),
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
                            .testTag("deletion_new_peer_meaning"),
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
                            .testTag("deletion_new_peer_cue"),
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
                            .testTag("deletion_new_peer_scope"),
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
                            modifier = Modifier.testTag("deletion_new_peer_error"),
                        )
                    }
                    Button(
                        onClick = { createPeer() },
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("deletion_new_peer_save"),
                    ) {
                        Text(if (busy) "正在保存…" else "保存词条")
                    }
                }
            }
        }
    }
}

@Composable
private fun DeletionPreviewBody(
    preview: LexemeDeletionPreview,
    selectedSuccessorId: Long?,
    linkKind: DeletionLinkKind?,
    reassignTargetId: Long?,
    busy: Boolean,
    statusMessage: String?,
    canCreatePeer: Boolean,
    onSelectSuccessor: (Long) -> Unit,
    onSelectLinkKind: (DeletionLinkKind) -> Unit,
    onSelectReassignTarget: (Long) -> Unit,
    onCreateSuccessor: () -> Unit,
    onCreateReassignPeer: () -> Unit,
) {
    val language = deletionLanguageLabel(preview.language)
    val reading = preview.reading?.takeIf { it.isNotBlank() }
        ?: preview.ipa?.takeIf { it.isNotBlank() }
        ?: "暂无读音"
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_summary"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = preview.displayForm,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Text(
                        text = "$language · $reading",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (preview.learnerCreated) {
                    Text(
                        text = "自建词条",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("deletion_self_created"),
                    )
                }
            }
            Text(
                text = "受影响歌曲 ${preview.affectedSongs.size} 首 · 歌词位置 ${preview.occurrences.size} 处",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("deletion_occurrence_count"),
            )
            Text(
                text = "当前版本 ${preview.activeOccurrenceCount} 处 · " +
                    "非当前版本 ${preview.inactiveOccurrenceCount} 处",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("deletion_version_breakdown"),
            )
            if (preview.clips.isNotEmpty()) {
                Text(
                    text = "精听片段 ${preview.clips.size} 个将保留（文本、时间与可播放范围不变）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("deletion_clips_summary"),
                )
            }
        }
    }

    if (preview.occurrences.isEmpty()) {
        Text(
            text = "没有歌词关联；删除后原句、翻译、时间与精听片段不受影响。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("deletion_no_occurrences"),
        )
    } else {
        Text(
            text = "受影响的歌曲与版本",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("deletion_songs_section"),
        )
        preview.affectedSongs.forEach { song ->
            DeletionSongCard(song)
        }
        Text(
            text = "歌词位置明细",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("deletion_occurrences_section"),
        )
        preview.occurrences.forEach { occurrence ->
            DeletionOccurrenceCard(occurrence)
        }
    }

    if (preview.clips.isNotEmpty()) {
        Text(
            text = "保留的精听片段",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("deletion_clips_section"),
        )
        preview.clips.forEach { clip ->
            DeletionClipCard(clip)
        }
    }

    Text(
        text = "个人数据与学习记录",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.testTag("deletion_personal_section"),
    )
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_personal_card"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "个人数据：${personalSummary(preview.personal)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("deletion_personal_summary"),
            )
            preview.personal.note?.let { note ->
                Text(
                    text = "笔记：$note",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("deletion_personal_note"),
                )
            }
            preview.personal.familiarity?.let { familiarity ->
                Text(
                    text = "熟悉度：${familiarityLabel(familiarity)}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("deletion_personal_familiarity"),
                )
            }
            if (preview.personal.tags.isNotEmpty()) {
                Text(
                    text = "标签：${preview.personal.tags.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("deletion_personal_tags"),
                )
            }
            if (preview.personal.corrections.isNotEmpty()) {
                Text(
                    text = "纠正：${
                        preview.personal.corrections.joinToString("、") {
                            "${correctionFieldLabel(it.field)}＝${it.value}"
                        }
                    }",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("deletion_personal_corrections"),
                )
            }
            Text(
                text = "学习偏好：${preferenceLabel(preview.personal.studyPreference)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("deletion_personal_preference"),
            )
            if (preview.personal.pronunciationFlagged || preview.personal.readingNote != null) {
                Text(
                    text = "发音存疑：${if (preview.personal.pronunciationFlagged) "是" else "否"}" +
                        (preview.personal.readingNote?.let { " · 读音备注：$it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("deletion_personal_pronunciation"),
                )
            }
            Text(
                text = "复习历史：${preview.history.reviewEventCount} 次记录" +
                    (preview.history.state?.let {
                        " · 当前评分 ${it.lastRating} · 累计 ${it.reviewCount} 次"
                    } ?: ""),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("deletion_history_summary"),
            )
            if (preview.history.ratingSummary.isNotEmpty()) {
                Text(
                    text = "历史评分：${preview.history.ratingSummary.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("deletion_history_ratings"),
                )
            }
            if (preview.personal.pendingRequestCount > 0) {
                Text(
                    text = "待补充发音 ${preview.personal.pendingRequestCount} 条将保留，只清除与该词条的来源关联。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("deletion_pending_summary"),
                )
            }
        }
    }

    Text(
        text = "发音音频",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.testTag("deletion_audio_section"),
    )
    if (preview.audio.isEmpty()) {
        Card(Modifier.fillMaxWidth()) {
            Text(
                text = "没有个人或星标录音关联；已安装的发音包不受影响。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(12.dp)
                    .testTag("deletion_no_audio"),
            )
        }
    } else {
        preview.audio.forEach { audio ->
            DeletionAudioCard(audio)
        }
    }
    Text(
        text = "已安装发音包与其他词条的录音保持不变；无其它引用的个人录音 " +
            "${preview.reclaimablePersonalFileCount} 个将在提交后清理。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("deletion_audio_summary"),
    )

    Text(
        text = "默认匹配词条",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.testTag("deletion_default_section"),
    )
    if (preview.requiresSuccessor) {
        Card(Modifier.fillMaxWidth()) {
            Text(
                text = "当前是「${preview.normalizedForm}」的默认匹配词条。删除前必须选择继任者；" +
                    "仅转移默认匹配，不会移动既有歌词关联。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(12.dp)
                    .testTag("deletion_default_required"),
            )
        }
        preview.peers.forEach { peer ->
            val selected = peer.lexemeId == selectedSuccessorId
            DeletionPeerCard(
                peer = peer,
                normalizedForm = preview.normalizedForm,
                selected = selected,
                enabled = !busy,
                onClick = { onSelectSuccessor(peer.lexemeId) },
                testTag = "deletion_successor_${peer.lexemeId}",
                contentDescription = "选择继任者 ${deletionPeerLabel(preview.normalizedForm, peer)}",
            )
        }
        if (canCreatePeer) {
            TextButton(
                onClick = onCreateSuccessor,
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("deletion_new_successor"),
            ) {
                Text("＋ 新建同名词条作为继任者")
            }
        }
    } else {
        Card(Modifier.fillMaxWidth()) {
            Text(
                text = if (preview.isRecognitionDefault) {
                    "这是该词头的唯一条目；删除后不再保留默认匹配词条。"
                } else {
                    "非当前默认匹配词条；现有默认保持不变。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(12.dp)
                    .testTag("deletion_default_info"),
            )
        }
    }

    if (preview.occurrences.isNotEmpty()) {
        Text(
            text = "歌词关联处理",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("deletion_link_section"),
        )
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = linkKind == DeletionLinkKind.UNLINK,
                    enabled = !busy,
                    role = Role.RadioButton,
                    onClick = { onSelectLinkKind(DeletionLinkKind.UNLINK) },
                )
                .testTag("deletion_plan_unlink"),
            colors = if (linkKind == DeletionLinkKind.UNLINK) {
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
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
                    text = if (linkKind == DeletionLinkKind.UNLINK) "✓" else "○",
                    style = MaterialTheme.typography.titleMedium,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "解除全部歌词关联并删除",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "删除全部歌词关联；原句、翻译、时间与精听片段保留。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = linkKind == DeletionLinkKind.REASSIGN,
                    enabled = !busy,
                    role = Role.RadioButton,
                    onClick = { onSelectLinkKind(DeletionLinkKind.REASSIGN) },
                )
                .testTag("deletion_plan_reassign"),
            colors = if (linkKind == DeletionLinkKind.REASSIGN) {
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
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
                    text = if (linkKind == DeletionLinkKind.REASSIGN) "✓" else "○",
                    style = MaterialTheme.typography.titleMedium,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "改关联到其他同名词条",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "把全部位置改关联到所选同名词条，保留位置、时间与精听片段。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (linkKind == DeletionLinkKind.REASSIGN) {
            if (preview.peers.isEmpty()) {
                Text(
                    text = "暂无其他同名词条，可先新建同名词条。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("deletion_reassign_no_peers"),
                )
            }
            preview.peers.forEach { peer ->
                val selected = peer.lexemeId == reassignTargetId
                DeletionPeerCard(
                    peer = peer,
                    normalizedForm = preview.normalizedForm,
                    selected = selected,
                    enabled = !busy,
                    onClick = { onSelectReassignTarget(peer.lexemeId) },
                    testTag = "deletion_reassign_${peer.lexemeId}",
                    contentDescription = "改关联到 ${deletionPeerLabel(preview.normalizedForm, peer)}",
                )
            }
            if (canCreatePeer) {
                TextButton(
                    onClick = onCreateReassignPeer,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("deletion_new_reassign_peer"),
                ) {
                    Text("＋ 新建同名词条并改关联")
                }
            }
        }
    }

    statusMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("deletion_status"),
        )
    }
}

@Composable
private fun DeletionSongCard(song: DeletionSongImpact) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_song_${song.trackId}")
            .semantics(mergeDescendants = true) {},
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = song.songTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "${song.versionLabels.joinToString(" · ")} · 共 ${song.occurrenceCount} 处" +
                    "（当前版本 ${song.activeOccurrenceCount} · 非当前版本 ${song.inactiveOccurrenceCount}）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeletionOccurrenceCard(occurrence: DeletionOccurrenceImpact) {
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val highlightedLine = remember(
        occurrence.lineText,
        occurrence.utf16Start,
        occurrence.utf16End,
        highlightStyle,
    ) {
        val lineText = occurrence.lineText.ifBlank { "（空行）" }
        buildAnnotatedString {
            append(lineText)
            validHighlightRanges(
                lineText,
                listOf(LexemeHighlightSpan(occurrence.utf16Start, occurrence.utf16End)),
            ).forEach { range -> addStyle(highlightStyle, range.first, range.last + 1) }
        }
    }
    val versionText = "${if (occurrence.versionActive) "当前版本" else "非当前版本"} · " +
        (occurrence.versionDisplayName?.takeIf { it.isNotBlank() } ?: "未命名歌词")
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_occurrence_${occurrence.occurrenceId}")
            .semantics {
                contentDescription = "${occurrence.songTitle}，$versionText，第 " +
                    "${occurrence.lineOrder} 句，歌词 ${occurrence.lineText}，" +
                    "位置 ${occurrence.utf16Start}–${occurrence.utf16End}，${occurrence.surface}"
            },
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = occurrence.songTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = versionText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (occurrence.versionActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("deletion_occurrence_version_${occurrence.occurrenceId}"),
                )
            }
            Text(
                text = highlightedLine,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("deletion_occurrence_line_${occurrence.occurrenceId}"),
            )
            occurrence.translationText?.trim()?.takeIf { it.isNotEmpty() }?.let { translation ->
                Text(
                    text = translation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("deletion_occurrence_translation_${occurrence.occurrenceId}"),
                )
            }
            val clipNote = if (occurrence.clipIds.isNotEmpty()) {
                " · 精听片段 ${occurrence.clipIds.size} 个"
            } else {
                ""
            }
            Text(
                text = "第 ${occurrence.lineOrder} 句 · 偏移 ${occurrence.utf16Start}–${occurrence.utf16End} · " +
                    "「${occurrence.surface}」$clipNote",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("deletion_occurrence_meta_${occurrence.occurrenceId}"),
            )
        }
    }
}

@Composable
private fun DeletionClipCard(clip: DeletionClipImpact) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_clip_${clip.clipId}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = clip.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "${formatEditorTime(clip.startMs)} – ${formatEditorTime(clip.endMs)} · " +
                    "${clip.source} · 保留",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeletionAudioCard(audio: DeletionAudioImpact) {
    val status = when {
        audio.packUuid != null -> "发音包录音保留"
        audio.sharedWithOtherTargets -> "与其它词条共享，文件保留"
        audio.reclaimsPersonalRecording -> "仅关联此词条，提交后清理文件"
        else -> "保留"
    }
    val meta = buildString {
        append(audioKindLabel(audio.kind))
        append(" · ")
        append(audio.durationMs)
        append(" ms")
        audio.packDisplayName?.takeIf { it.isNotBlank() }?.let {
            append(" · ")
            append(it)
        }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("deletion_audio_${audio.recordingUuid}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = audio.customLabel?.takeIf { it.isNotBlank() } ?: audio.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = if (audio.reclaimsPersonalRecording) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.testTag("deletion_audio_status_${audio.recordingUuid}"),
            )
        }
    }
}

@Composable
private fun DeletionPeerCard(
    peer: ReassignmentPeer,
    normalizedForm: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    contentDescription: String,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag(testTag)
            .semantics { this.contentDescription = contentDescription },
        colors = if (selected) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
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
                    text = "$normalizedForm　${deletionReadingLabel(peer)}",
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
