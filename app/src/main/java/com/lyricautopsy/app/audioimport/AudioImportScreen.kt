package com.lyricautopsy.app.audioimport

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.fileimport.AndroidPickerRouteResolver
import com.lyricautopsy.app.fileimport.IMPORT_ROUTE_PREFS_NAME
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.fileimport.SharedPreferencesImportRoutePreferencesStore
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.LanguagePackSection
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.library.ImportCancellationGate
import com.lyricautopsy.app.library.ImportRecoveryAction
import com.lyricautopsy.app.library.ImportStage
import com.lyricautopsy.app.library.ImportState
import com.lyricautopsy.app.library.ImportWriteOutcome
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.ReviewedImportChoice
import com.lyricautopsy.app.library.ReviewedImportOutcome
import com.lyricautopsy.app.library.ReviewedImportRequest
import com.lyricautopsy.app.library.TrackLibrarySection
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.library.statusText
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcLoadOutcome
import com.lyricautopsy.app.lyricimport.LYRIC_IMPORT_PREFS_NAME
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.lyricimport.SharedPreferencesLyricImportPreferencesStore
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
import java.util.UUID

private data class CachedReviewedImport(
    val audio: AudioImportDraft,
    val lrcFileName: String?,
    val lrcRawText: String,
    val languageTag: String,
    val mixedLanguage: Boolean,
    val reviewed: ReviewedLyrics,
    val bundle: TrackBundle,
) {
    fun matches(
        audio: AudioImportDraft,
        lrcFileName: String?,
        lrcRawText: String,
        languageTag: String,
        mixedLanguage: Boolean,
        reviewed: ReviewedLyrics,
    ): Boolean = this.audio == audio &&
        this.lrcFileName == lrcFileName &&
        this.lrcRawText == lrcRawText &&
        this.languageTag == languageTag &&
        this.mixedLanguage == mixedLanguage &&
        this.reviewed === reviewed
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
    /** Ticket 18: library row overflow → 歌词管理 for the same Song. */
    onOpenLyricManagement: (LibraryTrack) -> Unit = {},
    grammarPackStateSource: GrammarPackStateSource? = null,
    onAudioRelinked: (String) -> Unit = {},
    /** Reports when the full-screen flow wants the app shell to hide navigation. */
    onImportFlowFocusChanged: (Boolean) -> Unit = {},
    /** Last successful picker route per file kind; replaceable in tests. */
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    /** Last successfully saved lyric split rule and literal separator. */
    lyricImportPreferencesStore: LyricImportPreferencesStore? = null,
    /** Android handler resolution seam; replaceable in tests. */
    pickerRouteResolver: PickerRouteResolver? = null,
    /** Narrow seam for a temporarily unavailable LRC picker registry. */
    lrcRegistryProvider: (() -> ActivityResultRegistry?)? = null,
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    val routeStore = importRoutePreferencesStore ?: remember(appContext) {
        SharedPreferencesImportRoutePreferencesStore(
            appContext.getSharedPreferences(IMPORT_ROUTE_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    val lyricRuleStore = lyricImportPreferencesStore ?: remember(appContext) {
        SharedPreferencesLyricImportPreferencesStore(
            appContext.getSharedPreferences(LYRIC_IMPORT_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    val routeResolver = pickerRouteResolver ?: remember(appContext) {
        AndroidPickerRouteResolver(appContext)
    }
    val routePreferences by routeStore.preferences.collectAsState()
    var routeCheckTick by remember { mutableIntStateOf(0) }
    val audioOtherAppLabel = remember(routePreferences, routeCheckTick, routeResolver) {
        runCatching { routeResolver.otherAppHandler(ImportFileKind.AUDIO)?.label }.getOrNull()
    }
    val lyricOtherAppLabel = remember(routePreferences, routeCheckTick, routeResolver) {
        runCatching { routeResolver.otherAppHandler(ImportFileKind.LYRICS)?.label }.getOrNull()
    }
    val effectiveAudioRoute = routePreferences.audio.takeUnless {
        it == PickerRoute.OTHER_APP && audioOtherAppLabel == null
    } ?: PickerRoute.SYSTEM
    val effectiveLrcRoute = routePreferences.lyrics.takeUnless {
        it == PickerRoute.OTHER_APP && lyricOtherAppLabel == null
    } ?: PickerRoute.SYSTEM
    val activityResultRegistryOwner = LocalActivityResultRegistryOwner.current
    val pickerKeyPrefix = remember { UUID.randomUUID().toString() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var flowActive by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(stateSaver = SingleSongImportDraftSaver) {
        mutableStateOf(SingleSongImportDraft())
    }
    var sessionRun by remember { mutableIntStateOf(0) }
    val gate = remember(sessionRun) { ImportCancellationGate() }
    var audioJob by remember { mutableStateOf<Job?>(null) }
    var lrcJob by remember { mutableStateOf<Job?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    var cachedReviewedImport by remember { mutableStateOf<CachedReviewedImport?>(null) }
    var duplicateRequest by remember { mutableStateOf<ReviewedImportRequest?>(null) }
    var duplicateTargetTrackId by remember { mutableStateOf<Long?>(null) }
    var duplicateActionInFlight by remember { mutableStateOf(false) }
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

    // Build the immutable reviewed result from the preserved source and refresh
    // it when the audio/lyrics selection changes. Language confirmation only
    // updates the primary/mixed copy; rows, line languages and digest stay put.
    val reviewedBuild = remember(
        draft.lrcRawText,
        draft.lrcFileName,
        draft.audio,
        draft.splitRule,
        draft.customSeparator,
    ) {
        val sourceText = draft.lrcRawText ?: return@remember null
        if (draft.splitRuleError != null) return@remember null
        ReviewedLyricsBuilder.buildOutcome(
            sourceText = sourceText,
            audioFileName = draft.audio?.fileName ?: "",
            lyricsFileName = draft.lrcFileName,
            splitRule = draft.splitRule,
            separator = draft.activeSeparator,
        )
    }
    val reviewedBase: ReviewedLyrics? = when (val outcome = reviewedBuild) {
        is ReviewedLyricsBuilder.BuildOutcome.Success -> outcome.reviewed
        else -> null
    }
    val reviewedBuildError: String? = when (val outcome = reviewedBuild) {
        is ReviewedLyricsBuilder.BuildOutcome.RecoverableError -> outcome.message
        else -> null
    }
    val reviewed: ReviewedLyrics? = remember(reviewedBase, draft.languageTag, draft.mixedLanguage) {
        reviewedBase?.withLanguageConfirmation(draft.languageTag, draft.mixedLanguage)
    }
    val detection: TrackLanguageDetection? = remember(reviewedBase) {
        reviewedBase?.let { result ->
            LanguageDetector.detect(result.rows.map { row -> row.normalizedOriginal })
        }
    }
    val savedTrack: LibraryTrack? = draft.success?.let { success ->
        library?.firstOrNull { it.trackId == success.trackId }
    }

    // Library-only relink feedback stays outside the guided import flow.
    var relinkTrackId by remember { mutableStateOf<Long?>(null) }
    var lastRelinkTrackId by remember { mutableStateOf<Long?>(null) }
    var relinkFeedback by remember { mutableStateOf<ImportState?>(null) }
    var pendingRelink by remember { mutableStateOf<Pair<com.lyricautopsy.app.library.TrackRelinkPreview, AudioImportDraft>?>(null) }

    fun cancelActiveJobs() {
        gate.cancel()
        audioJob?.cancel()
        audioJob = null
        lrcJob?.cancel()
        lrcJob = null
        saveJob?.cancel()
        saveJob = null
        cachedReviewedImport = null
        sessionRun += 1
    }

    fun rememberLastRule(base: SingleSongImportDraft): SingleSongImportDraft {
        val saved = lyricRuleStore.preferences.value
        return base.withRememberedRule(saved.splitRule, saved.separator)
    }

    fun enterImportFlow() {
        cancelActiveJobs()
        draft = rememberLastRule(draft.freshRun())
        flowActive = true
    }

    fun exitToLibrary() {
        cancelActiveJobs()
        draft = draft.freshRun()
        flowActive = false
    }

    fun startAnotherImport() {
        cancelActiveJobs()
        draft = rememberLastRule(draft.startAnotherImport())
        flowActive = true
    }

    fun handleAudioResult(token: Long, result: AudioSelectionResult?) {
        // A callback from a superseded/cancelled launch carries an old token
        // and must not clear, validate, or advance the current draft.
        if (draft.audioRequestId != token) return
        if (draft.busy != ImportBusy.CHOOSING_AUDIO) return
        if (result == null) {
            draft = draft.cancelAudioPick()
            return
        }
        val requestId = token
        val usedRoute = draft.audioPendingRoute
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
                    routeStore.setRoute(ImportFileKind.AUDIO, usedRoute)
                    if (previous != candidate) cachedReviewedImport = null
                } else {
                    val detail = (candidate.permissionState as? AudioUriPermissionState.Error)?.message
                        ?.takeIf { it.isNotBlank() }
                        ?: "所选音频无法读取，请选择其他音频文件。"
                    val reason = fileSpecificMessage(candidate.fileName, detail)
                    draft = draft.failAudioValidation(requestId, reason)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                duplicateActionInFlight = false
                if (activeGate.isCancelled) return@launch
                if (draft.audioRequestId == requestId &&
                    draft.busy == ImportBusy.VALIDATING_AUDIO
                ) {
                    val detail = exception.message?.takeIf { it.isNotBlank() }
                        ?: "检查所选音频时发生未知错误，请重新选择音频。"
                    val fileName = draft.audio?.fileName
                    draft = draft.failAudioValidation(
                        requestId,
                        if (fileName != null) fileSpecificMessage(fileName, detail) else detail,
                    )
                }
            }
        }
    }

    fun handleLrcResult(token: Long, result: LrcSelectionResult?) {
        if (draft.lrcRequestId != token) return
        if (draft.busy != ImportBusy.CHOOSING_LYRICS) return
        if (result == null) {
            draft = draft.cancelLrcPick()
            return
        }
        val requestId = token
        val usedRoute = draft.lrcPendingRoute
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
                        routeStore.setRoute(ImportFileKind.LYRICS, usedRoute)
                        cachedReviewedImport = null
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
                val preview = trackImportRepository.previewRelink(trackId, candidate)
                    ?: run { relinkFeedback = ImportState.Failure(ImportStage.WRITING, "未找到需要更换音频的曲目。", ImportRecoveryAction.RELINK_AUDIO); return@launch }
                if (preview.impact.requiresWarning) {
                    pendingRelink = preview to candidate
                    return@launch
                }
                val outcome = trackImportRepository.confirmRelink(preview, candidate)
                relinkFeedback = when (outcome) {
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

    val relinkPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        handleRelinkResult(result)
    }

    fun launchAudioPicker(requested: PickerRoute) {
        if (draft.busy != null || draft.success != null) return
        val registry = runCatching { activityResultRegistryOwner?.activityResultRegistry }.getOrNull() ?: return
        val otherAppAvailable = runCatching {
            routeResolver.otherAppHandler(ImportFileKind.AUDIO) != null
        }.getOrDefault(false)
        val route = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            PickerRoute.SYSTEM
        } else {
            requested
        }
        val notice = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            NO_OTHER_APP_HANDLER_MESSAGE
        } else {
            null
        }
        val next = draft.requestAudioPick(route, notice)
        if (next.busy != ImportBusy.CHOOSING_AUDIO) return
        draft = next
        routeCheckTick += 1
        val token = draft.audioRequestId
        val key = "$pickerKeyPrefix:audio:$token:${route.name}"
        val holder = arrayOfNulls<ActivityResultLauncher<Array<String>>>(1)
        val launcher: ActivityResultLauncher<Array<String>> = if (route == PickerRoute.SYSTEM) {
            registry.register(key, OpenAudioDocument()) { result ->
                handleAudioResult(token, result)
                holder[0]?.let { mainHandler.post { it.unregister() } }
            }
        } else {
            registry.register(key, GetContentAudioDocument()) { result ->
                handleAudioResult(token, result)
                holder[0]?.let { mainHandler.post { it.unregister() } }
            }
        }
        holder[0] = launcher
        launcher.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
    }

    fun launchLrcPicker(requested: PickerRoute) {
        if (draft.busy != null || draft.success != null) return
        val registry = if (lrcRegistryProvider != null) lrcRegistryProvider()
            else runCatching { activityResultRegistryOwner?.activityResultRegistry }.getOrNull()
        if (registry == null) {
            draft = draft.failLrcPick(draft.lrcRequestId, "无法打开歌词选择器，请重试。")
            return
        }
        val otherAppAvailable = runCatching {
            routeResolver.otherAppHandler(ImportFileKind.LYRICS) != null
        }.getOrDefault(false)
        val route = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            PickerRoute.SYSTEM
        } else {
            requested
        }
        val notice = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            NO_OTHER_APP_HANDLER_MESSAGE
        } else {
            null
        }
        val next = draft.requestLrcPick(route, notice)
        if (next.busy != ImportBusy.CHOOSING_LYRICS) return
        draft = next
        routeCheckTick += 1
        val token = draft.lrcRequestId
        val key = "$pickerKeyPrefix:lrc:$token:${route.name}"
        if (!com.lyricautopsy.app.fileimport.launchLrcPicker(
                registry, key, route == PickerRoute.SYSTEM, mainHandler,
            ) { result -> handleLrcResult(token, result) }
        ) {
            draft = draft.failLrcPick(token, "无法打开歌词选择器，请重试。")
        }
    }

    fun openRouteSheet(kind: ImportFileKind) {
        if (draft.busy != null || draft.success != null) return
        routeCheckTick += 1
        draft = draft.openRouteSheet(kind)
    }

    fun selectRoute(kind: ImportFileKind, route: PickerRoute) {
        draft = draft.dismissRouteSheet()
        when (kind) {
            ImportFileKind.AUDIO -> launchAudioPicker(route)
            ImportFileKind.LYRICS -> launchLrcPicker(route)
            ImportFileKind.VOCABULARY -> Unit
        }
    }

    fun startSaving(
        decisionRequest: ReviewedImportRequest? = null,
        decision: ReviewedImportChoice? = null,
        targetTrackId: Long? = null,
    ) {
        if (draft.busy != null || draft.success != null) return
        val audio = draft.audio ?: return
        val fileName = draft.lrcFileName
        val rawText = draft.lrcRawText ?: return
        val languageTag = draft.languageTag ?: return
        val mixed = draft.mixedLanguage
        val reviewedForSave = reviewed ?: return
        if (draft.splitRuleError != null ||
            reviewedBuildError != null ||
            reviewedForSave.splitRule != draft.splitRule ||
            reviewedForSave.separator != draft.activeSeparator ||
            reviewedForSave.primaryLanguage != languageTag ||
            reviewedForSave.isMixedLanguage != mixed
        ) {
            return
        }
        val activeGate = gate
        draft = draft.beginSaving()
        if (draft.busy != ImportBusy.SAVING) return
        saveJob?.cancel()
        saveJob = scope.launch {
            try {
                // Reuse the exact immutable reviewed result and bundle across
                // retries; only a changed selection/language builds a new one.
                val cached = cachedReviewedImport
                val prepared = if (cached != null && cached.matches(
                        audio = audio,
                        lrcFileName = fileName,
                        lrcRawText = rawText,
                        languageTag = languageTag,
                        mixedLanguage = mixed,
                        reviewed = reviewedForSave,
                    )
                ) {
                    cached
                } else {
                    val bundle = withContext(Dispatchers.IO) {
                        trackImporter.createBundle(audio, fileName, reviewedForSave.parseResult)
                    }
                    CachedReviewedImport(
                        audio = audio,
                        lrcFileName = fileName,
                        lrcRawText = rawText,
                        languageTag = languageTag,
                        mixedLanguage = mixed,
                        reviewed = reviewedForSave,
                        bundle = bundle,
                    ).also { cachedReviewedImport = it }
                }
                val outcome = when (val tracked = activeGate.runTracked {
                    trackImportRepository.decideReviewed(
                        prepared.bundle, prepared.reviewed, decisionRequest, decision, targetTrackId,
                    )
                }) {
                    ImportWriteOutcome.CancelledBeforeWrite -> return@launch
                    is ImportWriteOutcome.CancelledAfterCommit -> {
                        // The write committed before cancellation; it is a
                        // completed record, not a rollback. Never publish it as
                        // success into a cancelled/discarded run.
                        return@launch
                    }
                    is ImportWriteOutcome.Committed -> tracked.value
                }
                currentCoroutineContext().ensureActive()
                if (decisionRequest != null && duplicateRequest?.token != decisionRequest.token) return@launch
                if (draft.busy != ImportBusy.SAVING) return@launch
                if (outcome is ReviewedImportOutcome.NeedsDecision) {
                    duplicateActionInFlight = false
                    if (decisionRequest == null || decisionRequest.token == outcome.request.token) {
                        duplicateRequest = outcome.request
                        duplicateTargetTrackId = outcome.request.candidates
                            .sortedByDescending { it.exactLyrics }.firstOrNull()?.trackId
                    }
                    draft = draft.returnToReviewAfterReuseOffer()
                    return@launch
                }
                if (outcome is ReviewedImportOutcome.Cancelled) {
                    duplicateActionInFlight = false
                    duplicateRequest = null
                    draft = draft.returnToReviewAfterReuseOffer()
                    return@launch
                }
                if (outcome is ReviewedImportOutcome.Opened) {
                    duplicateActionInFlight = false
                    val track = library?.firstOrNull { it.trackId == outcome.trackId }
                    duplicateRequest = null
                    draft = draft.returnToReviewAfterReuseOffer()
                    if (track != null) {
                        exitToLibrary()
                        onOpenTrack(track)
                    }
                    return@launch
                }
                if (outcome is ReviewedImportOutcome.Rejected) {
                    duplicateActionInFlight = false
                    draft = draft.failSaving(outcome.message)
                    return@launch
                }
                if (outcome is ReviewedImportOutcome.Saved) {
                    lyricRuleStore.setRule(
                        prepared.reviewed.splitRule,
                        prepared.reviewed.separator,
                    )
                }
                fun savedTitle(trackId: Long): String = SongDisplayName.title(
                    library?.firstOrNull { it.trackId == trackId }?.title ?: prepared.bundle.title,
                    audioFileName = audio.fileName,
                )
                val success = when (outcome) {
                    is ReviewedImportOutcome.Saved -> ImportedSongSuccess(
                        trackId = outcome.trackId,
                        externalUuid = outcome.externalUuid,
                        title = savedTitle(outcome.trackId),
                        languageTag = languageTag,
                        isMixedLanguage = mixed,
                        message = "歌曲已保存到本机曲库。",
                    )
                    else -> return@launch
                }
                duplicateRequest = null
                duplicateActionInFlight = false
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

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    fun handleBack() {
        if (imeVisible) {
            keyboardController?.hide()
            focusManager.clearFocus()
            return
        }
        when {
            draft.discardConfirmOpen -> draft = draft.dismissDiscardConfirm()
            draft.routeSheetKind != null -> draft = draft.dismissRouteSheet()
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

    pendingRelink?.let { (preview, candidate) ->
        com.lyricautopsy.app.library.RelinkWarningDialog(preview, onCancel = { pendingRelink = null }, onConfirm = { pendingRelink = null; scope.launch {
                val outcome = runCatching { trackImportRepository.confirmRelink(preview, candidate) }.getOrElse {
                    TrackRelinkResult.Rejected(preview.trackId, com.lyricautopsy.app.data.MediaHealthState.ERROR, it.message ?: "重新关联失败")
                }
                when (outcome) {
                    is TrackRelinkResult.Success -> { onAudioRelinked(candidate.uriString); relinkFeedback = ImportState.ActionSuccess("已重新关联音频；歌词与学习数据保持不变。") }
                    is TrackRelinkResult.Rejected -> relinkFeedback = ImportState.Failure(ImportStage.WRITING, outcome.reason, ImportRecoveryAction.RELINK_AUDIO)
                    TrackRelinkResult.TrackNotFound -> relinkFeedback = ImportState.Failure(ImportStage.WRITING, "未找到需要更换音频的曲目。", ImportRecoveryAction.RELINK_AUDIO)
                }
            } })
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
                onOpenLyricManagement = onOpenLyricManagement,
                grammarStateSource = grammarPackStateSource,
                interactionsEnabled = true,
            )
            LanguagePackSection(packs = languagePacks)
        }
    } else {
        SingleSongImportFlow(
            draft = draft,
            reviewed = reviewed,
            reviewedBuildError = reviewedBuildError,
            detection = detection,
            savedTrack = savedTrack,
            onToolbarBack = { handleBack() },
            onToolbarClose = { handleCloseOrFirstStepBack() },
            onPickAudio = { launchAudioPicker(routePreferences.audio) },
            onPickLyrics = { launchLrcPicker(routePreferences.lyrics) },
            onContinue = { draft = draft.continueToNextStep() },
            onConfirmLanguage = { draft = draft.confirmLanguage() },
            onOpenLanguageSheet = {
                if (draft.busy == null) draft = draft.openLanguageSheet()
            },
            onCloseLanguageSheet = { draft = draft.dismissLanguageSheet() },
            onChooseSheetLanguage = { draft = draft.chooseSheetLanguage(it) },
            onToggleSheetMixed = { draft = draft.toggleSheetMixed() },
            onApplyLanguageSheet = {
                val before = draft
                draft = draft.applyLanguageSheet()
                if (before.languageTag != draft.languageTag ||
                    before.mixedLanguage != draft.mixedLanguage
                ) {
                    cachedReviewedImport = null
                }
            },
            onConfirmImport = { startSaving() },
            onRetryImport = { startSaving() },
            onSelectSplitRule = { rule ->
                val before = draft
                draft = draft.selectSplitRule(rule)
                if (before.splitRule != draft.splitRule) cachedReviewedImport = null
            },
            onChangeCustomSeparator = { value ->
                val before = draft
                draft = draft.changeCustomSeparator(value)
                if (before.customSeparator != draft.customSeparator) cachedReviewedImport = null
            },
            onDismissDiscard = { draft = draft.dismissDiscardConfirm() },
            onConfirmDiscard = { exitToLibrary() },
            onOpenSavedTrack = {
                savedTrack?.let { track ->
                    exitToLibrary()
                    onOpenTrack(track)
                }
            },
            onContinueImport = { startAnotherImport() },
            audioRoute = effectiveAudioRoute,
            lrcRoute = effectiveLrcRoute,
            routeSheetState = draft.routeSheetKind?.let { kind ->
                RouteSheetUiState(
                    kind = kind,
                    currentRoute = if (kind == ImportFileKind.AUDIO) {
                        effectiveAudioRoute
                    } else {
                        effectiveLrcRoute
                    },
                    otherAppHandlerLabel = if (kind == ImportFileKind.AUDIO) {
                        audioOtherAppLabel
                    } else {
                        lyricOtherAppLabel
                    },
                )
            },
            onOpenRouteSheet = { kind -> openRouteSheet(kind) },
            onSelectRoute = { kind, route -> selectRoute(kind, route) },
            onDismissRouteSheet = { draft = draft.dismissRouteSheet() },
            modifier = modifier,
        )
    }

    duplicateRequest?.let { request ->
        val orderedCandidates = request.candidates.sortedByDescending { it.exactLyrics }
        AlertDialog(
            onDismissRequest = {
                if (!duplicateActionInFlight) {
                    duplicateRequest = null
                    duplicateTargetTrackId = null
                    draft = draft.returnToReviewAfterReuseOffer()
                }
            },
            title = { Text("发现可能重复的歌曲") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (request.evidenceUncertain) "录音证据不足，可能是已有歌曲。请选择处理方式。"
                        else "已验证录音相同。请选择要打开或添加歌词的歌曲。",
                    )
                    Column(
                        modifier = Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                    ) {
                        orderedCandidates.forEach { candidate ->
                            val selected = duplicateTargetTrackId == candidate.trackId
                            TextButton(
                                onClick = { duplicateTargetTrackId = candidate.trackId },
                                enabled = !duplicateActionInFlight,
                                modifier = Modifier.testTag("duplicate_target_${candidate.trackId}"),
                            ) {
                                val marker = if (request.evidenceUncertain) " · 证据不足"
                                    else if (candidate.exactLyrics) " · 歌词相同" else " · 歌词不同"
                                Text(
                                    (if (selected) "✓ " else "") + (candidate.title ?: "歌曲 ${candidate.trackId}") + marker,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Column {
                    if (orderedCandidates.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                duplicateActionInFlight = true
                                startSaving(request, ReviewedImportChoice.OPEN_EXISTING, duplicateTargetTrackId)
                            },
                            enabled = !duplicateActionInFlight,
                            modifier = Modifier.fillMaxWidth().testTag("duplicate_open_existing"),
                        ) { Text("打开现有歌曲") }
                        TextButton(
                            onClick = {
                                duplicateActionInFlight = true
                                startSaving(request, ReviewedImportChoice.ADD_VERSION, duplicateTargetTrackId)
                            },
                            enabled = !duplicateActionInFlight && orderedCandidates.none {
                                it.trackId == duplicateTargetTrackId && it.exactLyrics
                            },
                            modifier = Modifier.fillMaxWidth().testTag("duplicate_add_version"),
                        ) { Text("添加歌词版本") }
                    }
                    TextButton(
                        onClick = {
                            duplicateActionInFlight = true
                            startSaving(request, ReviewedImportChoice.SAVE_INDEPENDENT)
                        },
                        enabled = !duplicateActionInFlight,
                        modifier = Modifier.fillMaxWidth().testTag("duplicate_save_independent"),
                    ) { Text("独立保存") }
                    TextButton(
                        enabled = !duplicateActionInFlight,
                        onClick = {
                            duplicateRequest = null
                            duplicateTargetTrackId = null
                            draft = draft.returnToReviewAfterReuseOffer()
                        },
                        modifier = Modifier.fillMaxWidth().testTag("duplicate_cancel"),
                    ) { Text("取消") }
                }
            },
            modifier = Modifier.testTag("duplicate_decision_dialog"),
        )
    }
}

private fun fileSpecificMessage(fileName: String, detail: String): String =
    if (fileName.isBlank() || fileName == "未知文件名") detail else "$fileName：$detail"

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
