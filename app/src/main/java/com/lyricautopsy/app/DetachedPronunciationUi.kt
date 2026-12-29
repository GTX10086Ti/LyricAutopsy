package com.lyricautopsy.app

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.LexemeCreationPolicy
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
import com.lyricautopsy.app.library.NewLexemePrefill
import com.lyricautopsy.app.pronunciation.DetachedLinkCandidatePreview
import com.lyricautopsy.app.pronunciation.DetachedLinkOptions
import com.lyricautopsy.app.pronunciation.DetachedPronunciationResolutionPolicy
import com.lyricautopsy.app.pronunciation.DetachedPronunciationResolutionRepository
import com.lyricautopsy.app.pronunciation.DetachedResolutionResult
import com.lyricautopsy.app.pronunciation.DetachedSourceSnapshot
import com.lyricautopsy.app.pronunciation.FlaggedPronunciationEntry
import com.lyricautopsy.app.pronunciation.PreferenceMutationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ticket 25 · Spec line 178 · Story 46 · A 05 / A 08 recovery surfaces.
 *
 * Opened from a detached (`原词典已移除`) card in the **发音存疑** filter. Offers
 * 创建词条, 关联已有词条 and 取消存疑 alongside explicit Cancel/close. Cancel at
 * every step writes nothing; 取消存疑 clears only the flag and retains the note.
 */
