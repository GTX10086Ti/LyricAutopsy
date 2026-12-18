package com.lyricautopsy.app.library

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import com.lyricautopsy.app.audioimport.ImportBusy
import com.lyricautopsy.app.audioimport.ImportErrorNotice
import com.lyricautopsy.app.audioimport.LyricReviewContent
import com.lyricautopsy.app.audioimport.LyricLanguageSheet
import com.lyricautopsy.app.audioimport.PickerRouteNotice
import com.lyricautopsy.app.audioimport.PickerSourceHint
import com.lyricautopsy.app.audioimport.RouteSheetUiState
import com.lyricautopsy.app.audioimport.RouteSourceSheet
import com.lyricautopsy.app.audioimport.SplitPickerAction
import com.lyricautopsy.app.audioimport.SingleSongImportDraft
import com.lyricautopsy.app.audioimport.SingleSongImportStep
import com.lyricautopsy.app.audioimport.LyricsOnlyTarget
import com.lyricautopsy.app.audioimport.progressLabel
import com.lyricautopsy.app.fileimport.AndroidPickerRouteResolver
import com.lyricautopsy.app.fileimport.IMPORT_ROUTE_PREFS_NAME
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.fileimport.SharedPreferencesImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.displayLabel
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.lyricimport.LYRIC_IMPORT_PREFS_NAME
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcLoadOutcome
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.lyricimport.SharedPreferencesLyricImportPreferencesStore
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.PrimaryStudyButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ReuseOfferUi(
    val versionUuid: String,
    val displayName: String,
)

