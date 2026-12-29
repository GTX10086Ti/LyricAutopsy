package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.pronunciation.AmbiguousPackRecording
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationChoice
import com.lyricautopsy.app.pronunciation.PendingPronunciationListDialog
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.LexemePronunciationState
import com.lyricautopsy.app.pronunciation.PreferenceMutationResult
import com.lyricautopsy.app.pronunciation.PronunciationFlagRepository
import com.lyricautopsy.app.pronunciation.PronunciationFlagState
import com.lyricautopsy.app.pronunciation.PronunciationPlayResult
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Bumped when personal pronunciation attachments change (management close or
 * writes) so visible speaker chips re-query availability without leaving.
 */
val LocalPronunciationAvailabilityEpoch = compositionLocalOf { 0 }

/** Builds the pronunciation owner for one visible entry identity. */
fun lexemePronunciationOwner(
    lexemeId: Long,
    language: String,
    normalizedForm: String,
    reading: String?,
): LexemePronunciationOwner = LexemePronunciationOwner(
    lexemeId = lexemeId,
    language = language,
    normalizedForm = normalizedForm,
    reading = reading,
)

/**
 * Ticket 20: shared speaker, chooser, missing-audio dialog and star sheet for
 * song cards, search, detail and revealed review answers.
 */
@Composable
fun LexemeSpeakerControls(
    headword: String,
    owner: LexemePronunciationOwner,
    tagSuffix: Long,
    pronunciation: LexemePronunciation?,
    pronunciationPreferences: LexemePronunciationPreferences? = null,
    /** Ticket 24: non-null enables the 发音存疑 row inside the chooser sheet. */
    pronunciationFlagRepository: PronunciationFlagRepository? = null,
    /** When true, status copy mentions song playback handoff (reader cards). */
    songPlaybackHandoff: Boolean = false,
    speakerActive: Boolean = false,
    showStatusLine: Boolean = true,
    /** Ticket 21: read-only detail shows 管理发音 beside the speaker chip. */
    showDetailManagePronunciation: Boolean = false,
    modifier: Modifier = Modifier,
    onOpenPersonalPronunciationImport: (LexemePronunciationOwner, displayForm: String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (LexemePronunciationOwner, displayForm: String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
) {
    if (pronunciation == null) return
    val availabilityEpoch = LocalPronunciationAvailabilityEpoch.current
    var playableCount by remember(owner) { mutableStateOf<Int?>(null) }
    var speakerStatus by remember(owner) { mutableStateOf<String?>(null) }
    var missingAudioOpen by remember(owner) { mutableStateOf(false) }
    var choiceSheetOpen by remember(owner) { mutableStateOf(false) }
    var flagEditorOpen by remember(owner) { mutableStateOf(false) }
    val flagState by remember(owner, pronunciationFlagRepository) {
        pronunciationFlagRepository?.observeFlag(owner) ?: flowOf(PronunciationFlagState())
    }.collectAsState(initial = PronunciationFlagState())
    var choiceRows by remember(owner) { mutableStateOf<List<LexemePronunciationChoice>>(emptyList()) }
    var pendingRows by remember(owner) { mutableStateOf<List<AmbiguousPackRecording>>(emptyList()) }
    var pendingDialogOpen by remember(owner) { mutableStateOf(false) }
    var confirmingPending by remember(owner) { mutableStateOf(false) }
    var starSuspended by remember(owner) { mutableStateOf(false) }
    val speakerScope = rememberCoroutineScope()
    suspend fun refreshPronunciationAvailability() {
        val candidates = pronunciation.candidates(owner)
        playableCount = candidates.size
        if (choiceSheetOpen) {
            choiceRows = pronunciation.choices(owner)
        }
        val storedStar = pronunciationPreferences?.preferredRecordingUuid(owner)
        starSuspended = storedStar != null && candidates.none { it.recordingUuid == storedStar }
        pendingRows = pronunciation.ambiguousPackRecordings(owner)
    }
    fun confirmPendingRecording(recording: AmbiguousPackRecording) {
        val prefs = pronunciationPreferences ?: return
        if (confirmingPending) return
        confirmingPending = true
        speakerScope.launch {
            val result = prefs.confirmPackRecording(owner, recording.recordingUuid, headword)
            if (result is PreferenceMutationResult.Failed) speakerStatus = result.reason
            refreshPronunciationAvailability()
            confirmingPending = false
            if (pendingRows.isEmpty()) pendingDialogOpen = false
        }
    }
    DisposableEffect(owner) {
        onDispose { pronunciation.onCardHidden(owner) }
    }
    val pronunciationState by pronunciation.state.collectAsState()
    val preparing = (pronunciationState as? LexemePronunciationState.Preparing)
        ?.owner == owner
    val speaking = (pronunciationState as? LexemePronunciationState.Speaking)
        ?.owner == owner
    LaunchedEffect(owner, availabilityEpoch) {
        refreshPronunciationAvailability()
    }
    LaunchedEffect(choiceSheetOpen, owner) {
        if (choiceSheetOpen) {
            launch {
                val candidates = pronunciation.candidates(owner)
                val storedStar = pronunciationPreferences?.preferredRecordingUuid(owner)
                starSuspended = storedStar != null &&
                    candidates.none { it.recordingUuid == storedStar }
            }
            launch {
                pendingRows = pronunciation.ambiguousPackRecordings(owner)
            }
            choiceRows = pronunciation.choices(owner)
        }
    }
    val showChooser = (playableCount ?: 0) >= 2
    val speakingUuid = (pronunciationState as? LexemePronunciationState.Speaking)
        ?.takeIf { it.owner == owner }
        ?.recordingUuid
    val effectiveReading = owner.reading
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        LexemeSpeakerPair(
            headword = headword,
            reading = effectiveReading,
            missing = playableCount == 0,
            showChooser = showChooser,
            active = speakerActive,
            preparing = preparing,
            speaking = speaking,
            tagSuffix = tagSuffix,
            onSpeakerClick = {
                if (playableCount == 0) {
                    missingAudioOpen = true
                } else {
                    speakerScope.launch {
                        when (val result = pronunciation.play(owner)) {
                            is PronunciationPlayResult.None -> {
                                playableCount = 0
                                speakerStatus = null
                                missingAudioOpen = true
                            }
                            is PronunciationPlayResult.Failed -> {
                                playableCount = 0
                                speakerStatus = result.reason
                            }
                            is PronunciationPlayResult.Played -> speakerStatus = null
                            PronunciationPlayResult.Cancelled -> Unit
                        }
                    }
                }
            },
            onChooserClick = { choiceSheetOpen = true },
        )
        if (starSuspended) {
            Text(
                text = "默认发音暂不可用，暂用其他发音",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_pronunciation_star_suspended_$tagSuffix"),
            )
        }
        if (pendingRows.isNotEmpty() && playableCount == 1) {
            TextButton(
                onClick = { pendingDialogOpen = true },
                modifier = Modifier.testTag("lexeme_pronunciation_pending_inline_$tagSuffix"),
            ) {
                Text("待确认发音（${pendingRows.size}）")
            }
        }
        if (showStatusLine) {
            speakerStatus?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("lexeme_speaker_status_$tagSuffix")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (preparing) {
                Text(
                    text = if (songPlaybackHandoff) {
                        "正在准备发音（整曲继续播放）"
                    } else {
                        "正在准备发音"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("lexeme_speaker_preparing_$tagSuffix"),
                )
            } else if (speaking) {
                Text(
                    text = if (songPlaybackHandoff) {
                        "正在朗读发音（整曲已暂停，可手动恢复）"
                    } else {
                        "正在朗读发音"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("lexeme_speaker_speaking_$tagSuffix"),
                )
            }
        }
        if (showDetailManagePronunciation) {
            TextButton(
                onClick = { onOpenPronunciationManagement(owner, headword) },
                modifier = Modifier
                    .testTag("lexeme_detail_manage_pronunciation")
                    .semantics { contentDescription = "管理发音" },
            ) {
                Text("管理发音")
            }
        }
    }
    if (pendingDialogOpen) {
        PendingPronunciationListDialog(
            headword = headword,
            rows = pendingRows,
            confirming = confirmingPending,
            confirmEnabled = pronunciationPreferences != null,
            onConfirm = ::confirmPendingRecording,
            onDismiss = { pendingDialogOpen = false },
        )
    }
    if (missingAudioOpen) {
        MissingPronunciationDialog(
            headword = headword,
            pendingCount = pendingRows.size,
            onReviewPending = {
                missingAudioOpen = false
                pendingDialogOpen = true
            },
            onImportPersonal = {
                missingAudioOpen = false
                onOpenPersonalPronunciationImport(owner, headword)
            },
            onOpenManagement = {
                missingAudioOpen = false
                onOpenPronunciationManagement(owner, headword)
            },
            onOpenLibrary = {
                missingAudioOpen = false
                onOpenPronunciationLibrary(owner.language)
            },
            onDismiss = { missingAudioOpen = false },
        )
    }
    if (choiceSheetOpen) {
        LexemePronunciationChoiceSheet(
            headword = headword,
            reading = effectiveReading,
            choices = choiceRows,
            speakingRecordingUuid = speakingUuid,
            preferencesEnabled = pronunciationPreferences != null,
            starSuspended = starSuspended,
            pendingCount = pendingRows.size,
            flagEnabled = pronunciationFlagRepository != null,
            flagged = flagState.flagged,
            onOpenFlag = {
                choiceSheetOpen = false
                flagEditorOpen = true
            },
            onOpenPending = { pendingDialogOpen = true },
            onPreview = { recordingUuid ->
                speakerScope.launch {
                    when (val result = pronunciation.play(owner, recordingUuid)) {
                        is PronunciationPlayResult.Failed -> speakerStatus = result.reason
                        is PronunciationPlayResult.Played -> speakerStatus = null
                        is PronunciationPlayResult.None -> {
                            choiceSheetOpen = false
                            missingAudioOpen = true
                        }
                        PronunciationPlayResult.Cancelled -> Unit
                    }
                }
            },
            onToggleStar = { choice, starred ->
                if (pronunciationPreferences == null) {
                    return@LexemePronunciationChoiceSheet
                }
                speakerScope.launch {
                    val result = if (starred) {
                        pronunciationPreferences.setPreferred(owner, choice.recordingUuid)
                    } else {
                        pronunciationPreferences.clearPreferred(owner, choice.recordingUuid)
                    }
                    if (result is PreferenceMutationResult.Failed) {
                        speakerStatus = result.reason
                    } else {
                        refreshPronunciationAvailability()
                    }
                }
            },
            onAddFiles = {
                choiceSheetOpen = false
                onOpenPersonalPronunciationImport(owner, headword)
            },
            onManagePronunciation = {
                choiceSheetOpen = false
                onOpenPronunciationManagement(owner, headword)
            },
            onDismiss = { choiceSheetOpen = false },
        )
    }
    if (flagEditorOpen && pronunciationFlagRepository != null) {
        PronunciationFlagDialog(
            owner = owner,
            headword = headword,
            reading = effectiveReading,
            repository = pronunciationFlagRepository,
            onDismiss = { flagEditorOpen = false },
        )
    }
}

@Composable
internal fun LexemeSpeakerPair(
    headword: String,
    reading: String?,
    missing: Boolean,
    showChooser: Boolean,
    active: Boolean,
    preparing: Boolean,
    speaking: Boolean,
    tagSuffix: Long,
    onSpeakerClick: () -> Unit,
    onChooserClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        LexemeSpeakerControl(
            headword = headword,
            reading = reading,
            missing = missing,
            active = active,
            preparing = preparing,
            speaking = speaking,
            tagSuffix = tagSuffix,
            onClick = onSpeakerClick,
        )
        if (showChooser && !missing) {
            IconButton(
                onClick = onChooserClick,
                modifier = Modifier
                    .testTag("lexeme_pronunciation_choose_$tagSuffix")
                    .semantics { contentDescription = "选择发音" },
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
internal fun LexemeSpeakerControl(
    headword: String,
    reading: String?,
    missing: Boolean,
    active: Boolean,
    preparing: Boolean,
    speaking: Boolean,
    tagSuffix: Long,
    onClick: () -> Unit,
) {
    val label = when {
        missing -> "暂无发音"
        preparing -> "准备中"
        speaking -> "朗读中"
        else -> "朗读"
    }
    val description = buildString {
        if (missing) append("暂无发音「$headword」") else append("朗读词头「$headword」")
        reading?.let { append(" 读音 $it") }
    }
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .testTag("lexeme_speaker_$tagSuffix")
            .semantics {
                contentDescription = description
                when {
                    preparing -> stateDescription = "正在准备发音"
                    speaking -> stateDescription = "正在朗读"
                    active -> stateDescription = "当前句词条"
                }
            },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (active || preparing || speaking) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LexemePronunciationChoiceSheet(
    headword: String,
    reading: String?,
    choices: List<LexemePronunciationChoice>,
    speakingRecordingUuid: String?,
    preferencesEnabled: Boolean,
    starSuspended: Boolean = false,
    pendingCount: Int = 0,
    flagEnabled: Boolean = false,
    flagged: Boolean = false,
    onOpenFlag: () -> Unit = {},
    onOpenPending: () -> Unit = {},
    onPreview: (String) -> Unit,
    onToggleStar: (LexemePronunciationChoice, starred: Boolean) -> Unit,
    onAddFiles: () -> Unit,
    onManagePronunciation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val subtitle = buildString {
        append(headword)
        reading?.let { append(" · ").append(it) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("lexeme_pronunciation_choice_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "选择发音",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_title"),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 250.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                choices.forEach { choice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lexeme_pronunciation_choice_row_${choice.recordingUuid}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = choice.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = "${choice.sourceLabel} · ${formatPronunciationDuration(choice.durationMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (speakingRecordingUuid == choice.recordingUuid) {
                                Text(
                                    text = "试听中",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag(
                                        "lexeme_pronunciation_choice_previewing_${choice.recordingUuid}",
                                    ),
                                )
                            }
                        }
                        TextButton(
                            onClick = { onPreview(choice.recordingUuid) },
                            modifier = Modifier.testTag(
                                "lexeme_pronunciation_choice_preview_${choice.recordingUuid}",
                            ),
                        ) {
                            Text("试听")
                        }
                        IconButton(
                            onClick = {
                                if (preferencesEnabled) {
                                    onToggleStar(choice, !choice.preferred)
                                }
                            },
                            enabled = preferencesEnabled,
                            modifier = Modifier.testTag(
                                "lexeme_pronunciation_choice_star_${choice.recordingUuid}",
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Star,
                                contentDescription = if (choice.preferred) {
                                    "取消默认发音"
                                } else {
                                    "设为默认发音"
                                },
                                tint = if (choice.preferred) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                },
                            )
                        }
                    }
                }
                if (starSuspended) {
                    Text(
                        text = "默认发音暂不可用，当前按顺序回退；恢复后自动找回原星标。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_pronunciation_choice_star_suspended"),
                    )
                }
                if (pendingCount > 0) {
                    TextButton(
                        onClick = onOpenPending,
                        modifier = Modifier.testTag("lexeme_pronunciation_open_pending"),
                    ) { Text("待确认发音（$pendingCount）") }
                }
            }
            Text(
                text = "点播放试听，点星标设为默认。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onOpenFlag,
                enabled = flagEnabled,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_flag"),
            ) { Text(if (flagEnabled && flagged) "查看存疑备注" else "发音存疑") }
            TextButton(
                onClick = onAddFiles,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_add_file"),
            ) { Text("添加发音文件") }
            TextButton(
                onClick = onManagePronunciation,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_manage"),
            ) { Text("管理发音") }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_close"),
            ) { Text("关闭") }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

internal fun formatPronunciationDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "时长未知"
    val seconds = durationMs / 1000.0
    return if (seconds < 10.0) {
        String.format("%.1f 秒", seconds)
    } else {
        "${(durationMs + 500L) / 1000L} 秒"
    }
}

@Composable
internal fun MissingPronunciationDialog(
    headword: String,
    onImportPersonal: () -> Unit,
    onOpenManagement: () -> Unit,
    onOpenLibrary: () -> Unit,
    onDismiss: () -> Unit,
    pendingCount: Int = 0,
    onReviewPending: () -> Unit = {},
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.testTag("lexeme_missing_pronunciation_sheet")) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "暂无发音",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_title"),
                )
                Text(
                    text = "「$headword」当前没有可播放的本地录音。可以导入个人录音，" +
                        "或在发音库中安装、启用发音包。",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (pendingCount > 0) {
                    TextButton(
                        onClick = onReviewPending,
                        modifier = Modifier.testTag("lexeme_missing_pronunciation_pending"),
                    ) { Text("待确认发音（$pendingCount）") }
                }
                TextButton(
                    onClick = onImportPersonal,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_import"),
                ) { Text("导入个人录音") }
                TextButton(
                    onClick = onOpenManagement,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_manage"),
                ) { Text("管理发音") }
                TextButton(
                    onClick = onOpenLibrary,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_library"),
                ) { Text("发音库") }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_close"),
                ) { Text("关闭") }
            }
        }
    }
}

/** Stable numeric suffix for dictionary-only vocabulary keys. */
fun dictionaryPronunciationTagSuffix(language: String, normalizedForm: String): Long =
    (language + '\u0000' + normalizedForm).hashCode().toLong()