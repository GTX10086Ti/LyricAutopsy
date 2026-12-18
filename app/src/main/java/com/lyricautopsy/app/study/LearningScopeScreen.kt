package com.lyricautopsy.app.study

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.SecondaryStudyButton
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class ScopeDraft(
    val language: String,
    val mode: ScopeMode,
    val selectedKeys: Set<String>,
)

private sealed interface ScopeEditorNotice {
    data class Stale(val message: String) : ScopeEditorNotice
    data class Error(val message: String) : ScopeEditorNotice
}

/**
 * Ticket 13 · Scene 02 学习范围
 *
 * Full-screen scope editor shared by the Song menu, vocabulary management and
 * the review language card. Everything is previewed in memory: Cancel/Back and
 * switching language discard the draft without writing. Apply only the shown
 * language's mode and selected groups together; a stale proposal is rejected
 * and the proposal refreshes from live state before the learner confirms again.
 */
@Composable
fun LearningScopeScreen(
    repository: LearningScopeRepository,
    initialLanguage: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initialTag = StudyScopePolicy.normalizeLanguage(initialLanguage).tag
    var language by rememberSaveable { mutableStateOf(initialTag) }
    var draft by remember { mutableStateOf<ScopeDraft?>(null) }
    var proposal by remember { mutableStateOf<ScopeProposal?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<ScopeEditorNotice?>(null) }
    var applying by remember { mutableStateOf(false) }
    var loadNonce by remember { mutableStateOf(0) }
    val uiScope = rememberCoroutineScope()

    BackHandler(enabled = !applying) { onBack() }

    // Every language switch loads that language's saved settings; the previous
    // draft is dropped without being committed.
    LaunchedEffect(language, loadNonce) {
        draft = null
        proposal = null
        loadError = null
        notice = null
        applying = false
        try {
            val loaded = repository.load(language)
            draft = ScopeDraft(loaded.language, loaded.savedMode, loaded.savedSelectedKeys)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            loadError = "加载学习范围失败：${exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"}"
        }
    }

    // Recompute saved/proposed totals and group encountered matches whenever the
    // draft moves. The preview snapshot is what Apply will revalidate.
    LaunchedEffect(draft) {
        val current = draft ?: return@LaunchedEffect
        try {
            val fresh = repository.preview(current.language, current.mode, current.selectedKeys)
            if (draft == current) {
                proposal = fresh
                loadError = null
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            if (draft == current) {
                loadError = "加载学习范围失败：${exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"}"
            }
        }
    }

    fun editDraft(transform: (ScopeDraft) -> ScopeDraft) {
        val current = draft ?: return
        if (applying) return
        notice = null
        draft = transform(current)
    }

    fun selectLanguage(target: String) {
        if (applying || target == language) return
        // Drop the in-memory draft immediately; the effect loads saved settings.
        draft = null
        proposal = null
        notice = null
        loadError = null
        language = target
    }

    fun applyScope() {
        val currentDraft = draft ?: return
        val currentProposal = proposal?.takeIf {
            it.language == currentDraft.language &&
                it.mode == currentDraft.mode &&
                it.selectedKeys == currentDraft.selectedKeys
        } ?: return
        if (applying) return
        applying = true
        notice = null
        uiScope.launch {
            when (val outcome = repository.apply(currentProposal)) {
                is ScopeApplyOutcome.Applied -> {
                    applying = false
                    onBack()
                }
                is ScopeApplyOutcome.Stale -> {
                    val refreshed = runCatching {
                        repository.preview(currentDraft.language, currentDraft.mode, currentDraft.selectedKeys)
                    }.getOrNull()
                    applying = false
                    if (refreshed == null) {
                        notice = ScopeEditorNotice.Error("刷新学习范围失败，请稍后重试。")
                        return@launch
                    }
                    val available = refreshed.groups.mapTo(HashSet()) { it.groupKey }
                    val sanitizedKeys = currentDraft.selectedKeys
                        .filterTo(LinkedHashSet()) { it in available }
                    proposal = refreshed
                    if (sanitizedKeys != currentDraft.selectedKeys) {
                        draft = currentDraft.copy(selectedKeys = sanitizedKeys)
                    }
                    notice = ScopeEditorNotice.Stale(outcome.reason)
                }
                is ScopeApplyOutcome.Failed -> {
                    applying = false
                    notice = ScopeEditorNotice.Error(outcome.reason)
                }
            }
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "学习范围",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .testTag("scope_title")
                    .semantics { heading() },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SupportedLanguage.entries.forEach { option ->
                    StudyChoiceChip(
                        label = option.displayName,
                        selected = language == option.tag,
                        onClick = { selectLanguage(option.tag) },
                        enabled = !applying,
                        modifier = Modifier.testTag("scope_language_${option.tag}"),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val error = loadError
                val shown = proposal
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("scope_load_error"),
                    )
                    SecondaryStudyButton(
                        onClick = { loadNonce += 1 },
                        modifier = Modifier.testTag("scope_retry_load"),
                    ) { Text("重试") }
                } else if (shown == null || draft == null) {
                    Text(
                        text = "正在加载学习范围…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("scope_loading"),
                    )
                } else {
                    val currentDraft = draft
                    if (currentDraft != null) {
                        StudySectionCard(modifier = Modifier.testTag("scope_totals_card")) {
                            Text(
                                text = "本语言可学习词条",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "已保存 ${shown.savedTotal} → 应用后 ${shown.proposedTotal}",
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.testTag("scope_proposal_totals"),
                            )
                            Text(
                                text = "应用后在本语言的所有歌曲中生效；下一次复习会话开始时按新范围生成队列。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("scope_explanation"),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StudyChoiceChip(
                                label = "全部词条",
                                selected = currentDraft.mode == ScopeMode.ALL,
                                onClick = {
                                    editDraft { it.copy(mode = ScopeMode.ALL) }
                                },
                                enabled = !applying,
                                modifier = Modifier.testTag("scope_mode_all"),
                            )
                            StudyChoiceChip(
                                label = "选定分组",
                                selected = currentDraft.mode == ScopeMode.SELECTED,
                                onClick = {
                                    editDraft { it.copy(mode = ScopeMode.SELECTED) }
                                },
                                enabled = !applying,
                                modifier = Modifier.testTag("scope_mode_selected"),
                            )
                        }
                        if (currentDraft.mode == ScopeMode.SELECTED &&
                            currentDraft.selectedKeys.isEmpty()
                        ) {
                            StudySectionCard(
                                modifier = Modifier
                                    .testTag("scope_empty_warning")
                                    .semantics(mergeDescendants = true) {},
                            ) {
                                Text(
                                    text = "未选择分组，仅保留强制学习的词条",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                Text(
                                    text = "当前应用后 ${shown.proposedTotal} 词。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (currentDraft.mode == ScopeMode.SELECTED) {
                            TertiaryStudyButton(
                                onClick = {
                                    editDraft { it.copy(mode = ScopeMode.ALL) }
                                },
                                enabled = !applying,
                                modifier = Modifier.testTag("scope_return_to_all"),
                            ) { Text("返回全部词条") }
                        }
                        val noticeValue = notice
                        if (noticeValue != null) {
                            when (noticeValue) {
                                is ScopeEditorNotice.Stale -> Text(
                                    text = noticeValue.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("scope_stale_proposal"),
                                )
                                is ScopeEditorNotice.Error -> Text(
                                    text = noticeValue.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("scope_apply_error"),
                                )
                            }
                        }
                        Text(
                            text = "分组",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        shown.groups.forEach { group ->
                            val checked = group.groupKey in currentDraft.selectedKeys
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = checked,
                                        enabled = !applying,
                                        role = Role.Checkbox,
                                        onValueChange = {
                                            editDraft {
                                                it.copy(
                                                    selectedKeys = if (group.groupKey in it.selectedKeys) {
                                                        it.selectedKeys - group.groupKey
                                                    } else {
                                                        it.selectedKeys + group.groupKey
                                                    },
                                                )
                                            }
                                        },
                                    )
                                    .testTag("scope_group_${group.groupKey}")
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = null,
                                    enabled = !applying,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = group.displayName,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        text = "已遇到 ${group.encounteredCount} 词",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag(
                                            "scope_group_encountered_${group.groupKey}",
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SecondaryStudyButton(
                    onClick = onBack,
                    enabled = !applying,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("scope_cancel"),
                ) { Text("取消") }
                val upToDateDraft = draft
                val upToDateProposal = proposal
                val upToDate = upToDateDraft != null && upToDateProposal != null &&
                    upToDateProposal.language == upToDateDraft.language &&
                    upToDateProposal.mode == upToDateDraft.mode &&
                    upToDateProposal.selectedKeys == upToDateDraft.selectedKeys
                PrimaryStudyButton(
                    onClick = { applyScope() },
                    enabled = !applying && upToDate,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("scope_apply"),
                ) {
                    Text(
                        text = if (applying) {
                            "正在应用…"
                        } else {
                            "应用范围 · ${proposal?.proposedTotal ?: 0} 词"
                        },
                        maxLines = 2,
                    )
                }
            }
        }
    }
}

/** Full-screen modal wrapper used by the Song, management and review surfaces. */
@Composable
fun LearningScopeDialog(
    repository: LearningScopeRepository,
    initialLanguage: String,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        LearningScopeScreen(
            repository = repository,
            initialLanguage = initialLanguage,
            onBack = onDismiss,
        )
    }
}