/**
 * Ticket 20 · S2.07, S2.12–13, S4.07, S4.09–10 · Stories 31–32, 35, 38, 52
 * · Database §§4–5, 8.
 *
 * Lyrics-only add-version flow launched from 歌词管理 for an existing Song
 * with its displayed expected selection. No audio selection is offered and
 * none of the Song's recording rows are touched: the flow reuses the same LRC
 * reader, remembered file-wide rule, preview and language confirmation as the
 * guided import, ends with 保存并启用, offers a verified exact match for reuse
 * only after the learner chooses, and otherwise reports the atomically
 * inserted and activated version through [onClose].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AddLyricsFlowView(
    source: LyricVersionManagementSource,
    trackId: Long,
    trackTitle: String?,
    expectedActiveVersionUuid: String,
    initialReparse: ReparseLyricSource? = null,
    reparseMode: Boolean = initialReparse != null,
    lrcImportInteractor: LrcImportInteractor,
    lyricImportPreferencesStore: LyricImportPreferencesStore? = null,
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    pickerRouteResolver: PickerRouteResolver? = null,
    lrcRegistryProvider: (() -> ActivityResultRegistry?)? = null,
    /** Ticket 20: invoked only after a committed add or reuse activation. */
    onVersionActivated: (Long, String) -> Unit = { _, _ -> },
    onClose: (notice: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    val ruleStore = lyricImportPreferencesStore ?: remember(appContext) {
        SharedPreferencesLyricImportPreferencesStore(
            appContext.getSharedPreferences(LYRIC_IMPORT_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    val routeStore = importRoutePreferencesStore ?: remember(appContext) {
        SharedPreferencesImportRoutePreferencesStore(
            appContext.getSharedPreferences(IMPORT_ROUTE_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    val routeResolver = pickerRouteResolver ?: remember(appContext) {
        AndroidPickerRouteResolver(appContext)
    }
    val routePreferences by routeStore.preferences.collectAsState()
    var routeCheckTick by remember { mutableIntStateOf(0) }
    val lyricOtherAppLabel = remember(routePreferences, routeCheckTick, routeResolver) {
        runCatching { routeResolver.otherAppHandler(ImportFileKind.LYRICS)?.label }.getOrNull()
    }
    val effectiveLrcRoute = routePreferences.lyrics.takeUnless {
        it == PickerRoute.OTHER_APP && lyricOtherAppLabel == null
    } ?: PickerRoute.SYSTEM

    val initialRule = remember(ruleStore) { ruleStore.preferences.value }
    var draft by remember(trackId, expectedActiveVersionUuid, initialReparse) {
        mutableStateOf(
            SingleSongImportDraft(
                step = if (initialReparse?.sourceText != null) {
                    SingleSongImportStep.REVIEW
                } else {
                    SingleSongImportStep.LYRICS
                },
                lyricsOnlyTarget = LyricsOnlyTarget(
                    trackId = trackId,
                    songTitle = trackTitle,
                    expectedActiveVersionUuid = expectedActiveVersionUuid,
                ),
            ).withRememberedRule(
                initialReparse?.splitRule?.takeUnless { it == "LEGACY" }
                    ?: if (initialReparse != null) "NONE" else initialRule.splitRule,
                initialReparse?.separator ?: initialRule.separator,
            ).copy(
                lrcRawText = initialReparse?.sourceText,
                lrcFileName = initialReparse?.fileName,
                languageTag = initialReparse?.primaryLanguage,
                mixedLanguage = initialReparse?.isMixedLanguage ?: false,
                languageConfirmed = false,
                // A stored null separator is a deliberate rule value. Never
                // borrow the last-import CUSTOM separator when reparsing.
                customSeparator = if (initialReparse != null) {
                    initialReparse.separator.orEmpty()
                } else {
                    initialRule.separator.orEmpty()
                },
            ),
        )
    }
    var reuseOffer by remember { mutableStateOf<ReuseOfferUi?>(null) }
    var reuseInFlight by remember { mutableStateOf(false) }
    var reuseError by remember { mutableStateOf<String?>(null) }

    val activityResultRegistryOwner = LocalActivityResultRegistryOwner.current
    val pickerKeyPrefix = remember { UUID.randomUUID().toString() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()
    var lrcJob by remember { mutableStateOf<Job?>(null) }
    var saveJob by remember { mutableStateOf<Job?>(null) }
    val gate = remember(trackId, expectedActiveVersionUuid) { ImportCancellationGate() }

    // Build and rebuild only from the preserved source and the current rule;
    // language confirmation updates the primary/mixed copy and digest stays.
    val reviewedBuild = remember(
        draft.lrcRawText,
        draft.lrcFileName,
        draft.splitRule,
        draft.customSeparator,
    ) {
        val sourceText = draft.lrcRawText ?: return@remember null
        if (draft.splitRuleError != null) return@remember null
        ReviewedLyricsBuilder.buildOutcome(
            sourceText = sourceText,
            audioFileName = "",
            lyricsFileName = draft.lrcFileName,
            splitRule = draft.splitRule,
            separator = draft.activeSeparator,
        )
    }
    val reviewedBase: ReviewedLyrics? =
        (reviewedBuild as? ReviewedLyricsBuilder.BuildOutcome.Success)?.reviewed
    val reviewedBuildError: String? =
        (reviewedBuild as? ReviewedLyricsBuilder.BuildOutcome.RecoverableError)?.message
    val reviewed: ReviewedLyrics? = remember(reviewedBase, draft.languageTag, draft.mixedLanguage) {
        reviewedBase?.withLanguageConfirmation(draft.languageTag, draft.mixedLanguage)
    }
    val detection: TrackLanguageDetection? = remember(reviewedBase) {
        reviewedBase?.let { result ->
            LanguageDetector.detect(result.rows.map { row -> row.normalizedOriginal })
        }
    }

    val view = LocalView.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val languageOpenerFocus = remember { FocusRequester() }
    val routeOpenerFocus = remember { FocusRequester() }
    var languageSheetWasOpen by remember { mutableStateOf(false) }
    var languageOpenerFocused by remember { mutableStateOf(false) }
    var pendingLanguageFocusReturn by remember { mutableStateOf(false) }
    var routeSheetWasOpen by remember { mutableStateOf(false) }
    var routeOpenerFocused by remember { mutableStateOf(false) }
    var pendingRouteFocusReturn by remember { mutableStateOf(false) }
    val routeSheetOpen = draft.routeSheetKind != null

    LaunchedEffect(draft.languageSheetOpen) {
        if (draft.languageSheetOpen) {
            languageSheetWasOpen = true
        } else if (languageSheetWasOpen) {
            languageSheetWasOpen = false
            pendingLanguageFocusReturn = true
            repeat(30) {
                withFrameNanos { }
                if (!languageOpenerFocused) {
                    runCatching { languageOpenerFocus.requestFocus() }
                }
                if (languageOpenerFocused) {
                    pendingLanguageFocusReturn = false
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(languageOpenerFocused) {
        if (languageOpenerFocused) pendingLanguageFocusReturn = false
    }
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
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus && pendingLanguageFocusReturn) {
                runCatching { languageOpenerFocus.requestFocus() }
            }
            if (hasFocus && pendingRouteFocusReturn) {
                runCatching { routeOpenerFocus.requestFocus() }
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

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
    fun requestSeparatorFocus() {
        if (draft.busy == null) separatorFocusRequested = true
    }

    fun handleLrcResult(token: Long, result: LrcSelectionResult?) {
        if (draft.lrcRequestId != token) return
        if (draft.busy != ImportBusy.CHOOSING_LYRICS) return
        if (result == null) {
            // Cancelled picker preserves the accepted selection and preview.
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
                        reuseError = null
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

    fun launchLrcPicker(requested: PickerRoute) {
        if (draft.busy != null) return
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
        val key = "$pickerKeyPrefix:add-lrc:$token:${route.name}"
        if (!com.lyricautopsy.app.fileimport.launchLrcPicker(
                registry, key, route == PickerRoute.SYSTEM, mainHandler,
            ) { result -> handleLrcResult(token, result) }
        ) {
            draft = draft.failLrcPick(token, "无法打开歌词选择器，请重试。")
        }
    }

    fun submitSave() {
        if (draft.busy != null || reuseOffer != null || reuseInFlight) return
        val target = draft.lyricsOnlyTarget ?: return
        val fileName = draft.lrcFileName
        val languageTag = draft.languageTag ?: return
        val mixed = draft.mixedLanguage
        val reviewedForSave = reviewed ?: return
        if (draft.lrcRawText == null ||
            draft.step != SingleSongImportStep.REVIEW ||
            !draft.languageConfirmed ||
            draft.splitRuleError != null ||
            reviewedBuildError != null
        ) {
            return
        }
        if (reviewedForSave.splitRule != draft.splitRule ||
            reviewedForSave.separator != draft.activeSeparator ||
            reviewedForSave.primaryLanguage != languageTag ||
            reviewedForSave.isMixedLanguage != mixed
        ) {
            return
        }
        draft = draft.beginSaving()
        if (draft.busy != ImportBusy.SAVING) return
        val activeGate = gate
        saveJob?.cancel()
        saveJob = scope.launch {
            try {
                val outcome = when (val tracked = activeGate.runTracked {
                    if (reparseMode && initialReparse != null) {
                        source.reparseVersion(
                            trackId = target.trackId,
                            expectedActiveVersionUuid = target.expectedActiveVersionUuid,
                            sourceSnapshot = initialReparse,
                            reviewed = reviewedForSave,
                        )
                    } else {
                        source.addVersion(
                            trackId = target.trackId,
                            expectedActiveVersionUuid = target.expectedActiveVersionUuid,
                            reviewed = reviewedForSave,
                        )
                    }
                }) {
                    ImportWriteOutcome.CancelledBeforeWrite -> return@launch
                    is ImportWriteOutcome.CancelledAfterCommit -> return@launch
                    is ImportWriteOutcome.Committed -> tracked.value
                }
                if (draft.busy != ImportBusy.SAVING) return@launch
                when (outcome) {
                    is LyricVersionAddOutcome.Added -> {
                        // Remember the rule only after the lyric save committed.
                        ruleStore.setRule(
                            reviewedForSave.splitRule,
                            reviewedForSave.separator,
                        )
                        draft = draft.returnToReviewAfterReuseOffer()
                        onVersionActivated(target.trackId, outcome.versionUuid)
                        onClose(lyricVersionSwitchedNotice(outcome.displayName))
                    }
                    is LyricVersionAddOutcome.ReuseOffered -> {
                        // No write happened; defer activation until the learner
                        // chooses 使用已有版本 in the offer dialog.
                        draft = draft.returnToReviewAfterReuseOffer()
                        reuseError = null
                        reuseOffer = ReuseOfferUi(
                            versionUuid = outcome.versionUuid,
                            displayName = outcome.displayName,
                        )
                    }
                    is LyricVersionAddOutcome.Rejected -> {
                        draft = draft.failSaving(outcome.message)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                if (activeGate.isCancelled) return@launch
                if (draft.busy == ImportBusy.SAVING) {
                    draft = draft.failSaving(
                        LYRIC_VERSION_ADD_FAILED_PREFIX +
                            (exception.message?.takeIf { it.isNotBlank() } ?: "本机数据写入失败"),
                    )
                }
            }
        }
    }

    fun dismissReuseOffer() {
        if (reuseInFlight) return
        reuseOffer = null
        reuseError = null
    }

    fun confirmReuse() {
        val offer = reuseOffer ?: return
        if (reuseInFlight) return
        val target = draft.lyricsOnlyTarget ?: return
        reuseInFlight = true
        reuseError = null
        scope.launch {
            val outcome = try {
                // Ticket 19's guarded switch: expected active selection and
                // owned target are rechecked; stale selections write nothing.
                source.switchVersion(
                    trackId = target.trackId,
                    expectedActiveVersionUuid = target.expectedActiveVersionUuid,
                    targetVersionUuid = offer.versionUuid,
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LyricVersionSwitchOutcome.Rejected(
                    LYRIC_VERSION_SWITCH_FAILED_PREFIX + (error.message ?: "本机数据不可用"),
                )
            }
            reuseInFlight = false
            when (outcome) {
                is LyricVersionSwitchOutcome.Switched -> {
                    reuseOffer = null
                    reuseError = null
                    onVersionActivated(target.trackId, offer.versionUuid)
                    onClose(lyricVersionSwitchedNotice(offer.displayName))
                }
                is LyricVersionSwitchOutcome.Unchanged -> {
                    reuseOffer = null
                    reuseError = null
                    onClose(lyricVersionSwitchedNotice(offer.displayName))
                }
                is LyricVersionSwitchOutcome.Rejected -> {
                    reuseError = outcome.message
                }
            }
        }
    }

    fun closeFlow() {
        if (draft.busy != null || reuseInFlight) return
        onClose(null)
    }

    fun handleBack() {
        when {
            reuseOffer != null -> dismissReuseOffer()
            draft.routeSheetKind != null -> draft = draft.dismissRouteSheet()
            draft.languageSheetOpen -> draft = draft.dismissLanguageSheet()
            imeVisible -> {
                keyboardController?.hide()
                focusManager.clearFocus()
            }
            draft.busy != null || reuseInFlight -> Unit
            else -> closeFlow()
        }
    }

    BackHandler {
        handleBack()
    }

    val interactionEnabled = draft.busy == null && !reuseInFlight && reuseOffer == null
    val inReview = draft.lrcRawText != null && draft.step == SingleSongImportStep.REVIEW

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .background(MaterialTheme.colorScheme.background)
            .testTag("add_lyrics_flow"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { handleBack() },
                enabled = interactionEnabled,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("add_lyrics_back")
                    .semantics { contentDescription = "返回" },
            ) {
                Text(
                    text = "←",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Text(
                text = if (reparseMode) "重新解析" else ADD_LYRICS_TITLE,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .testTag("add_lyrics_toolbar_title")
                    .semantics { heading() },
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("add_lyrics_scroll_body"),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                draft.pickerNotice?.let { notice -> PickerRouteNotice(notice) }
                val lrcError = draft.lrcError
                val saveError = draft.saveError
                if (!inReview) {
                    if (lrcError != null) {
                        ImportErrorNotice(
                            message = lrcError,
                            actionLabel = "重新选择歌词",
                            actionTag = "retry_select_lyrics",
                            enabled = interactionEnabled,
                            onAction = { launchLrcPicker(routePreferences.lyrics) },
                        )
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = addLyricsHeading(SongDisplayName.title(trackTitle)),
                            style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Start,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_lyrics_heading")
                                .semantics { heading() },
                        )
                        Text(
                            text = ADD_LYRICS_KEEP_CURRENT_HINT,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_lyrics_hint"),
                        )
                    }
                } else {
                    if (lrcError != null) {
                        ImportErrorNotice(
                            message = lrcError,
                            actionLabel = "重新选择歌词",
                            actionTag = "retry_select_lyrics",
                            enabled = interactionEnabled,
                            onAction = { launchLrcPicker(routePreferences.lyrics) },
                        )
                    }
                    if (saveError != null) {
                        ImportErrorNotice(
                            message = saveError,
                            actionLabel = "重试保存",
                            actionTag = "retry_add_version",
                            enabled = interactionEnabled,
                            onAction = { submitSave() },
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_lyrics_file_summary"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "歌曲 · ${SongDisplayName.title(trackTitle)}　保存后启用",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("add_lyrics_song_summary"),
                            )
                            Text(
                                text = draft.lrcFileName ?: "LRC 歌词",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("check_lrc_name"),
                            )
                        }
                        TextButton(
                            onClick = { launchLrcPicker(routePreferences.lyrics) },
                            enabled = interactionEnabled,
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
                        enabled = interactionEnabled,
                        onSelectSplitRule = { rule -> draft = draft.selectSplitRule(rule) },
                        onChangeCustomSeparator = { value ->
                            draft = draft.changeCustomSeparator(value)
                        },
                        separatorFocusRequester = separatorFocusRequester,
                        separatorBringIntoView = separatorBringIntoView,
                        onRequestSeparatorFocus = { requestSeparatorFocus() },
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("add_lyrics_footer"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val busy = draft.busy
            if (busy != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_lyrics_busy_progress"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = busy.progressLabel(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("add_lyrics_busy_label"),
                    )
                }
            }
            if (!inReview) {
                if (busy == null) PickerSourceHint("通过${effectiveLrcRoute.displayLabel}打开")
                SplitPickerAction(
                    label = "选择 LRC 歌词",
                    tag = "select_lrc_lyrics",
                    routeTag = "select_lrc_route",
                    routeDescription = "切换歌词选择方式",
                    enabled = interactionEnabled,
                    onPick = { launchLrcPicker(routePreferences.lyrics) },
                    onOpenRoutes = {
                        routeCheckTick += 1
                        draft = draft.openRouteSheet(ImportFileKind.LYRICS)
                    },
                    routeOpenerFocus = routeOpenerFocus,
                    onRouteOpenerFocusChanged = { routeOpenerFocused = it },
                )
            } else if (draft.splitRuleError != null) {
                PrimaryStudyButton(
                    onClick = { requestSeparatorFocus() },
                    enabled = interactionEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("focus_separator"),
                ) { Text("填写分隔符") }
            } else if (reviewedBuildError != null) {
                PrimaryStudyButton(
                    onClick = { launchLrcPicker(routePreferences.lyrics) },
                    enabled = interactionEnabled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("reselect_lrc_file"),
                ) { Text("重新选择歌词") }
            } else {
                val language = SupportedLanguage.fromTag(draft.languageTag)
                if (language == null) {
                    Text(
                        text = "无法确定原文语言，请根据原文选择。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("language_unknown_reason"),
                    )
                    PrimaryStudyButton(
                        onClick = {
                            if (draft.busy == null) draft = draft.openLanguageSheet()
                        },
                        enabled = interactionEnabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .focusRequester(languageOpenerFocus)
                            .focusable()
                            .onFocusChanged { languageOpenerFocused = it.isFocused }
                            .testTag("choose_source_language"),
                    ) { Text("选择原文语言") }
                } else {
                    val languageText = language.displayName +
                        if (draft.mixedLanguage) " · 混合" else ""
                    TextButton(
                        onClick = {
                            if (draft.busy == null) draft = draft.openLanguageSheet()
                        },
                        enabled = interactionEnabled,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(
                            horizontal = 8.dp,
                            vertical = 6.dp,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .focusRequester(languageOpenerFocus)
                            .focusable()
                            .onFocusChanged { languageOpenerFocused = it.isFocused }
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
                            onClick = { draft = draft.confirmLanguage() },
                            enabled = interactionEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("confirm_language"),
                        ) { Text("确认语言 · $languageText") }
                    } else {
                        PrimaryStudyButton(
                            onClick = { submitSave() },
                            enabled = interactionEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("save_add_version"),
                        ) {
                            Text(
                                if (draft.saveError != null) "重试保存" else SAVE_AND_ACTIVATE_LABEL,
                            )
                        }
                    }
                }
            }
        }
    }

    if (draft.languageSheetOpen) {
        LyricLanguageSheet(
            choice = draft.languageSheetChoice,
            mixed = draft.languageSheetMixed,
            detection = detection,
            onChooseLanguage = { draft = draft.chooseSheetLanguage(it) },
            onToggleMixed = { draft = draft.toggleSheetMixed() },
            onDone = { draft = draft.applyLanguageSheet() },
            onDismiss = { draft = draft.dismissLanguageSheet() },
        )
    }
    if (draft.routeSheetKind != null) {
        RouteSourceSheet(
            state = RouteSheetUiState(
                kind = ImportFileKind.LYRICS,
                currentRoute = effectiveLrcRoute,
                otherAppHandlerLabel = lyricOtherAppLabel,
            ),
            onSelectRoute = { _, route ->
                draft = draft.dismissRouteSheet()
                launchLrcPicker(route)
            },
            onDismiss = { draft = draft.dismissRouteSheet() },
        )
    }
    reuseOffer?.let { offer ->
        AlertDialog(
            modifier = Modifier.testTag("lyric_reuse_offer_dialog"),
            onDismissRequest = { dismissReuseOffer() },
            title = {
                Text(
                    text = LYRIC_VERSION_REUSE_TITLE,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .testTag("lyric_reuse_offer_title")
                        .semantics { heading() },
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = lyricVersionReuseMessage(offer.displayName),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("lyric_reuse_offer_message"),
                    )
                    reuseError?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("lyric_reuse_offer_error")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmReuse() },
                    enabled = !reuseInFlight,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lyric_reuse_confirm"),
                ) { Text(LYRIC_VERSION_REUSE_CONFIRM) }
            },
            dismissButton = {
                TextButton(
                    onClick = { dismissReuseOffer() },
                    enabled = !reuseInFlight,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("lyric_reuse_cancel"),
                ) { Text("取消") }
            },
        )
    }
}
