package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.LanguagePackSection
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.library.ImportCancellationGate
import com.lyricautopsy.app.library.ImportRecoveryAction
import com.lyricautopsy.app.library.ImportStage
import com.lyricautopsy.app.library.ImportState
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackLibrarySection
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.library.statusText
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcLoadOutcome
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.LrcParser
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.OpenLrcDocument
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.TertiaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CachedBundle(
    val audio: AudioImportDraft,
    val lrcFileName: String?,
    val lrcRawText: String,
    val bundle: TrackBundle,
) {
    fun matches(
        audio: AudioImportDraft,
        lrcFileName: String?,
        lrcRawText: String,
    ): Boolean = this.audio == audio &&
        this.lrcFileName == lrcFileName &&
        this.lrcRawText == lrcRawText
}

/**
 * Song Learning hosts the local library and the full-screen guided import.
 *
 * The library entry (导入歌曲) opens the three-step flow: 音频 → 歌词 → 核对.
 * Destination navigation, library rows and language pack management stay
 * outside the flow. One saveable [SingleSongImportDraft] owns every accepted
 * picker result above the picker callbacks; callbacks only submit candidates.
 */
@Composable
fun SongLearningScreen(
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
    onOpenTrack: (LibraryTrack) -> Unit = {},
    grammarPackStateSource: GrammarPackStateSource? = null,
    onAudioRelinked: (String) -> Unit = {},
    /** Reports when the full-screen flow wants the app shell to hide navigation. */
    onImportFlowFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var flowActive by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(stateSaver = SingleSongImportDraftSaver) {
        mutableStateOf(SingleSongImportDraft())
    }
    var sessionRun by remember { mutableIntStateOf(0) }
    val gate = remember(sessionRun) { ImportCancellationGate() }
    var audioJob by remember { mutableStateOf<Job?>(null) }
    var lrcJob by remember { mutableStateOf<Job?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    var cachedBundle by remember { mutableStateOf<CachedBundle?>(null) }
    val scope = rememberCoroutineScope()

    // Library data for the entry screen and the success screen's 打开歌曲.
    val libraryFlow = remember(trackImportRepository) {
        trackImportRepository.library.map<List<LibraryTrack>, List<LibraryTrack>?> { tracks -> tracks }
    }
    val library by libraryFlow.collectAsState(initial = null)
    val packFlow = remember(languagePackRepository) {
        languagePackRepository?.packs ?: flowOf(emptyList())
    }
    val languagePacks: List<LanguagePackEntity> by packFlow.collectAsState(initial = emptyList())
    LaunchedEffect(trackImportRepository) {
        runCatching { trackImportRepository.refreshLibraryMediaHealth() }
    }

    // Re-derive the accepted preview from the preserved source so recreation
    // never loses the reviewed lines or their detected language suggestion.
    val lrcResult: LrcParseResult? = remember(draft.lrcRawText) {
        draft.lrcRawText?.let { text ->
            (LrcParser.parse(text) as? LrcParseOutcome.Success)?.result
        }
    }
    val detection: TrackLanguageDetection? = remember(lrcResult) {
        lrcResult?.let { result -> LanguageDetector.detect(result.lines.map { it.text }) }
    }
    val savedTrack: LibraryTrack? = draft.success?.let { success ->
        library?.firstOrNull { it.trackId == success.trackId }
    }

    // Library-only relink feedback stays outside the guided import flow.
    var relinkTrackId by remember { mutableStateOf<Long?>(null) }
    var lastRelinkTrackId by remember { mutableStateOf<Long?>(null) }
    var relinkFeedback by remember { mutableStateOf<ImportState?>(null) }

    fun cancelActiveJobs() {
        gate.cancel()
        audioJob?.cancel()
        audioJob = null
        lrcJob?.cancel()
        lrcJob = null
        saveJob?.cancel()
        saveJob = null
        cachedBundle = null
        sessionRun += 1
    }

    fun enterImportFlow() {
        cancelActiveJobs()
        draft = draft.freshRun()
        flowActive = true
    }

    fun exitToLibrary() {
        cancelActiveJobs()
        draft = draft.freshRun()
        flowActive = false
    }

    fun startAnotherImport() {
        cancelActiveJobs()
        draft = draft.startAnotherImport()
        flowActive = true
    }

    fun handleAudioResult(result: AudioSelectionResult?) {
        if (result == null) {
            draft = draft.cancelAudioPick()
            return
        }
        if (draft.busy != ImportBusy.CHOOSING_AUDIO) return
        val requestId = draft.audioRequestId
        draft = draft.beginAudioValidation()
        val activeGate = gate
        audioJob?.cancel()
        audioJob = scope.launch {
            try {
                val candidate = withContext(Dispatchers.IO) {
                    audioImportDraftFactory.createDraft(
                        uriString = result.uriString,
                        grant = UriGrantSnapshot(
                            hasReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                            canPersistReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
                        ),
                    )
                }
                if (activeGate.isCancelled) return@launch
                if (draft.audioRequestId != requestId ||
                    draft.busy != ImportBusy.VALIDATING_AUDIO
                ) {
                    return@launch
                }
                if (candidate.canProceedToLyrics) {
                    val previous = draft.audio
                    draft = draft.completeAudioValidation(requestId, candidate)
                    if (previous != candidate) cachedBundle = null
                } else {
                    val reason = (candidate.permissionState as? AudioUriPermissionState.Error)?.message
                        ?.takeIf { it.isNotBlank() }
                        ?: "所选音频无法读取，请选择其他音频文件。"
                    draft = draft.failAudioValidation(requestId, reason)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (activeGate.isCancelled) return@launch
                if (draft.audioRequestId == requestId &&
                    draft.busy == ImportBusy.VALIDATING_AUDIO
                ) {
                    draft = draft.failAudioValidation(
                        requestId,
                        exception.message?.takeIf { it.isNotBlank() }
                            ?: "检查所选音频时发生未知错误，请重新选择音频。",
                    )
                }
            }
        }
    }

    fun handleLrcResult(result: LrcSelectionResult?) {
        if (result == null) {
            draft = draft.cancelLrcPick()
            return
        }
        if (draft.busy != ImportBusy.CHOOSING_LYRICS) return
        val requestId = draft.lrcRequestId
        val uriString = result.uriString
        val hasReadGrant = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        draft = draft.beginLrcLoad()
        val activeGate = gate
        lrcJob?.cancel()
        lrcJob = scope.launch {
            try {
                val outcome = withContext(Dispatchers.IO) {
                    lrcImportInteractor.load(uriString, hasReadGrant)
                }
                if (activeGate.isCancelled) return@launch
                if (draft.lrcRequestId != requestId ||
                    draft.busy != ImportBusy.LOADING_LYRICS
                ) {
                    return@launch
                }
                when (outcome) {
                    is LrcLoadOutcome.Success -> {
                        val detected = LanguageDetector.detect(outcome.result.lines.map { it.text })
                        val suggestion = detected.primaryLanguage
                            ?.takeIf {
                                detected.confidence >= LanguageDetector.CONFIRMATION_CONFIDENCE_THRESHOLD
                            }
                            ?.tag
                        val rawText = outcome.rawText.ifEmpty {
                            outcome.result.lines.joinToString("\n") { it.rawLine }
                        }
                        draft = draft.completeLrcLoad(
                            requestId = requestId,
                            uriString = uriString,
                            fileName = outcome.fileName,
                            rawText = rawText,
                            suggestedLanguageTag = suggestion,
                            suggestedMixed = detected.isMixed,
                        )
                        cachedBundle = null
                    }
                    is LrcLoadOutcome.Failure -> {
                        val reason = outcome.fileName?.let { "${it}：${outcome.reason}" }
                            ?: outcome.reason
                        draft = draft.failLrcLoad(requestId, reason)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (activeGate.isCancelled) return@launch
                if (draft.lrcRequestId == requestId &&
                    draft.busy == ImportBusy.LOADING_LYRICS
                ) {
                    draft = draft.failLrcLoad(
                        requestId,
                        exception.message?.takeIf { it.isNotBlank() }
                            ?: "解析歌词时发生未知错误，请重新选择 LRC。",
                    )
                }
            }
        }
    }

    fun handleRelinkResult(result: AudioSelectionResult?) {
        val trackId = relinkTrackId
        relinkTrackId = null
        if (result == null || trackId == null) return
        lastRelinkTrackId = trackId
        relinkFeedback = null
        scope.launch {
            try {
                val candidate = withContext(Dispatchers.IO) {
                    audioImportDraftFactory.createDraft(
                        uriString = result.uriString,
                        grant = UriGrantSnapshot(
                            hasReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                            canPersistReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
                        ),
                    )
                }
                relinkFeedback = when (
                    val outcome = trackImportRepository.relinkMedia(trackId, candidate)
                ) {
                    is TrackRelinkResult.Success -> {
                        onAudioRelinked(candidate.uriString)
                        ImportState.ActionSuccess("已重新关联音频；歌词与学习数据保持不变。")
                    }
                    is TrackRelinkResult.Rejected -> ImportState.Failure(
                        stage = ImportStage.WRITING,
                        reason = outcome.reason,
                        recovery = ImportRecoveryAction.RELINK_AUDIO,
                    )
                    TrackRelinkResult.TrackNotFound -> ImportState.Failure(
                        stage = ImportStage.WRITING,
                        reason = "未找到需要重新关联的曲目。",
                        recovery = ImportRecoveryAction.RELINK_AUDIO,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                relinkFeedback = ImportState.Failure(
                    stage = ImportStage.WRITING,
                    reason = exception.message?.takeIf { it.isNotBlank() }
                        ?: "重新关联音频时发生未知错误。",
                    recovery = ImportRecoveryAction.RELINK_AUDIO,
                )
            }
        }
    }

    val audioPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        handleAudioResult(result)
    }
    val lrcPicker = rememberLauncherForActivityResult(OpenLrcDocument()) { result ->
        handleLrcResult(result)
    }
    val relinkPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        handleRelinkResult(result)
    }

    fun launchAudioPicker() {
        if (draft.busy != null || draft.success != null) return
        val next = draft.requestAudioPick()
        if (next.busy != ImportBusy.CHOOSING_AUDIO) return
        draft = next
        audioPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
    }

    fun launchLrcPicker() {
        if (draft.busy != null || draft.success != null) return
        val next = draft.requestLrcPick()
        if (next.busy != ImportBusy.CHOOSING_LYRICS) return
        draft = next
        lrcPicker.launch(Unit)
    }

    fun startSaving() {
        if (draft.busy != null || draft.success != null) return
        val audio = draft.audio ?: return
        val fileName = draft.lrcFileName
        val rawText = draft.lrcRawText ?: return
        val languageTag = draft.languageTag ?: return
        val mixed = draft.mixedLanguage
        val result = lrcResult ?: return
        val lineLanguages = detection?.lineLanguages
        val activeGate = gate
        draft = draft.beginSaving()
        if (draft.busy != ImportBusy.SAVING) return
        saveJob?.cancel()
        saveJob = scope.launch {
            try {
                val bundle = cachedBundle
                    ?.takeIf { it.matches(audio, fileName, rawText) }
                    ?.bundle
                    ?: withContext(Dispatchers.IO) {
                        trackImporter.createBundle(audio, fileName, result)
                    }.also { built ->
                        cachedBundle = CachedBundle(audio, fileName, rawText, built)
                    }
                val outcome = activeGate.runIfActive {
                    trackImportRepository.persist(
                        bundle = bundle,
                        primaryLanguage = languageTag,
                        isMixedLanguage = mixed,
                        lineLanguages = lineLanguages,
                    )
                } ?: run {
                    // The run was cancelled (discard/reset): never publish success.
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                if (draft.busy != ImportBusy.SAVING) return@launch
                fun savedTitle(trackId: Long): String = SongDisplayName.title(
                    library?.firstOrNull { it.trackId == trackId }?.title ?: bundle.title,
                    audioFileName = audio.fileName,
                )
                val success = when (outcome) {
                    is TrackImportResult.Saved -> ImportedSongSuccess(
                        trackId = outcome.trackId,
                        externalUuid = outcome.externalUuid,
                        title = savedTitle(outcome.trackId),
                        languageTag = languageTag,
                        isMixedLanguage = mixed,
                        message = "歌曲已保存到本机曲库。",
                    )
                    is TrackImportResult.Duplicate -> ImportedSongSuccess(
                        trackId = outcome.trackId,
                        externalUuid = outcome.externalUuid,
                        title = savedTitle(outcome.trackId),
                        languageTag = languageTag,
                        isMixedLanguage = mixed,
                        message = "已找到这首歌曲的本机记录。",
                    )
                }
                draft = draft.completeSaving(success)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (activeGate.isCancelled) return@launch
                if (draft.busy == ImportBusy.SAVING) {
                    draft = draft.failSaving(
                        exception.message?.takeIf { it.isNotBlank() }
                            ?: "写入本机曲库失败，请重试导入。",
                    )
                }
            }
        }
    }

    fun handleCloseOrFirstStepBack() {
        if (draft.busy != null || draft.success != null) return
        if (draft.isEmptyDraft) {
            exitToLibrary()
        } else {
            draft = draft.requestClose()
        }
    }

    fun handleBack() {
        when {
            draft.discardConfirmOpen -> draft = draft.dismissDiscardConfirm()
            draft.languageSheetOpen -> draft = draft.dismissLanguageSheet()
            draft.success != null -> exitToLibrary()
            draft.busy != null -> Unit
            draft.step == SingleSongImportStep.REVIEW ||
                draft.step == SingleSongImportStep.LYRICS ->
                draft = draft.goPreviousStep()
            else -> handleCloseOrFirstStepBack()
        }
    }

    BackHandler(enabled = flowActive) {
        handleBack()
    }

    LaunchedEffect(flowActive) {
        onImportFlowFocusChanged(flowActive)
    }
    DisposableEffect(Unit) {
        onDispose { onImportFlowFocusChanged(false) }
    }

    if (!flowActive) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .testTag("song_learning_scroll_container"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = contentProvider.summary(PrimaryDestination.SongLearning),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "导入歌曲",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .testTag("audio_import_title")
                    .semantics { heading() },
            )
            Text(
                text = "支持 MP3、FLAC 等常见格式。音频留在原位置，不会复制文件。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PrimaryStudyButton(
                onClick = { enterImportFlow() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_import_song"),
            ) {
                Text("导入歌曲")
            }
            relinkFeedback?.let { state ->
                state.statusText()?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (state is ImportState.Failure) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.testTag("relink_status"),
                    )
                }
                if (state is ImportState.Failure &&
                    state.recovery == ImportRecoveryAction.RELINK_AUDIO
                ) {
                    TextButton(
                        onClick = {
                            lastRelinkTrackId?.let { trackId ->
                                relinkFeedback = null
                                relinkTrackId = trackId
                                relinkPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
                            }
                        },
                        modifier = Modifier.testTag("retry_relink"),
                    ) {
                        Text("重试重新关联")
                    }
                }
            }
            TrackLibrarySection(
                items = library.orEmpty(),
                isLoading = library == null,
                onRelinkTrack = { trackId ->
                    relinkFeedback = null
                    relinkTrackId = trackId
                    relinkPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
                },
                onOpenTrack = onOpenTrack,
                grammarStateSource = grammarPackStateSource,
                interactionsEnabled = true,
            )
            LanguagePackSection(packs = languagePacks)
        }
    } else {
        SingleSongImportFlow(
            draft = draft,
            lrcResult = lrcResult,
            detection = detection,
            savedTrack = savedTrack,
            onToolbarBack = { handleBack() },
            onToolbarClose = { handleCloseOrFirstStepBack() },
            onPickAudio = { launchAudioPicker() },
            onPickLyrics = { launchLrcPicker() },
            onContinue = { draft = draft.continueToNextStep() },
            onConfirmLanguage = { draft = draft.confirmLanguage() },
            onOpenLanguageSheet = {
                if (draft.busy == null) draft = draft.openLanguageSheet()
            },
            onCloseLanguageSheet = { draft = draft.dismissLanguageSheet() },
            onChooseSheetLanguage = { draft = draft.chooseSheetLanguage(it) },
            onToggleSheetMixed = { draft = draft.toggleSheetMixed() },
            onApplyLanguageSheet = { draft = draft.applyLanguageSheet() },
            onConfirmImport = { startSaving() },
            onRetryImport = { startSaving() },
            onDismissDiscard = { draft = draft.dismissDiscardConfirm() },
            onConfirmDiscard = { exitToLibrary() },
            onOpenSavedTrack = {
                savedTrack?.let { track ->
                    exitToLibrary()
                    onOpenTrack(track)
                }
            },
            onContinueImport = { startAnotherImport() },
            modifier = modifier,
        )
    }
}

/** Legacy inline audio section kept for direct component tests and previews. */
@Composable
fun AudioImportDraftSection(
    draft: AudioImportDraft?,
    onSelectAudio: () -> Unit,
    onCancel: () -> Unit,
    onNext: () -> Unit,
    interactionEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "导入歌曲",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .testTag("audio_import_title")
                .semantics { heading() },
        )
        Text(
            text = "支持 MP3、FLAC 及常见音频格式。文件保留在本机。",
            style = MaterialTheme.typography.bodyMedium,
        )
        if (draft == null) {
            PrimaryStudyButton(
                onClick = onSelectAudio,
                enabled = interactionEnabled,
                modifier = Modifier.fillMaxWidth().testTag("select_audio"),
            ) { Text("选择本地音频") }
        }

        if (draft == null) {
            Text(
                text = "尚未选择音频；选择后才能进入下一步。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("audio_import_hint"),
            )
        } else {
            com.lyricautopsy.app.ui.StudySectionCard(
                modifier = Modifier.testTag("audio_selected_card"),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "文件名：${draft.fileName}",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("audio_file_name"),
                    )
                    Text(
                        text = "读取权限：${draft.permissionState.displayLabel()}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (draft.permissionState is AudioUriPermissionState.Error) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.testTag("audio_uri_status"),
                    )
                    TertiaryStudyButton(
                        onClick = onSelectAudio,
                        enabled = interactionEnabled,
                        modifier = Modifier.fillMaxWidth().testTag("select_audio"),
                    ) { Text("重新选择音频") }
                }
            }
            TertiaryStudyButton(
                onClick = onCancel,
                enabled = interactionEnabled,
                modifier = Modifier.testTag("cancel_audio_selection"),
            ) {
                Text("取消选择")
            }
        }

        PrimaryStudyButton(
            onClick = onNext,
            enabled = interactionEnabled && draft?.canProceedToLyrics == true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("next_import_step"),
        ) {
            Text("下一步：选择 LRC")
        }
    }
}

private fun AudioUriPermissionState.displayLabel(): String = when (this) {
    AudioUriPermissionState.Persisted -> "可持久读取"
    AudioUriPermissionState.NotPersistable -> "仅本次会话可读"
    is AudioUriPermissionState.Error -> message
}
