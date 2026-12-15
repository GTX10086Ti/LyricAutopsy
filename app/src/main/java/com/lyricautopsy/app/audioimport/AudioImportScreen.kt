package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.language.LanguageConfirmationSection
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.LanguageGate
import com.lyricautopsy.app.language.LanguagePackSection
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.library.ImportCancellationGate
import com.lyricautopsy.app.library.ImportRecoveryAction
import com.lyricautopsy.app.library.ImportStage
import com.lyricautopsy.app.library.ImportState
import com.lyricautopsy.app.library.ImportStateSaver
import com.lyricautopsy.app.library.isImportOperationInFlight
import com.lyricautopsy.app.library.TrackImportPersistenceSection
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcImportSection
import com.lyricautopsy.app.lyricimport.LrcLoadOutcome
import com.lyricautopsy.app.lyricimport.OpenLrcDocument
import com.lyricautopsy.app.lyricimport.previewRow
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleSummary
import com.lyricautopsy.app.trackbundle.TrackBundleSummarySection
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.toSummary
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PERMISSION_PERSISTED = "persisted"
private const val PERMISSION_NOT_PERSISTABLE = "not_persistable"
private const val PERMISSION_ERROR = "error"

/** Song Learning hosts the local audio import; no extra primary destination is added. */
@Composable
fun SongLearningScreen(
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
    onOpenTrack: (LibraryTrack) -> Unit = {},
    /** T14.10: optional source for the per-song grammar state badge in the library. */
    grammarPackStateSource: GrammarPackStateSource? = null,
    /**
     * Ticket 22 / P20: the locator a successful relink produced. The caller
     * supersedes the waveform decode prepared for the old bytes; the library,
     * clips and lyric lines are not part of this signal.
     */
    onAudioRelinked: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var savedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var savedFileName by rememberSaveable { mutableStateOf("") }
    var savedPermissionKey by rememberSaveable { mutableStateOf("") }
    var savedPermissionMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var savedLrcFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var savedLrcPreviewRows by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var savedLrcError by rememberSaveable { mutableStateOf<String?>(null) }
    var savedTrackBundleSummary by rememberSaveable { mutableStateOf<TrackBundleSummary?>(null) }
    var currentTrackBundle by remember { mutableStateOf<TrackBundle?>(null) }
    var languageDetection by remember { mutableStateOf<TrackLanguageDetection?>(null) }
    var selectedLanguageTag by rememberSaveable { mutableStateOf<String?>(null) }
    var mixedLanguageFlag by rememberSaveable { mutableStateOf(false) }
    // Detection only suggests a language; the user must confirm explicitly.
    var languageConfirmed by rememberSaveable { mutableStateOf(false) }
    var importState by rememberSaveable(stateSaver = ImportStateSaver) {
        mutableStateOf<ImportState>(ImportState.Waiting)
    }
    var relinkTrackId by remember { mutableStateOf<Long?>(null) }
    var lastRelinkTrackId by remember { mutableStateOf<Long?>(null) }
    var relinkFeedbackState by remember { mutableStateOf<ImportState?>(null) }
    var persistJob by remember { mutableStateOf<Job?>(null) }
    var parsingJob by remember { mutableStateOf<Job?>(null) }
    var audioValidationJob by remember { mutableStateOf<Job?>(null) }
    // A new run gets a new gate, so a stale job can never publish a result
    // into a fresh import session after cancellation.
    var importRun by remember { mutableStateOf(0) }
    val gate = remember(importRun) { ImportCancellationGate() }
    val scope = rememberCoroutineScope()

    fun currentAudioDraft(): AudioImportDraft? = savedUri?.let { uri ->
        AudioImportDraft(
            uriString = uri,
            fileName = savedFileName,
            permissionState = restorePermissionState(savedPermissionKey, savedPermissionMessage),
        )
    }

    fun clearLrcImportState() {
        savedLrcFileName = null
        savedLrcPreviewRows = emptyList()
        savedLrcError = null
        savedTrackBundleSummary = null
        currentTrackBundle = null
        languageDetection = null
        selectedLanguageTag = null
        mixedLanguageFlag = false
        languageConfirmed = false
    }

    /** Clears lyric drafts and progress but keeps a freshly selected audio draft. */
    fun clearImportDraftState() {
        parsingJob?.cancel()
        parsingJob = null
        clearLrcImportState()
        importState = if (currentAudioDraft()?.canProceedToLyrics == true) {
            ImportState.AudioChosen
        } else {
            ImportState.Waiting
        }
    }

    /**
     * Full cancellation / restart: audio draft, LRC draft, warnings, errors,
     * progress and both in-flight jobs all return to an empty WAITING session.
     */
    fun resetImport() {
        gate.cancel()
        audioValidationJob?.cancel()
        audioValidationJob = null
        persistJob?.cancel()
        persistJob = null
        parsingJob?.cancel()
        parsingJob = null
        savedUri = null
        savedFileName = ""
        savedPermissionKey = ""
        savedPermissionMessage = null
        relinkTrackId = null
        lastRelinkTrackId = null
        relinkFeedbackState = null
        clearLrcImportState()
        importState = ImportState.Waiting
        importRun += 1
    }

    LaunchedEffect(importState, currentTrackBundle) {
        if (currentTrackBundle == null &&
            (importState is ImportState.AudioChosen || importState is ImportState.Interrupted)
        ) {
            clearLrcImportState()
        }
    }

    val audioPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        if (result == null) return@rememberLauncherForActivityResult
        val run = importRun
        audioValidationJob = scope.launch {
            importState = ImportState.ValidatingAudio
            val draft = withContext(Dispatchers.IO) {
                audioImportDraftFactory.createDraft(
                    uriString = result.uriString,
                    grant = UriGrantSnapshot(
                        hasReadPermission = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                        canPersistReadPermission =
                            result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
                    ),
                )
            }
            if (run != importRun) return@launch
            savedUri = draft.uriString
            savedFileName = draft.fileName
            savedPermissionKey = draft.permissionState.storageKey()
            savedPermissionMessage = (draft.permissionState as? AudioUriPermissionState.Error)?.message
            clearImportDraftState()
            if (!draft.canProceedToLyrics) {
                importState = ImportState.Failure(
                    stage = ImportStage.AUDIO,
                    reason = savedPermissionMessage ?: "所选文件无法作为歌曲音频读取。",
                    recovery = ImportRecoveryAction.RESELECT_FILES,
                )
            }
        }
    }

    val relinkPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        val trackId = relinkTrackId
        relinkTrackId = null
        if (result == null || trackId == null) return@rememberLauncherForActivityResult
        lastRelinkTrackId = trackId
        relinkFeedbackState = null
        scope.launch {
            val draft = withContext(Dispatchers.IO) {
                audioImportDraftFactory.createDraft(
                    uriString = result.uriString,
                    grant = UriGrantSnapshot(
                        hasReadPermission = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                        canPersistReadPermission =
                            result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
                    ),
                )
            }
            relinkFeedbackState = when (
                val outcome = trackImportRepository.relinkMedia(trackId, draft)
            ) {
                is TrackRelinkResult.Success -> {
                    // Ticket 22: every successful relink refreshes the recording
                    // identity, so no later context can reuse the old peaks.
                    onAudioRelinked(draft.uriString)
                    ImportState.ActionSuccess(
                        "已重新关联音频；歌词与学习数据保持不变。",
                    )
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
        }
    }

    val lrcPicker = rememberLauncherForActivityResult(OpenLrcDocument()) { result ->
        if (result == null) {
            clearImportDraftState()
            return@rememberLauncherForActivityResult
        }
        parsingJob?.cancel()
        clearLrcImportState()
        importState = ImportState.Parsing
        val activeGate = gate
        val uriString = result.uriString
        val hasReadGrant =
            result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        parsingJob = scope.launch {
            try {
                // Reading and parsing happen off the main thread so PARSING is
                // a real, cancellable, visible state rather than a single frame.
                val outcome = withContext(Dispatchers.IO) {
                    lrcImportInteractor.load(uriString, hasReadGrant)
                }
                if (activeGate.isCancelled) return@launch
                currentCoroutineContext().ensureActive()
                when (outcome) {
                    is LrcLoadOutcome.Success -> {
                        val audioDraft = currentAudioDraft()
                        if (audioDraft == null || !audioDraft.canProceedToLyrics) {
                            val reason = "所选音频暂不可用，请重新选择音频文件后再导入。"
                            savedLrcFileName = outcome.fileName
                            savedLrcPreviewRows = outcome.result.lines.map { it.previewRow() }
                            savedLrcError = reason
                            savedTrackBundleSummary = null
                            currentTrackBundle = null
                            importState = ImportState.Failure(
                                stage = ImportStage.PARSING,
                                reason = reason,
                                recovery = ImportRecoveryAction.RESELECT_FILES,
                            )
                        } else {
                            val bundle = trackImporter.createBundle(
                                audioDraft = audioDraft,
                                lrcFileName = outcome.fileName,
                                lrcResult = outcome.result,
                            )
                            savedLrcFileName = outcome.fileName
                            savedLrcPreviewRows = outcome.result.lines.map { it.previewRow() }
                            savedLrcError = null
                            // Settle the import state before exposing the bundle so
                            // observers never see a draft while still marked Parsing.
                            importState = ImportState.LyricsParsed
                            savedTrackBundleSummary = bundle.toSummary()
                            currentTrackBundle = bundle
                            val detected = LanguageDetector.detect(
                                outcome.result.lines.map { it.text },
                            )
                            languageDetection = detected
                            // Preselect only a confident result as a *suggestion*;
                            // low confidence or an unknown language stays
                            // unselected. Neither case confirms the language, so
                            // the user must still act before saving.
                            selectedLanguageTag = detected.primaryLanguage
                                ?.takeIf {
                                    detected.confidence >=
                                        LanguageDetector.CONFIRMATION_CONFIDENCE_THRESHOLD
                                }
                                ?.tag
                            mixedLanguageFlag = detected.isMixed
                            languageConfirmed = false
                        }
                    }
                    is LrcLoadOutcome.Failure -> {
                        savedLrcFileName = outcome.fileName
                        savedLrcPreviewRows = emptyList()
                        savedLrcError = outcome.reason
                        savedTrackBundleSummary = null
                        currentTrackBundle = null
                        // A failed parse must not leave the previous run's
                        // detection behind; it would gate saving with stale data.
                        languageDetection = null
                        selectedLanguageTag = null
                        mixedLanguageFlag = false
                        languageConfirmed = false
                        importState = ImportState.Failure(
                            stage = ImportStage.PARSING,
                            reason = outcome.reason,
                            recovery = ImportRecoveryAction.RESELECT_FILES,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (currentCoroutineContext().isActive && !activeGate.isCancelled) {
                    savedLrcFileName = null
                    savedLrcPreviewRows = emptyList()
                    savedLrcError = exception.message
                    savedTrackBundleSummary = null
                    currentTrackBundle = null
                    // Same rule as the LRC failure branch: no stale detection.
                    languageDetection = null
                    selectedLanguageTag = null
                    mixedLanguageFlag = false
                    languageConfirmed = false
                    importState = ImportState.Failure(
                        stage = ImportStage.PARSING,
                        reason = exception.message ?: "解析歌词时发生未知错误",
                        recovery = ImportRecoveryAction.RESELECT_FILES,
                    )
                }
            }
        }
    }

    val draft = currentAudioDraft()
    val selectedLanguage = SupportedLanguage.fromTag(selectedLanguageTag)
    val languageGate = languageDetection?.let { detection ->
        LanguageGate(
            primaryLanguage = selectedLanguage,
            isMixedLanguage = mixedLanguageFlag,
            // Per-line languages stay the detection values; they are never
            // copied from the confirmed track primary language.
            lineLanguages = detection.lines.map { it.lineLanguage?.tag },
            confirmed = languageConfirmed,
        )
    }
    val packFlow = remember(languagePackRepository) {
        languagePackRepository?.packs ?: flowOf(emptyList())
    }
    val languagePacks by packFlow.collectAsState(initial = emptyList())

    Column(
        // The import form grows with the LRC preview, Track Bundle summary and
        // library list. Make every state and recovery action reachable instead
        // of clipping them below the screen.
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .testTag("song_learning_scroll_container"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (importState !is ImportState.Success) {
            val interactionsEnabled = !importState.isImportOperationInFlight()
            Text(
                text = contentProvider.summary(PrimaryDestination.SongLearning),
                style = MaterialTheme.typography.bodyLarge,
            )
            AudioImportDraftSection(
                draft = draft,
                onSelectAudio = {
                    if (!importState.isImportOperationInFlight()) {
                        resetImport()
                        audioPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
                    }
                },
                onCancel = { if (!importState.isImportOperationInFlight()) resetImport() },
                onNext = {
                    if (!importState.isImportOperationInFlight()) lrcPicker.launch(Unit)
                },
                interactionEnabled = interactionsEnabled,
            )
            LrcImportSection(
                audioSelected = draft?.canProceedToLyrics == true,
                fileName = savedLrcFileName,
                previewRows = savedLrcPreviewRows,
                errorMessage = savedLrcError,
                onReselectLyrics = {
                    if (!importState.isImportOperationInFlight()) lrcPicker.launch(Unit)
                },
                interactionEnabled = interactionsEnabled,
            )
            TrackBundleSummarySection(summary = savedTrackBundleSummary)
            languageDetection?.let { detection ->
                LanguageConfirmationSection(
                    detection = detection,
                    interactionEnabled = interactionsEnabled,
                    selectedLanguage = selectedLanguage,
                    isMixedLanguage = mixedLanguageFlag,
                    confirmed = languageConfirmed,
                    // Picking a language is itself an explicit confirmation.
                    onSelectLanguage = {
                        if (!importState.isImportOperationInFlight()) {
                            selectedLanguageTag = it.tag
                            languageConfirmed = true
                            importState = ImportState.LanguageConfirmed
                        }
                    },
                    onMixedLanguageChange = {
                        if (!importState.isImportOperationInFlight()) mixedLanguageFlag = it
                    },
                    onConfirmLanguage = {
                        if (!importState.isImportOperationInFlight()) {
                            languageConfirmed = true
                            importState = ImportState.LanguageConfirmed
                        }
                    },
                )
            }
        }
        TrackImportPersistenceSection(
            bundle = currentTrackBundle,
            repository = trackImportRepository,
            importState = importState,
            onImportStateChange = { importState = it },
            onReselectFiles = {
                resetImport()
                audioPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
            },
            onCancelImport = { resetImport() },
            onRetryRelink = {
                lastRelinkTrackId?.let { trackId ->
                    relinkFeedbackState = null
                    relinkTrackId = trackId
                    relinkPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
                }
            },
            relinkFeedbackState = relinkFeedbackState,
            onPersistJob = { persistJob = it },
            cancellationGate = gate,
            languageGate = languageGate,
            onRelinkTrack = { trackId ->
                relinkFeedbackState = null
                relinkTrackId = trackId
                relinkPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
            },
            onOpenTrack = onOpenTrack,
            onStartAnother = { resetImport() },
            grammarStateSource = grammarPackStateSource,
        )
        if (importState !is ImportState.Success) {
            LanguagePackSection(packs = languagePacks)
        }
    }
}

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
            StudySectionCard(modifier = Modifier.testTag("audio_selected_card")) {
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

private fun AudioUriPermissionState.storageKey(): String = when (this) {
    AudioUriPermissionState.Persisted -> PERMISSION_PERSISTED
    AudioUriPermissionState.NotPersistable -> PERMISSION_NOT_PERSISTABLE
    is AudioUriPermissionState.Error -> PERMISSION_ERROR
}

private fun restorePermissionState(
    key: String,
    message: String?,
): AudioUriPermissionState = when (key) {
    PERMISSION_PERSISTED -> AudioUriPermissionState.Persisted
    PERMISSION_NOT_PERSISTABLE -> AudioUriPermissionState.NotPersistable
    PERMISSION_ERROR -> AudioUriPermissionState.Error(message ?: "读取权限状态未知。")
    else -> AudioUriPermissionState.Error("读取权限状态未知。")
}

private fun AudioUriPermissionState.displayLabel(): String = when (this) {
    AudioUriPermissionState.Persisted -> "可持久读取"
    AudioUriPermissionState.NotPersistable -> "仅本次会话可读"
    is AudioUriPermissionState.Error -> message
}