@Composable
fun DetachedPronunciationDetailDialog(
    entry: FlaggedPronunciationEntry,
    resolutionRepository: DetachedPronunciationResolutionRepository,
    lexemeLibraryRepository: LexemeLibraryRepository?,
    onDismiss: () -> Unit,
    onResolved: () -> Unit,
) {
    var linkMode by remember(entry.targetId) { mutableStateOf(false) }
    var options by remember(entry.targetId) { mutableStateOf<DetachedLinkOptions?>(null) }
    var optionsLoading by remember(entry.targetId) { mutableStateOf(false) }
    var reloadToken by remember(entry.targetId) { mutableStateOf(0) }
    var selectedLexemeId by remember(entry.targetId) { mutableStateOf<Long?>(null) }
    var applying by remember(entry.targetId) { mutableStateOf(false) }
    var errorMessage by remember(entry.targetId) { mutableStateOf<String?>(null) }
    var createDialogOpen by remember(entry.targetId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    LaunchedEffect(entry.targetId, reloadToken) {
        optionsLoading = true
        options = resolutionRepository.loadLinkOptions(entry.targetId)
        optionsLoading = false
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .testTag("detached_pronunciation_detail"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            if (!linkMode) {
                DetachedOverviewContent(
                    entry = entry,
                    applying = applying,
                    errorMessage = errorMessage,
                    onCreate = { errorMessage = null; createDialogOpen = true },
                    onLink = {
                        errorMessage = null
                        selectedLexemeId = null
                        reloadToken++
                        linkMode = true
                    },
                    onClearFlag = {
                        if (applying) return@DetachedOverviewContent
                        applying = true
                        scope.launch {
                            val result = resolutionRepository.clearDetachedFlag(entry.targetId)
                            withContext(Dispatchers.Main) {
                                applying = false
                                when (result) {
                                    is PreferenceMutationResult.Updated -> {
                                        Toast.makeText(
                                            context, "已取消存疑，读音备注已保留", Toast.LENGTH_SHORT,
                                        ).show()
                                        onResolved()
                                    }
                                    is PreferenceMutationResult.Failed -> {
                                        errorMessage = result.reason
                                    }
                                }
                            }
                        }
                    },
                    onCancel = onDismiss,
                )
            } else {
                val currentOptions = options
                val selectedPreview = currentOptions?.candidates?.firstOrNull {
                    it.destination.lexemeId == selectedLexemeId
                }
                DetachedLinkPickerContent(
                    options = currentOptions,
                    loading = optionsLoading,
                    selectedLexemeId = selectedLexemeId,
                    selectedPreview = selectedPreview,
                    applying = applying,
                    errorMessage = errorMessage,
                    onSelect = { lexemeId -> selectedLexemeId = lexemeId },
                    onCancel = onDismiss,
                    onBack = { if (!applying) { errorMessage = null; linkMode = false } },
                    onConfirm = {
                        val opts = currentOptions ?: return@DetachedLinkPickerContent
                        val preview = selectedPreview ?: return@DetachedLinkPickerContent
                        if (!DetachedPronunciationResolutionPolicy.canConfirmSelection(opts, selectedLexemeId)) {
                            return@DetachedLinkPickerContent
                        }
                        if (applying) return@DetachedLinkPickerContent
                        applying = true
                        errorMessage = null
                        val expected = DetachedPronunciationResolutionPolicy.expectationFor(opts.source, preview)
                        scope.launch {
                            val result = resolutionRepository.linkDetachedToLexeme(
                                sourceTargetId = entry.targetId,
                                candidateLexemeId = preview.destination.lexemeId,
                                expected = expected,
                            )
                            withContext(Dispatchers.Main) {
                                applying = false
                                when (result) {
                                    is DetachedResolutionResult.Success -> {
                                        Toast.makeText(context, "已关联到所选词条并迁移存疑标注", Toast.LENGTH_SHORT).show()
                                        onResolved()
                                    }
                                    is DetachedResolutionResult.Stale -> {
                                        errorMessage = result.reason
                                        options = resolutionRepository.loadLinkOptions(entry.targetId)
                                    }
                                    is DetachedResolutionResult.Failed -> {
                                        errorMessage = result.reason
                                        options = resolutionRepository.loadLinkOptions(entry.targetId)
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }

    if (createDialogOpen && lexemeLibraryRepository != null) {
        val sourceSnapshot = options?.source
        val wrapper = remember(entry.targetId, options?.source, lexemeLibraryRepository) {
            sourceSnapshot?.let {
                DetachedCreateLibraryAdapter(
                    delegate = lexemeLibraryRepository,
                    resolutionRepository = resolutionRepository,
                    sourceTargetId = entry.targetId,
                    expectedSource = it,
                )
            }
        }
        if (wrapper != null) {
            NewLexemeDialog(
                initialLanguage = entry.language,
                prefill = NewLexemePrefill(
                    language = entry.language,
                    headword = entry.displayForm,
                    meaning = entry.meaning.orEmpty(),
                    writtenReading = entry.reading.orEmpty(),
                ),
                repository = wrapper,
                onCancel = { createDialogOpen = false },
                onCreated = {
                    createDialogOpen = false
                    onResolved()
                },
            )
        }
    }
}

@Composable
private fun DetachedOverviewContent(
    entry: FlaggedPronunciationEntry,
    applying: Boolean,
    errorMessage: String?,
    onCreate: () -> Unit,
    onLink: () -> Unit,
    onClearFlag: () -> Unit,
    onCancel: () -> Unit,
) {
    val languageLabel = when (entry.language) {
        "ja" -> "日语"
        "en" -> "英语"
        else -> entry.language
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("detached_detail_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    text = DetachedPronunciationResolutionPolicy.SOURCE_REMOVED_LABEL,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("detached_source_removed_badge"),
                )
            }
            TextButton(onClick = onCancel, modifier = Modifier.testTag("detached_close")) {
                Text("关闭")
            }
        }
        Text(
            text = entry.displayForm.ifBlank { entry.normalizedForm },
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.testTag("detached_detail_headword"),
        )
        Text(
            text = "$languageLabel（${entry.language}） · 原词典 · ${if (entry.flagged) "已标记存疑" else "发音存疑"}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("detached_detail_meta"),
        )
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "读音备注：${entry.readingNote?.takeIf { it.isNotBlank() } ?: "尚未填写备注"}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("detached_detail_note"),
                )
                entry.reading?.takeIf { it.isNotBlank() }?.let { reading ->
                    Text(
                        text = "原读音：$reading",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Text(
            text = "原词典中的这个词头已不存在，发音存疑标记与备注已保留。重新导入词典会自动恢复原关联；也可选择以下处理方式。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("detached_detail_explanation"),
        )
        errorMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("detached_detail_error"),
            )
        }
        Button(
            onClick = onCreate,
            enabled = !applying,
            modifier = Modifier.fillMaxWidth().testTag("detached_create_lexeme"),
        ) { Text("创建词条") }
        OutlinedButton(
            onClick = onLink,
            enabled = !applying,
            modifier = Modifier.fillMaxWidth().testTag("detached_link_existing"),
        ) { Text("关联已有词条") }
        OutlinedButton(
            onClick = onClearFlag,
            enabled = !applying,
            modifier = Modifier.fillMaxWidth().testTag("detached_clear_flag"),
        ) { Text("取消存疑") }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onCancel,
                enabled = !applying,
                modifier = Modifier.testTag("detached_cancel"),
            ) { Text("取消") }
        }
    }
}

@Composable
private fun DetachedLinkPickerContent(
    options: DetachedLinkOptions?,
    loading: Boolean,
    selectedLexemeId: Long?,
    selectedPreview: DetachedLinkCandidatePreview?,
    applying: Boolean,
    errorMessage: String?,
    onSelect: (Long) -> Unit,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
            .testTag("detached_link_dialog"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "关联已有词条",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("detached_link_title"),
            )
            TextButton(onClick = onBack, enabled = !applying, modifier = Modifier.testTag("detached_link_back")) {
                Text("返回")
            }
        }
        if (options != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                ),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag("detached_link_source_summary"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "原存疑标注：${options.source.displayForm}（${options.source.language}）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "备注：${options.source.readingNote ?: "无"} · 关联录音 ${options.source.linkCount} 个",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        when {
            loading || options == null -> Text(
                text = "正在读取候选词条…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("detached_link_loading"),
            )
            options.candidates.isEmpty() -> Text(
                text = "没有找到同词头的已有词条。可先使用「创建词条」，或重新导入原词典恢复关联。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("detached_link_empty"),
            )
            else -> {
                if (options.requiresConflictWarningFor(selectedPreview)) {
                    Text(
                        text = "存在多个同名候选或竞争的个人数据，请明确选择一个目标词条并核对预览。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("detached_link_conflict_banner"),
                    )
                }
                options.candidates.forEach { preview ->
                    val candidate = preview.destination
                    val isSelected = candidate.lexemeId == selectedLexemeId
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = isSelected,
                                onClick = { onSelect(candidate.lexemeId) },
                                role = Role.RadioButton,
                            )
                            .testTag("detached_link_candidate_${candidate.lexemeId}"),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { onSelect(candidate.lexemeId) },
                                enabled = !applying,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${candidate.displayForm} · ${candidate.reading ?: "暂无读音"}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = candidate.meaning ?: "暂无释义",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    text = buildString {
                                        append(if (candidate.flagged) "已标记存疑" else "未标记存疑")
                                        append(" · 备注：").append(candidate.readingNote ?: "无")
                                        append(" · 关联 ").append(candidate.linkCount).append(" 个")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (selectedPreview != null) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                        modifier = Modifier.testTag("detached_conflict_preview"),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("移动与合并预览", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "原标注备注：${selectedPreview.source.readingNote ?: "无"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "目标现有备注：${selectedPreview.destination.readingNote ?: "无"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                "合并后备注：${selectedPreview.mergedNote ?: "无"}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("detached_merge_note"),
                            )
                            if (selectedPreview.hasNoteConflict) {
                                Text(
                                    "两边备注不同：默认保留目标非空备注，上方已列出原备注供核对。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("detached_note_conflict_hint"),
                                )
                            }
                            Text(
                                "合并后标记：${if (selectedPreview.mergedFlagged) "发音存疑" else "未标记"} · " +
                                    "关联录音 ${selectedPreview.mergedLinkCount} 个（重叠 ${selectedPreview.sharedLinkCount} 个）",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = when {
                                    selectedPreview.hasStarConflict ->
                                        "星标冲突：默认保留目标词条的默认发音，原星标录音仍保留关联"
                                    selectedPreview.preferredWinnerUuid != null ->
                                        "默认发音：保留所选词条的默认发音星标"
                                    else -> "默认发音：无星标，不影响播放设置"
                                },
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(modifier = Modifier.padding(vertical = 2.dp))
                            Text(
                                "确认后仅移动此标注到「${selectedPreview.destination.displayForm} · " +
                                    "${selectedPreview.destination.reading ?: "暂无读音"}」，其他同名词条不受影响。",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        }
        errorMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("detached_link_error"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                enabled = !applying,
                modifier = Modifier.testTag("detached_link_cancel"),
            ) { Text("取消") }
            Button(
                onClick = onConfirm,
                enabled = options != null &&
                    DetachedPronunciationResolutionPolicy.canConfirmSelection(options, selectedLexemeId) &&
                    !applying,
                modifier = Modifier.testTag("detached_link_confirm"),
            ) { Text(if (applying) "正在关联…" else "确认关联") }
        }
    }
}

/** Routes NewLexemeForm's Save into one atomic create-lexeme + move-annotation transaction. */
private class DetachedCreateLibraryAdapter(
    private val delegate: LexemeLibraryRepository,
    private val resolutionRepository: DetachedPronunciationResolutionRepository,
    private val sourceTargetId: Long,
    private val expectedSource: DetachedSourceSnapshot,
) : LexemeLibraryRepository {
    override suspend fun create(
        draft: NewLexemeDraft,
        personalAudio: NewLexemePersonalAudio?,
    ): LexemeCreationOutcome {
        return when (
            val result = resolutionRepository.createLexemeFromDetached(
                sourceTargetId = sourceTargetId,
                draft = draft,
                expectedSource = expectedSource,
                personalAudio = personalAudio,
            )
        ) {
            is DetachedResolutionResult.Success -> LexemeCreationOutcome.Created(
                lexemeId = result.lexemeId,
                externalUuid = "",
                preference = LexemeCreationPolicy.studyPreferenceFor(draft.includeInStudyScope),
                recognitionDefault = null,
            )
            is DetachedResolutionResult.Stale -> LexemeCreationOutcome.Failed(result.reason)
            is DetachedResolutionResult.Failed -> LexemeCreationOutcome.Failed(result.reason)
        }
    }

    override suspend fun setRecallCue(lexemeId: Long, cue: String?) =
        delegate.setRecallCue(lexemeId, cue)
}
