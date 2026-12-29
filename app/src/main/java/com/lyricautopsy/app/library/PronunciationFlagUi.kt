package com.lyricautopsy.app.library

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.PreferenceMutationResult
import com.lyricautopsy.app.pronunciation.PronunciationFlagRepository
import com.lyricautopsy.app.pronunciation.PronunciationFlagState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ticket 24: shared **发音存疑** editor sheet/dialog (A 02 / A 05 `flag` reference).
 *
 * Checkbox initializes from stored `flagged`; note initializes from stored
 * `readingNote`. Cancel/back/outside-tap writes nothing. Save writes both fields
 * together and retains the note when unchecking. Blank notes normalize to null.
 */
@Composable
fun PronunciationFlagDialog(
    owner: LexemePronunciationOwner,
    headword: String,
    reading: String?,
    repository: PronunciationFlagRepository,
    onDismiss: () -> Unit,
    onSaved: () -> Unit = {},
) {
    val loaded by remember(owner, repository) {
        repository.observeFlag(owner)
    }.collectAsState(initial = null)
    var draftFlagged by remember(owner) { mutableStateOf<Boolean?>(null) }
    var draftNote by remember(owner) { mutableStateOf<String?>(null) }
    var saving by remember(owner) { mutableStateOf(false) }
    var errorMessage by remember(owner) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val current = loaded

    val checked = draftFlagged ?: current?.flagged ?: false
    val note = draftNote ?: current?.readingNote.orEmpty()
    val subtitle = buildString {
        append(headword)
        val cleanReading = reading?.trim().orEmpty()
        if (cleanReading.isNotEmpty()) append(" · ").append(cleanReading)
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .testTag("pronunciation_flag_dialog_card"),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
                    .testTag("pronunciation_flag_dialog"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "发音存疑",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.testTag("pronunciation_flag_title"),
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("pronunciation_flag_close"),
                    ) { Text("关闭") }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pronunciation_flag_subtitle"),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = current != null && !saving) {
                            draftFlagged = !checked
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { draftFlagged = it },
                        enabled = current != null && !saving,
                        modifier = Modifier.testTag("pronunciation_flag_checkbox"),
                    )
                    Text(
                        text = "标记为发音存疑",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                Text(
                    text = "读音备注",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { draftNote = it },
                    placeholder = { Text("输入罗马音或需要确认的问题…") },
                    enabled = current != null && !saving,
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pronunciation_flag_note"),
                )
                Text(
                    text = "取消标记仍保留备注，不影响学习计划。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pronunciation_flag_helper"),
                )
                errorMessage?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("pronunciation_flag_error"),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !saving,
                        modifier = Modifier.testTag("pronunciation_flag_cancel"),
                    ) { Text("取消") }
                    Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                    androidx.compose.material3.Button(
                        onClick = {
                            if (saving || current == null) return@Button
                            saving = true
                            errorMessage = null
                            scope.launch {
                                val result = repository.saveFlagAndNote(
                                    owner = owner,
                                    displayForm = headword,
                                    flagged = checked,
                                    readingNote = note,
                                )
                                saving = false
                                when (result) {
                                    is PreferenceMutationResult.Updated -> {
                                        // withTransaction can resume on a Room executor thread
                                        // without a Looper; post Toast and UI callbacks on Main.
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(
                                                context,
                                                if (checked) "已保存 · 发音存疑" else "已保存备注",
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                            onSaved()
                                            onDismiss()
                                        }
                                    }
                                    is PreferenceMutationResult.Failed -> {
                                        errorMessage = result.reason
                                    }
                                }
                            }
                        },
                        enabled = current != null && !saving,
                        modifier = Modifier.testTag("pronunciation_flag_save"),
                    ) { Text("保存") }
                }
            }
        }
    }
}

/**
 * Detail body row (`发音存疑` / `已标记存疑` with note or `添加读音备注`).
 * Observes Room Flow so external edits (e.g. from chooser) update live.
 */
@Composable
fun PronunciationFlagDetailRow(
    owner: LexemePronunciationOwner,
    headword: String,
    reading: String?,
    repository: PronunciationFlagRepository,
    modifier: Modifier = Modifier,
    rowTag: String = "lexeme_detail_pronunciation_flag",
) {
    val state by remember(owner, repository) {
        repository.observeFlag(owner)
    }.collectAsState(initial = PronunciationFlagState())
    var editorOpen by remember(owner, repository) { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "编辑发音存疑与备注") { editorOpen = true }
            .testTag(rowTag),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (state.flagged) "已标记存疑" else "发音存疑",
                style = MaterialTheme.typography.titleSmall,
                color = if (state.flagged) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.testTag("lexeme_detail_pronunciation_flag_title"),
            )
            Text(
                text = state.readingNote?.takeIf { it.isNotBlank() } ?: "添加读音备注",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_detail_pronunciation_flag_note"),
            )
        }
    }
    if (editorOpen) {
        PronunciationFlagDialog(
            owner = owner,
            headword = headword,
            reading = reading,
            repository = repository,
            onDismiss = { editorOpen = false },
        )
    }
}
