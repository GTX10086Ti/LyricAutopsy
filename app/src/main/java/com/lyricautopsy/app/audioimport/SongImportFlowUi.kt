package com.lyricautopsy.app.audioimport

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import android.view.ViewTreeObserver
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SAME_TIME
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SPACE_BOUNDARY
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_SPACES
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_UNTIMED_NEXT
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.displayLabel
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.lyricimport.LyricSplitRule
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.formatLrcTimestamp
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.formatTrackDuration
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.SecondaryStudyButton
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton

private val StepOrder = listOf(
    SingleSongImportStep.AUDIO,
    SingleSongImportStep.LYRICS,
    SingleSongImportStep.REVIEW,
)

internal fun ImportBusy.progressLabel(): String = when (this) {
    ImportBusy.CHOOSING_AUDIO -> "正在打开系统选择器..."
    ImportBusy.VALIDATING_AUDIO -> "正在检查所选音频..."
    ImportBusy.CHOOSING_LYRICS -> "正在打开系统选择器..."
    ImportBusy.LOADING_LYRICS -> "正在解析歌词..."
    ImportBusy.SAVING -> "正在写入本机曲库..."
}

/** Model for the arrow-opened source sheet (storyboard S1.02 / S1.06). */
data class RouteSheetUiState(
    val kind: ImportFileKind,
    val currentRoute: PickerRoute,
    val otherAppHandlerLabel: String?,
)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun SingleSongImportFlow(
    draft: SingleSongImportDraft,
    reviewed: ReviewedLyrics?,
    reviewedBuildError: String? = null,
    detection: TrackLanguageDetection?,
    savedTrack: LibraryTrack?,
    onToolbarBack: () -> Unit,
    onToolbarClose: () -> Unit,
    onPickAudio: () -> Unit,
    onPickLyrics: () -> Unit,
    onContinue: () -> Unit,
    onConfirmLanguage: () -> Unit,
    onOpenLanguageSheet: () -> Unit,
    onCloseLanguageSheet: () -> Unit,
    onChooseSheetLanguage: (String) -> Unit,
    onToggleSheetMixed: () -> Unit,
    onApplyLanguageSheet: () -> Unit,
    onConfirmImport: () -> Unit,
    onRetryImport: () -> Unit,
    onDismissDiscard: () -> Unit,
    onConfirmDiscard: () -> Unit,
    onOpenSavedTrack: () -> Unit,
    onContinueImport: () -> Unit,
    onSelectSplitRule: (String) -> Unit = {},
    onChangeCustomSeparator: (String) -> Unit = {},
    audioRoute: PickerRoute = PickerRoute.SYSTEM,
    lrcRoute: PickerRoute = PickerRoute.SYSTEM,
    routeSheetState: RouteSheetUiState? = null,
    onOpenRouteSheet: (ImportFileKind) -> Unit = {},
    onSelectRoute: (ImportFileKind, PickerRoute) -> Unit = { _, _ -> },
    onDismissRouteSheet: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val success = draft.success
    val languageOpenerFocus = remember { FocusRequester() }
    val routeOpenerFocus = remember { FocusRequester() }
    val view = LocalView.current
    var languageSheetWasOpen by remember { mutableStateOf(false) }
    var languageOpenerFocused by remember { mutableStateOf(false) }
    var pendingFocusReturn by remember { mutableStateOf(false) }
    var routeSheetWasOpen by remember { mutableStateOf(false) }
    var routeOpenerFocused by remember { mutableStateOf(false) }
    var pendingRouteFocusReturn by remember { mutableStateOf(false) }
    val routeSheetOpen = routeSheetState != null
    LaunchedEffect(routeSheetOpen) {
        if (routeSheetOpen) {
            routeSheetWasOpen = true
        } else if (routeSheetWasOpen) {
            routeSheetWasOpen = false
            pendingRouteFocusReturn = true
            repeat(30) {
                withFrameNanos { }
                if (!routeOpenerFocused) {
                    runCatching { routeOpenerFocus.requestFocus() }
                }
                if (routeOpenerFocused) {
                    pendingRouteFocusReturn = false
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(routeOpenerFocused) {
        if (routeOpenerFocused) pendingRouteFocusReturn = false
    }
    LaunchedEffect(draft.languageSheetOpen) {
        if (draft.languageSheetOpen) {
            languageSheetWasOpen = true
        } else if (languageSheetWasOpen) {
            languageSheetWasOpen = false
            pendingFocusReturn = true
            // The sheet dialog releases its window focus after disposal; retry
            // over frames so focus returns to the control that opened it.
            repeat(30) {
                withFrameNanos { }
                if (!languageOpenerFocused) {
                    runCatching { languageOpenerFocus.requestFocus() }
                }
                if (languageOpenerFocused) {
                    pendingFocusReturn = false
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(languageOpenerFocused) {
        if (languageOpenerFocused) pendingFocusReturn = false
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    val separatorFocusRequester = remember { FocusRequester() }
    val separatorBringIntoView = remember { BringIntoViewRequester() }
    var separatorFocusRequested by remember { mutableStateOf(false) }
    LaunchedEffect(separatorFocusRequested) {
        if (separatorFocusRequested) {
            withFrameNanos { }
            runCatching { separatorBringIntoView.bringIntoView() }
            runCatching { separatorFocusRequester.requestFocus() }
            keyboardController?.show()
            separatorFocusRequested = false
        }
    }
    val requestSeparatorFocus: () -> Unit = {
        if (draft.busy == null) separatorFocusRequested = true
    }
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus && pendingFocusReturn) {
                runCatching { languageOpenerFocus.requestFocus() }
            }
            if (hasFocus && pendingRouteFocusReturn) {
                runCatching { routeOpenerFocus.requestFocus() }
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (success != null) {
            FlowToolbar(
                title = "导入完成",
                onBack = onToolbarBack,
                backEnabled = true,
                onClose = null,
            )
            SuccessContent(
                success = success,
                savedTrack = savedTrack,
                onOpenSavedTrack = onOpenSavedTrack,
                onContinueImport = onContinueImport,
            )
            return@Column
        }
        FlowToolbar(
            title = "导入歌曲",
            onBack = onToolbarBack,
            backEnabled = draft.busy == null,
            onClose = if (draft.step == SingleSongImportStep.AUDIO) null else onToolbarClose,
            closeEnabled = draft.busy == null,
        )
        ImportProgressRail(currentStep = draft.step)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("import_scroll_body"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                draft.pickerNotice?.let { notice -> PickerRouteNotice(notice) }
                when (draft.step) {
                    SingleSongImportStep.AUDIO -> AudioStepContent(
                        draft = draft,
                        enabled = draft.busy == null,
                        onPickAudio = onPickAudio,
                    )
                    SingleSongImportStep.LYRICS -> LyricsStepContent(
                        draft = draft,
                        hasLyrics = reviewed != null,
                        enabled = draft.busy == null,
                        onPickAudio = onPickAudio,
                        onPickLyrics = onPickLyrics,
                    )
                    SingleSongImportStep.REVIEW -> ReviewStepContent(
                        draft = draft,
                        reviewed = reviewed,
                        reviewedBuildError = reviewedBuildError,
                        enabled = draft.busy == null,
                        onPickLyrics = onPickLyrics,
                        onRetryImport = onRetryImport,
                        onSelectSplitRule = onSelectSplitRule,
                        onChangeCustomSeparator = onChangeCustomSeparator,
                        onRequestSeparatorFocus = requestSeparatorFocus,
                        separatorFocusRequester = separatorFocusRequester,
                        separatorBringIntoView = separatorBringIntoView,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        FlowFooter(
            draft = draft,
            reviewedBuildError = reviewedBuildError,
            enabled = draft.busy == null,
            audioRoute = audioRoute,
            lrcRoute = lrcRoute,
            languageOpenerFocus = languageOpenerFocus,
            routeOpenerFocus = routeOpenerFocus,
            onPickAudio = onPickAudio,
            onPickLyrics = onPickLyrics,
            onOpenRouteSheet = onOpenRouteSheet,
            onContinue = onContinue,
            onConfirmLanguage = onConfirmLanguage,
            onOpenLanguageSheet = onOpenLanguageSheet,
            onConfirmImport = onConfirmImport,
            onRetryImport = onRetryImport,
            onLanguageOpenerFocusChanged = { languageOpenerFocused = it },
            onRouteOpenerFocusChanged = { routeOpenerFocused = it },
            onRequestSeparatorFocus = requestSeparatorFocus,
        )
    }

    if (routeSheetState != null) {
        RouteSourceSheet(
            state = routeSheetState,
            onSelectRoute = onSelectRoute,
            onDismiss = onDismissRouteSheet,
        )
    }
    if (draft.languageSheetOpen) {
        LyricLanguageSheet(
            choice = draft.languageSheetChoice,
            mixed = draft.languageSheetMixed,
            detection = detection,
            onChooseLanguage = onChooseSheetLanguage,
            onToggleMixed = onToggleSheetMixed,
            onDone = onApplyLanguageSheet,
            onDismiss = onCloseLanguageSheet,
        )
    }
    if (draft.discardConfirmOpen) {
        AlertDialog(
            modifier = Modifier.testTag("discard_dialog"),
            onDismissRequest = onDismissDiscard,
            title = { Text("放弃本次导入？", style = MaterialTheme.typography.titleLarge) },
            text = { Text("将清除本次选择，已经保存的歌曲不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = onConfirmDiscard,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("discard_confirm"),
                ) {
                    Text("放弃导入", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissDiscard,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("discard_cancel"),
                ) {
                    Text("继续编辑")
                }
            },
        )
    }
}

@Composable
private fun FlowToolbar(
    title: String,
    onBack: () -> Unit,
    backEnabled: Boolean,
    onClose: (() -> Unit)?,
    closeEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            enabled = backEnabled,
            modifier = Modifier
                .size(48.dp)
                .testTag("import_toolbar_back")
                .semantics { contentDescription = "返回" },
        ) {
            Text("←", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .testTag("import_toolbar_title")
                .semantics { heading() },
        )
        if (onClose != null) {
            IconButton(
                onClick = onClose,
                enabled = closeEnabled,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("import_toolbar_close")
                    .semantics { contentDescription = "放弃导入" },
            ) {
                Text("×", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
            }
        } else {
            Spacer(Modifier.width(48.dp))
        }
    }
}

@Composable
private fun ImportProgressRail(currentStep: SingleSongImportStep) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("import_progress_rail"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepOrder.forEachIndexed { index, step ->
            val current = index == currentStep.ordinal
            val past = index < currentStep.ordinal
            val badgeColor = when {
                current -> MaterialTheme.colorScheme.primary
                past -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val badgeContent = when {
                current -> MaterialTheme.colorScheme.onPrimary
                past -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val labelColor = when {
                current -> MaterialTheme.colorScheme.onSurface
                past -> MaterialTheme.colorScheme.onSurfaceVariant
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .testTag("import_step_${step.name.lowercase()}")
                    .semantics(mergeDescendants = true) {
                        selected = current
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(badgeColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (past) "✓" else "${index + 1}",
                        style = MaterialTheme.typography.labelMedium,
                        color = badgeContent,
                    )
                }
                Text(
                    text = step.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                    color = labelColor,
                )
            }
        }
    }
}

@Composable
private fun AudioStepContent(
    draft: SingleSongImportDraft,
    enabled: Boolean,
    onPickAudio: () -> Unit,
) {
    val audio = draft.audio
    if (draft.audioError != null) {
        ImportErrorNotice(
            message = draft.audioError,
            actionLabel = "重新选择音频",
            actionTag = "retry_select_audio",
            enabled = enabled,
            onAction = onPickAudio,
        )
    }
    if (audio == null) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ImportAlbumIllustration(
                lyric = false,
                modifier = Modifier
                    .width(220.dp)
                    .aspectRatio(268f / 160f),
            )
            Text(
                text = "先选一首歌",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .testTag("audio_step_heading")
                    .semantics { heading() },
            )
            Text(
                text = "支持 MP3、FLAC 等常见格式。\n音频留在原位置，不会复制文件。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("audio_import_hint"),
            )
        }
    } else {
        Text(
            text = "已选好音频",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .testTag("audio_step_heading")
                .semantics { heading() },
        )
        Text(
            text = "可以更换文件，或继续下一步。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectedAudioCard(
            audio = audio,
            enabled = enabled,
            onChangeAudio = onPickAudio,
        )
    }
}

@Composable
private fun LyricsStepContent(
    draft: SingleSongImportDraft,
    hasLyrics: Boolean,
    enabled: Boolean,
    onPickAudio: () -> Unit,
    onPickLyrics: () -> Unit,
) {
    if (draft.audioError != null) {
        ImportErrorNotice(
            message = draft.audioError,
            actionLabel = "重新选择音频",
            actionTag = "retry_select_audio",
            enabled = enabled,
            onAction = onPickAudio,
        )
    }
    val audio = draft.audio ?: return
    SelectedAudioCard(
        audio = audio,
        enabled = enabled,
        onChangeAudio = onPickAudio,
    )
    if (draft.lrcError != null) {
        ImportErrorNotice(
            message = draft.lrcError,
            actionLabel = "重新选择歌词",
            actionTag = "retry_select_lyrics",
            enabled = enabled,
            onAction = onPickLyrics,
        )
    }
    if (!hasLyrics) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ImportAlbumIllustration(
                lyric = true,
                modifier = Modifier
                    .width(220.dp)
                    .aspectRatio(268f / 160f),
            )
            Text(
                text = "为这首歌配上歌词",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .testTag("lyrics_step_heading")
                    .semantics { heading() },
            )
            Text(
                text = "选择带时间戳的 .lrc 文件。\n下一步可以预览原文和译文。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("lrc_import_hint"),
            )
        }
    } else {
        Text(
            text = "已选好歌词",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .testTag("lyrics_step_heading")
                .semantics { heading() },
        )
        Text(
            text = "可以更换文件，或继续下一步。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectedLrcCard(
            fileName = draft.lrcFileName,
            enabled = enabled,
            swapLabel = "更换",
            semanticLabel = "更换歌词",
            onChangeLyrics = onPickLyrics,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun ReviewStepContent(
    draft: SingleSongImportDraft,
    reviewed: ReviewedLyrics?,
    reviewedBuildError: String?,
    enabled: Boolean,
    onPickLyrics: () -> Unit,
    onRetryImport: () -> Unit,
    onSelectSplitRule: (String) -> Unit,
    onChangeCustomSeparator: (String) -> Unit,
    onRequestSeparatorFocus: () -> Unit,
    separatorFocusRequester: FocusRequester,
    separatorBringIntoView: BringIntoViewRequester,
) {
    if (draft.lrcError != null) {
        ImportErrorNotice(
            message = draft.lrcError,
            actionLabel = "重新选择歌词",
            actionTag = "retry_select_lyrics",
            enabled = enabled,
            onAction = onPickLyrics,
        )
    }
    if (draft.saveError != null) {
        ImportErrorNotice(
            message = draft.saveError,
            actionLabel = "重试导入",
            actionTag = "retry_import",
            enabled = enabled,
            onAction = onRetryImport,
        )
    }
    if (reviewedBuildError != null) {
        ImportErrorNotice(
            message = reviewedBuildError,
            actionLabel = "重新选择歌词",
            actionTag = "reselect_lrc_file",
            enabled = enabled,
            onAction = onPickLyrics,
        )
    }
    val audio = draft.audio ?: return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("check_file_summary"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = audio.fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("check_audio_name"),
            )
            Text(
                text = draft.lrcFileName ?: "LRC 歌词",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("check_lrc_name"),
            )
        }
        TextButton(
            onClick = onPickLyrics,
            enabled = enabled,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("change_lyrics"),
        ) {
            Text("换歌词")
        }
    }
    LyricReviewContent(
        splitRule = draft.splitRule,
        customSeparator = draft.customSeparator,
        splitRuleError = draft.splitRuleError,
        reviewed = reviewed,
        enabled = enabled,
        onSelectSplitRule = onSelectSplitRule,
        onChangeCustomSeparator = onChangeCustomSeparator,
        separatorFocusRequester = separatorFocusRequester,
        separatorBringIntoView = separatorBringIntoView,
        onRequestSeparatorFocus = onRequestSeparatorFocus,
    )
}

/**
 * Shared file-wide rule, counts and continuous preview used by both the guided
 * first import and Ticket 20's lyrics-only add-version review (same tags,
 * language invalidation and custom separator behavior).
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun LyricReviewContent(
    splitRule: String,
    customSeparator: String,
    splitRuleError: String?,
    reviewed: ReviewedLyrics?,
    enabled: Boolean,
    onSelectSplitRule: (String) -> Unit,
    onChangeCustomSeparator: (String) -> Unit,
    separatorFocusRequester: FocusRequester,
    separatorBringIntoView: BringIntoViewRequester,
    onRequestSeparatorFocus: () -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val reviewFocusManager = LocalFocusManager.current
    var separatorFocused by remember { mutableStateOf(false) }
    BackHandler(enabled = separatorFocused) {
        keyboardController?.hide()
        reviewFocusManager.clearFocus()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("split_rule_row"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "双语拆分规则",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = splitRuleDisplayLabel(splitRule),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("split_rule_value"),
                )
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LyricSplitRule.entries.forEach { rule ->
                    StudyChoiceChip(
                        label = splitRuleDisplayLabel(rule.storageKey),
                        selected = splitRule == rule.storageKey,
                        onClick = { onSelectSplitRule(rule.storageKey) },
                        enabled = enabled,
                        modifier = Modifier.testTag("split_rule_${rule.storageKey}"),
                    )
                }
            }
            if (splitRule == LYRIC_SPLIT_RULE_CUSTOM) {
                OutlinedTextField(
                    value = customSeparator,
                    onValueChange = onChangeCustomSeparator,
                    label = { Text("自定义分隔符") },
                    placeholder = { Text("输入分隔符") },
                    singleLine = true,
                    enabled = enabled,
                    isError = splitRuleError != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { keyboardController?.hide() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(separatorFocusRequester)
                        .bringIntoViewRequester(separatorBringIntoView)
                        .onFocusChanged { separatorFocused = it.isFocused }
                        .testTag("custom_separator_input"),
                )
            }
        }
    }
    val ruleError = splitRuleError
    if (ruleError != null) {
        ImportErrorNotice(
            message = ruleError,
            actionLabel = "填写分隔符",
            actionTag = "fill_separator",
            enabled = enabled,
            onAction = onRequestSeparatorFocus,
        )
    }
    val result = reviewed ?: return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "歌词预览",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f),
        )
        val translatedLines = result.rows.count { it.translationText != null }
        Text(
            text = "${result.rows.size} 句 · $translatedLines 句有译文",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("lrc_preview_summary"),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lrc_preview_list"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        result.rows.forEach { line ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lrc_preview_line"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = formatLrcTimestamp(line.startTimeMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = line.normalizedOriginal,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("lrc_preview_original"),
                    )
                    line.translationText?.let { translation ->
                        Text(
                            text = translation,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("lrc_preview_translation"),
                        )
                    }
                }
            }
        }
    }
}

private fun splitRuleDisplayLabel(rule: String): String = when (rule) {
    LYRIC_SPLIT_RULE_NONE -> "不拆分"
    LYRIC_SPLIT_RULE_TAB -> "制表符"
    LYRIC_SPLIT_RULE_SPACES -> "连续空格"
    LYRIC_SPLIT_RULE_CUSTOM -> "自定义分隔符"
    LYRIC_SPLIT_RULE_SPACE_BOUNDARY -> "单空格 · 语言边界"
    LYRIC_SPLIT_RULE_SAME_TIME -> "相同时间戳"
    LYRIC_SPLIT_RULE_UNTIMED_NEXT -> "相邻无时间戳"
    else -> rule
}

@Composable
private fun SelectedAudioCard(
    audio: AudioImportDraft,
    enabled: Boolean,
    onChangeAudio: () -> Unit,
) {
    StudySectionCard(modifier = Modifier.testTag("audio_selected_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "♫",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = audio.fileName,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("audio_file_name"),
                )
                Text(
                    text = "时长：${formatTrackDuration(audio.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("audio_file_duration"),
                )
            }
            TertiaryStudyButton(
                onClick = onChangeAudio,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("change_audio")
                    .semantics { contentDescription = "更换音频" },
            ) {
                Text("更换")
            }
        }
        if (audio.permissionState is AudioUriPermissionState.NotPersistable) {
            Text(
                text = "仅临时可读，失效后可重新关联",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("audio_temp_warning"),
            )
        }
    }
}

@Composable
private fun SelectedLrcCard(
    fileName: String?,
    enabled: Boolean,
    swapLabel: String,
    semanticLabel: String,
    onChangeLyrics: () -> Unit,
) {
    StudySectionCard(modifier = Modifier.testTag("lrc_selected_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "▤",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = fileName ?: "LRC 歌词",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("lrc_file_name"),
                )
                Text(
                    text = "LRC 歌词",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TertiaryStudyButton(
                onClick = onChangeLyrics,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("change_lyrics")
                    .semantics { contentDescription = semanticLabel },
            ) {
                Text(swapLabel)
            }
        }
    }
}

@Composable
internal fun ImportErrorNotice(
    message: String,
    actionLabel: String,
    actionTag: String,
    enabled: Boolean,
    onAction: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("import_error_notice"),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("import_error_message"),
            )
            TertiaryStudyButton(
                onClick = onAction,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(actionTag),
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun FlowFooter(
    draft: SingleSongImportDraft,
    reviewedBuildError: String? = null,
    enabled: Boolean,
    audioRoute: PickerRoute,
    lrcRoute: PickerRoute,
    languageOpenerFocus: FocusRequester,
    routeOpenerFocus: FocusRequester,
    onPickAudio: () -> Unit,
    onPickLyrics: () -> Unit,
    onOpenRouteSheet: (ImportFileKind) -> Unit,
    onContinue: () -> Unit,
    onConfirmLanguage: () -> Unit,
    onOpenLanguageSheet: () -> Unit,
    onConfirmImport: () -> Unit,
    onRetryImport: () -> Unit,
    onLanguageOpenerFocusChanged: (Boolean) -> Unit,
    onRouteOpenerFocusChanged: (Boolean) -> Unit,
    onRequestSeparatorFocus: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (draft.busy != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("import_busy_progress"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = draft.busy.progressLabel(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("import_busy_label"),
                )
            }
        }
        when (draft.step) {
            SingleSongImportStep.AUDIO -> {
                if (draft.audio == null) {
                    if (draft.busy == null) PickerSourceHint("通过${audioRoute.displayLabel}打开")
                    SplitPickerAction(
                        label = "选择音频",
                        tag = "select_audio",
                        routeTag = "select_audio_route",
                        routeDescription = "切换音频选择方式",
                        enabled = enabled,
                        onPick = onPickAudio,
                        onOpenRoutes = { onOpenRouteSheet(ImportFileKind.AUDIO) },
                        routeOpenerFocus = routeOpenerFocus,
                        onRouteOpenerFocusChanged = onRouteOpenerFocusChanged,
                    )
                } else {
                    PrimaryStudyButton(
                        onClick = onContinue,
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("continue_to_lyrics"),
                    ) { Text("继续选择歌词") }
                }
            }
            SingleSongImportStep.LYRICS -> {
                if (draft.lrcRawText == null) {
                    if (draft.busy == null) PickerSourceHint("通过${lrcRoute.displayLabel}打开")
                    SplitPickerAction(
                        label = "选择 LRC 歌词",
                        tag = "select_lrc_lyrics",
                        routeTag = "select_lrc_route",
                        routeDescription = "切换歌词选择方式",
                        enabled = enabled,
                        onPick = onPickLyrics,
                        onOpenRoutes = { onOpenRouteSheet(ImportFileKind.LYRICS) },
                        routeOpenerFocus = routeOpenerFocus,
                        onRouteOpenerFocusChanged = onRouteOpenerFocusChanged,
                    )
                } else {
                    PrimaryStudyButton(
                        onClick = onContinue,
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("continue_to_review"),
                    ) { Text("继续核对") }
                }
            }
            SingleSongImportStep.REVIEW -> {
                if (draft.splitRuleError != null) {
                    PrimaryStudyButton(
                        onClick = onRequestSeparatorFocus,
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("focus_separator"),
                    ) { Text("填写分隔符") }
                    return@Column
                }
                if (reviewedBuildError != null) {
                    PrimaryStudyButton(
                        onClick = onPickLyrics,
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("reselect_lrc_file"),
                    ) { Text("重新选择歌词") }
                    return@Column
                }
                val language = SupportedLanguage.fromTag(draft.languageTag)
                if (language == null) {
                    Text(
                        text = "无法确定原文语言，请根据原文选择。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("language_unknown_reason"),
                    )
                    PrimaryStudyButton(
                        onClick = onOpenLanguageSheet,
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .focusRequester(languageOpenerFocus)
                            .focusable()
                            .onFocusChanged { onLanguageOpenerFocusChanged(it.isFocused) }
                            .testTag("choose_source_language"),
                    ) { Text("选择原文语言") }
                } else {
                    val languageText = language.displayName +
                        if (draft.mixedLanguage) " · 混合" else ""
                    TextButton(
                        onClick = onOpenLanguageSheet,
                        enabled = enabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .focusRequester(languageOpenerFocus)
                            .focusable()
                            .onFocusChanged { onLanguageOpenerFocusChanged(it.isFocused) }
                            .testTag("source_language_row"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "原文语言",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = languageText,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.End,
                            )
                            Text(text = "⌄", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (!draft.languageConfirmed) {
                        PrimaryStudyButton(
                            onClick = onConfirmLanguage,
                            enabled = enabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("confirm_language"),
                        ) { Text("确认语言 · $languageText") }
                    } else {
                        PrimaryStudyButton(
                            onClick = {
                                if (draft.saveError != null) onRetryImport() else onConfirmImport()
                            },
                            enabled = enabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("confirm_import"),
                        ) {
                            Text(if (draft.saveError != null) "重试导入" else "确认导入")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PickerSourceHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("picker_source_hint"),
    )
}

@Composable
internal fun PickerRouteNotice(message: String) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("picker_route_notice")
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/** A's split dock: primary file action plus an arrow that picks the source route. */
@Composable
internal fun SplitPickerAction(
    label: String,
    tag: String,
    routeTag: String,
    routeDescription: String,
    enabled: Boolean,
    onPick: () -> Unit,
    onOpenRoutes: () -> Unit,
    routeOpenerFocus: FocusRequester,
    onRouteOpenerFocusChanged: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PrimaryStudyButton(
            onClick = onPick,
            enabled = enabled,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .testTag(tag),
        ) { Text(label) }
        Button(
            onClick = onOpenRoutes,
            enabled = enabled,
            contentPadding = PaddingValues(0.dp),
            shape = MaterialTheme.shapes.medium,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier
                .size(48.dp)
                .focusRequester(routeOpenerFocus)
                .focusable()
                .onFocusChanged { onRouteOpenerFocusChanged(it.isFocused) }
                .testTag(routeTag)
                .semantics { contentDescription = routeDescription },
        ) {
            Text(
                text = "⌄",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RouteSourceSheet(
    state: RouteSheetUiState,
    onSelectRoute: (ImportFileKind, PickerRoute) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val title = when (state.kind) {
        ImportFileKind.AUDIO -> "选择音频的方式"
        ImportFileKind.LYRICS -> "选择歌词的方式"
        ImportFileKind.VOCABULARY -> "选择词库文件的方式"
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("route_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("route_sheet_title")
                        .semantics { heading() },
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("route_sheet_close")
                        .semantics { contentDescription = "关闭" },
                ) {
                    Text("×", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
                }
            }
            RouteOptionRow(
                tag = "route_option_system",
                label = "系统选择器",
                detail = "Android 文件",
                selected = state.currentRoute == PickerRoute.SYSTEM,
                enabled = true,
                onClick = { onSelectRoute(state.kind, PickerRoute.SYSTEM) },
            )
            val otherDetail = if (state.otherAppHandlerLabel != null) {
                "选择可用的文件管理器 · ${state.otherAppHandlerLabel}"
            } else {
                "未安装兼容的文件管理器，请使用系统选择器"
            }
            RouteOptionRow(
                tag = "route_option_other_app",
                label = "其他应用",
                detail = otherDetail,
                selected = state.currentRoute == PickerRoute.OTHER_APP &&
                    state.otherAppHandlerLabel != null,
                enabled = state.otherAppHandlerLabel != null,
                onClick = { onSelectRoute(state.kind, PickerRoute.OTHER_APP) },
            )
        }
    }
}

@Composable
private fun RouteOptionRow(
    tag: String,
    label: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val indicatorColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .testTag(tag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (selected) "◉" else "○",
                style = MaterialTheme.typography.titleMedium,
                color = indicatorColor,
                modifier = Modifier.clearAndSetSemantics {},
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = label, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SuccessContent(
    success: ImportedSongSuccess,
    savedTrack: LibraryTrack?,
    onOpenSavedTrack: () -> Unit,
    onContinueImport: () -> Unit,
) {
    val language = SupportedLanguage.fromTag(success.languageTag)
    val languageLabel = buildString {
        append(language?.displayName ?: success.languageTag)
        if (success.isMixedLanguage) append(" · 混合")
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        StudySectionCard(modifier = Modifier.testTag("import_success_card")) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "✓",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "已保存到本机曲库",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .testTag("import_success_confirmation")
                            .semantics { heading() },
                    )
                    Text(
                        text = "${SongDisplayName.title(success.title)} · $languageLabel",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("import_success_song"),
                    )
                }
            }
        }
        PrimaryStudyButton(
            onClick = onOpenSavedTrack,
            enabled = savedTrack != null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("open_saved_track"),
        ) {
            Text("打开歌曲")
        }
        SecondaryStudyButton(
            onClick = onContinueImport,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("continue_import"),
        ) {
            Text("继续导入")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricLanguageSheet(
    choice: String?,
    mixed: Boolean,
    detection: TrackLanguageDetection?,
    onChooseLanguage: (String) -> Unit,
    onToggleMixed: () -> Unit,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("language_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "原文语言",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("language_sheet_title")
                        .semantics { heading() },
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("language_sheet_close")
                        .semantics { contentDescription = "关闭" },
                ) {
                    Text("×", style = MaterialTheme.typography.titleLarge, modifier = Modifier.clearAndSetSemantics {})
                }
            }
            Text(
                text = if (detection == null || detection.needsManualConfirmation) {
                    "无法确定语言，请根据原文选择。"
                } else {
                    "仅根据原文识别。译文不参与学习。"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("language_sheet_hint"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SupportedLanguage.entries.forEach { language ->
                    StudyChoiceChip(
                        label = language.displayName,
                        selected = choice == language.tag,
                        onClick = { onChooseLanguage(language.tag) },
                        modifier = Modifier.testTag("sheet_language_${language.tag}"),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = mixed,
                        onValueChange = { onToggleMixed() },
                    )
                    .testTag("sheet_mixed_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = mixed, onCheckedChange = null)
                Text(
                    text = "混合语言",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            PrimaryStudyButton(
                onClick = onDone,
                enabled = choice != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("sheet_language_done"),
            ) {
                Text("完成")
            }
        }
    }
}

/**
 * Decorative album/cover illustration matching A's placement above the
 * empty-step instructions. Screen readers skip it because all instructions
 * and actions are real text.
 */
@Composable
internal fun ImportAlbumIllustration(
    lyric: Boolean,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier.testTag(
            if (lyric) "import_illustration_lyrics" else "import_illustration_audio",
        ),
    ) {
        val s = size.width / 268f
        fun o(x: Float, y: Float) = Offset(x * s, y * s)
        fun z(w: Float, h: Float) = Size(w * s, h * s)

        drawCircle(Color(0xFF212B24), radius = 62f * s, center = o(170f, 79f))
        drawCircle(
            Color(0xFF61745B),
            radius = 62f * s,
            center = o(170f, 79f),
            style = Stroke(width = 1.4f * s),
        )
        listOf(36f, 41f, 46f, 51f, 56f).forEach { radius ->
            drawCircle(
                Color(0xFF607660),
                radius = radius * s,
                center = o(170f, 79f),
                style = Stroke(width = 0.8f * s),
            )
        }
        drawCircle(Color(0xFFD4FB63), radius = 24f * s, center = o(170f, 79f))
        drawCircle(Color(0xFF283425), radius = 5f * s, center = o(170f, 79f))

        rotate(degrees = -7f, pivot = o(110f, 83f)) {
            drawRoundRect(
                color = Color(0xFF9CB8A9),
                topLeft = o(38f, 18f),
                size = z(124f, 124f),
                cornerRadius = CornerRadius(12f * s),
            )
            drawCircle(Color(0xFFFFF1BF), radius = 19f * s, center = o(125f, 52f))
            val hills = Path().apply {
                moveTo(38f * s, 90f * s)
                lineTo(79f * s, 53f * s)
                lineTo(110f * s, 86f * s)
                lineTo(130f * s, 73f * s)
                lineTo(162f * s, 86f * s)
                lineTo(162f * s, 118f * s)
                lineTo(38f * s, 118f * s)
                close()
            }
            drawPath(hills, Color(0xFF628577))
            val foreground = Path().apply {
                moveTo(38f * s, 100f * s)
                quadraticBezierTo(82f * s, 87f * s, 162f * s, 105f * s)
                lineTo(162f * s, 142f * s)
                lineTo(38f * s, 142f * s)
                close()
            }
            drawPath(foreground, Color(0xFF304E41))
            val bottom = Path().apply {
                moveTo(38f * s, 119f * s)
                quadraticBezierTo(82f * s, 106f * s, 162f * s, 124f * s)
                lineTo(162f * s, 142f * s)
                lineTo(38f * s, 142f * s)
                close()
            }
            drawPath(bottom, Color(0xFF1E392E))
        }
        if (lyric) {
            rotate(degrees = 7f, pivot = o(170f, 94f)) {
                drawRoundRect(
                    color = Color(0xFFE4F6C0),
                    topLeft = o(122f, 35f),
                    size = z(96f, 117f),
                    cornerRadius = CornerRadius(10f * s),
                )
                val lineColor = Color(0xFF41604A)
                val stroke = 5f * s
                drawLine(lineColor, o(140f, 57f), o(178f, 57f), strokeWidth = stroke)
                drawLine(lineColor, o(140f, 73f), o(196f, 73f), strokeWidth = stroke)
                drawLine(Color(0xFF88A453), o(140f, 88f), o(197f, 88f), strokeWidth = 9f * s)
                drawLine(lineColor, o(140f, 105f), o(196f, 105f), strokeWidth = stroke)
                drawLine(lineColor, o(140f, 121f), o(182f, 121f), strokeWidth = stroke)
                drawLine(lineColor, o(140f, 137f), o(190f, 137f), strokeWidth = stroke)
            }
        }
    }
}
