package com.lyricautopsy.app.vocabulary

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.audioimport.PickerRouteNotice
import com.lyricautopsy.app.audioimport.PickerSourceHint
import com.lyricautopsy.app.audioimport.RouteSheetUiState
import com.lyricautopsy.app.audioimport.RouteSourceSheet
import com.lyricautopsy.app.audioimport.SplitPickerAction
import com.lyricautopsy.app.fileimport.AndroidPickerRouteResolver
import com.lyricautopsy.app.fileimport.IMPORT_ROUTE_PREFS_NAME
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.fileimport.SharedPreferencesImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.displayLabel
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private const val MAX_PREVIEW_ROWS = 60

/**
 * Ticket 05 · 06 import preview.
 *
 * Read-only screen: choosing, remapping or acknowledging a file builds only an
 * in-memory [VocabularyImportDraft]. Leaving via 返回 / 取消 discards the draft
 * without any library write. Both V1.2 picker routes (system Open Document and
 * other-app Get Content) are reused through the shared route preference and
 * resolver seams.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VocabularyImportScreen(
    interactor: VocabularyImportInteractor,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    /**
     * Ticket 06: dictionary-only plan/apply seam. Null keeps confirmation
     * disabled (previews/tests without a database); production injects Room.
     */
    dictionaryImportRepository: VocabularyDictionaryImportRepository? = null,
    /**
     * Ticket 08: membership-only plan/apply and clear seam. Null keeps
     * membership-only confirmation disabled; production injects Room.
     */
    membershipImportRepository: VocabularyMembershipRepository? = null,
    /**
     * Ticket 09: combined dictionary + membership plan/apply seam. Null keeps
     * combined confirmation disabled; production injects Room.
     */
    combinedImportRepository: VocabularyCombinedImportRepository? = null,
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    pickerRouteResolver: PickerRouteResolver? = null,
    registryProvider: (() -> ActivityResultRegistry?)? = null,
) {
    val appContext = LocalContext.current.applicationContext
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
    val vocabularyOtherAppLabel = remember(routePreferences, routeCheckTick, routeResolver) {
        runCatching { routeResolver.otherAppHandler(ImportFileKind.VOCABULARY)?.label }.getOrNull()
    }
    val effectiveRoute = routePreferences.routeFor(ImportFileKind.VOCABULARY).takeUnless {
        it == PickerRoute.OTHER_APP && vocabularyOtherAppLabel == null
    } ?: PickerRoute.SYSTEM

    var draft by remember(initialLanguage) {
        mutableStateOf(
            VocabularyImportDraft(
                configuration = VocabularyImportConfiguration(defaultLanguage = initialLanguage),
            ),
        )
    }
    var loadError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var pickerWaiting by remember { mutableStateOf(false) }
    var pickerNotice by remember { mutableStateOf<String?>(null) }
    var routeSheetOpen by remember { mutableStateOf(false) }

    val activityResultRegistryOwner = LocalActivityResultRegistryOwner.current
    val pickerKeyPrefix = remember { UUID.randomUUID().toString() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var requestToken by remember { mutableIntStateOf(0) }

    val routeOpenerFocus = remember { FocusRequester() }
    var routeSheetWasOpen by remember { mutableStateOf(false) }
    var routeOpenerFocused by remember { mutableStateOf(false) }
    var pendingRouteFocusReturn by remember { mutableStateOf(false) }
    val view = LocalView.current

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
            if (hasFocus && pendingRouteFocusReturn) {
                runCatching { routeOpenerFocus.requestFocus() }
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

    val preview = remember(draft.rawText, draft.configuration) { draft.preview() }

    // Ticket 06: accepted dictionary snapshot. A new preview/config discards the
    // old plan, summary and stale/error state; the write transaction rechecks
    // the snapshot so a plan can never apply to a changed dictionary.
    var dictionaryPlan by remember { mutableStateOf<VocabularyDictionaryPlan?>(null) }
    var membershipPlan by remember { mutableStateOf<VocabularyMembershipPlan?>(null) }
    var combinedPlan by remember { mutableStateOf<VocabularyCombinedImportPlan?>(null) }
    var plannedRows by remember { mutableStateOf<List<VocabularyValidRow>?>(null) }
    var resolutions by remember { mutableStateOf(VocabularyImportResolutions()) }
    var plannedResolutions by remember { mutableStateOf(VocabularyImportResolutions()) }
    var planLoading by remember { mutableStateOf(false) }
    var planRefreshToken by remember { mutableIntStateOf(0) }
    var planError by remember { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf(false) }
    var appliedSummary by remember { mutableStateOf<VocabularyDictionaryAppliedSummary?>(null) }
    var membershipAppliedSummary by remember { mutableStateOf<VocabularyMembershipAppliedSummary?>(null) }
    var combinedAppliedSummary by remember { mutableStateOf<VocabularyCombinedAppliedSummary?>(null) }
    var appliedSkippedRows by remember { mutableIntStateOf(0) }
    var stalePlanMessage by remember { mutableStateOf<String?>(null) }
    var applyErrorMessage by remember { mutableStateOf<String?>(null) }
    var inspectedPreviewRow by remember { mutableStateOf<VocabularyPreviewRow?>(null) }

    LaunchedEffect(preview) {
        appliedSummary = null
        membershipAppliedSummary = null
        combinedAppliedSummary = null
        appliedSkippedRows = 0
        stalePlanMessage = null
        applyErrorMessage = null
        resolutions = VocabularyImportResolutions()
        plannedResolutions = VocabularyImportResolutions()
    }

    LaunchedEffect(
        preview,
        dictionaryImportRepository,
        membershipImportRepository,
        combinedImportRepository,
        planRefreshToken,
        resolutions,
    ) {
        stalePlanMessage = null
        applyErrorMessage = null
        val current = preview
        val currentUses = current?.configuration?.uses
        val dictionaryMode = currentUses?.let { it.dictionary && !it.membership } == true
        val membershipMode = currentUses?.let { it.membership && !it.dictionary } == true
        val combinedMode = currentUses?.let { it.dictionary && it.membership } == true
        val dictionaryRepo = dictionaryImportRepository
        val membershipRepo = membershipImportRepository
        val combinedRepo = combinedImportRepository
        if (current == null ||
            current.isBlocked ||
            current.validRows.isEmpty() ||
            !((dictionaryMode && dictionaryRepo != null) ||
                (membershipMode && membershipRepo != null) ||
                (combinedMode && combinedRepo != null))
        ) {
            dictionaryPlan = null
            membershipPlan = null
            combinedPlan = null
            plannedRows = null
            plannedResolutions = VocabularyImportResolutions()
            planLoading = false
            planError = null
            return@LaunchedEffect
        }
        planLoading = true
        planError = null
        dictionaryPlan = null
        membershipPlan = null
        combinedPlan = null
        plannedRows = null
        try {
            if (combinedMode) {
                val plan = withContext(Dispatchers.IO) {
                    combinedRepo!!.plan(current.validRows, resolutions)
                }
                combinedPlan = plan
                dictionaryPlan = plan.dictionaryPlan
                membershipPlan = plan.membershipPlan
            } else if (dictionaryMode) {
                val plan = withContext(Dispatchers.IO) {
                    dictionaryRepo!!.plan(current.validRows, resolutions)
                }
                dictionaryPlan = plan
            } else {
                val plan = withContext(Dispatchers.IO) { membershipRepo!!.plan(current.validRows) }
                membershipPlan = plan
            }
            plannedRows = current.validRows
            plannedResolutions = resolutions
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            val detail = exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
            planError = when {
                combinedMode -> "无法读取当前词库与分组以生成差异：$detail"
                membershipMode -> "无法读取当前分组以生成差异：$detail"
                else -> "无法读取当前词库以生成差异：$detail"
            }
        } finally {
            planLoading = false
        }
    }

    fun confirmImport() {
        val current = preview ?: return
        val uses = current.configuration.uses
        val dictionaryMode = uses.dictionary && !uses.membership
        val membershipMode = uses.membership && !uses.dictionary
        val combinedMode = uses.dictionary && uses.membership
        if (!dictionaryMode && !membershipMode && !combinedMode) return
        if (applying ||
            appliedSummary != null ||
            membershipAppliedSummary != null ||
            combinedAppliedSummary != null ||
            stalePlanMessage != null
        ) {
            return
        }
        if (plannedRows != current.validRows) return
        if ((dictionaryMode || combinedMode) &&
            (dictionaryPlan == null || plannedResolutions != resolutions)
        ) {
            return
        }
        if ((membershipMode || combinedMode) && membershipPlan == null) return
        if (combinedMode && combinedPlan == null) return
        if (!current.canConfirm(draft.errorsAcknowledged)) return
        if (combinedMode) {
            val repository = combinedImportRepository ?: return
            val plan = combinedPlan ?: return
            applying = true
            applyErrorMessage = null
            scope.launch {
                val outcome = try {
                    withContext(Dispatchers.IO) { repository.apply(plan) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (exception: RuntimeException) {
                    val detail = exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    VocabularyCombinedApplyOutcome.Failed(
                        "保存导入失败，未写入任何更改：$detail",
                    )
                }
                when (outcome) {
                    is VocabularyCombinedApplyOutcome.Applied -> {
                        combinedAppliedSummary = outcome.summary
                        appliedSummary = outcome.summary.dictionary
                        membershipAppliedSummary = outcome.summary.membership
                        appliedSkippedRows = current.rejectedRowCount
                        applyErrorMessage = null
                        stalePlanMessage = null
                    }
                    is VocabularyCombinedApplyOutcome.Stale -> {
                        stalePlanMessage = outcome.reason.ifBlank {
                            "词库或分组在预览后已发生变化，请刷新预览后重试。"
                        }
                    }
                    is VocabularyCombinedApplyOutcome.Failed -> {
                        applyErrorMessage = outcome.reason.ifBlank { "保存导入失败，未写入任何更改。" }
                    }
                }
                applying = false
            }
        } else if (dictionaryMode) {
            val repository = dictionaryImportRepository ?: return
            val plan = dictionaryPlan ?: return
            applying = true
            applyErrorMessage = null
            scope.launch {
                val outcome = try {
                    withContext(Dispatchers.IO) { repository.apply(plan) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (exception: RuntimeException) {
                    val detail = exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    VocabularyDictionaryApplyOutcome.Failed(
                        "保存词库失败，未写入任何更改：$detail",
                    )
                }
                when (outcome) {
                    is VocabularyDictionaryApplyOutcome.Applied -> {
                        appliedSummary = outcome.summary
                        appliedSkippedRows = current.rejectedRowCount
                        applyErrorMessage = null
                        stalePlanMessage = null
                    }
                    is VocabularyDictionaryApplyOutcome.Stale -> {
                        stalePlanMessage = outcome.reason.ifBlank {
                            "词库内容在预览后已发生变化，请刷新预览后重试。"
                        }
                    }
                    is VocabularyDictionaryApplyOutcome.Failed -> {
                        applyErrorMessage = outcome.reason.ifBlank { "保存词库失败，未写入任何更改。" }
                    }
                }
                applying = false
            }
        } else {
            val repository = membershipImportRepository ?: return
            val plan = membershipPlan ?: return
            applying = true
            applyErrorMessage = null
            scope.launch {
                val outcome = try {
                    withContext(Dispatchers.IO) { repository.apply(plan) }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (exception: RuntimeException) {
                    val detail = exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    VocabularyMembershipApplyOutcome.Failed(
                        "保存分组词表失败，未写入任何更改：$detail",
                    )
                }
                when (outcome) {
                    is VocabularyMembershipApplyOutcome.Applied -> {
                        membershipAppliedSummary = outcome.summary
                        appliedSkippedRows = current.rejectedRowCount
                        applyErrorMessage = null
                        stalePlanMessage = null
                    }
                    is VocabularyMembershipApplyOutcome.Stale -> {
                        stalePlanMessage = outcome.reason.ifBlank {
                            "分组或成员在预览后已发生变化，请刷新预览后重试。"
                        }
                    }
                    is VocabularyMembershipApplyOutcome.Failed -> {
                        applyErrorMessage = outcome.reason.ifBlank { "保存分组词表失败，未写入任何更改。" }
                    }
                }
                applying = false
            }
        }
    }

    fun handlePickerResult(
        token: Int,
        usedRoute: PickerRoute,
        result: VocabularySelectionResult?,
    ) {
        if (token != requestToken) return
        pickerWaiting = false
        if (result == null) {
            // Cancelling the picker keeps the current file and preview intact.
            return
        }
        val uri = result.uriString
        val hasReadGrant = result.intentFlags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        loading = true
        loadError = null
        loadJob?.cancel()
        loadJob = scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { interactor.load(uri, hasReadGrant) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                VocabularyLoadOutcome.Failure(
                    fileName = null,
                    reason = exception.message?.takeIf { it.isNotBlank() }
                        ?: "读取词库文件失败，请重新选择文件。",
                )
            }
            if (token != requestToken) return@launch
            when (outcome) {
                is VocabularyLoadOutcome.Success -> {
                    draft = draft.withFile(outcome.fileName, outcome.rawText)
                    routeStore.setRoute(ImportFileKind.VOCABULARY, usedRoute)
                    pickerNotice = null
                    routeCheckTick += 1
                    loadError = null
                }
                is VocabularyLoadOutcome.Failure -> {
                    val prefix = outcome.fileName?.takeIf { it.isNotBlank() && it != "未知文件名" }
                    loadError = if (prefix != null) {
                        "$prefix：${outcome.reason}"
                    } else {
                        outcome.reason
                    }
                }
            }
            loading = false
        }
    }

    fun launchPicker(requested: PickerRoute) {
        if (loading || pickerWaiting) return
        val registry = if (registryProvider != null) {
            registryProvider()
        } else {
            runCatching { activityResultRegistryOwner?.activityResultRegistry }.getOrNull()
        }
        if (registry == null) {
            loadError = "无法打开文件选择器，请重试。"
            return
        }
        val otherAppAvailable = runCatching {
            routeResolver.otherAppHandler(ImportFileKind.VOCABULARY) != null
        }.getOrDefault(false)
        val route = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            PickerRoute.SYSTEM
        } else {
            requested
        }
        pickerNotice = if (requested == PickerRoute.OTHER_APP && !otherAppAvailable) {
            NO_OTHER_APP_HANDLER_MESSAGE
        } else {
            null
        }
        routeCheckTick += 1
        requestToken += 1
        val token = requestToken
        val key = "$pickerKeyPrefix:vocab:$token:${route.name}"
        pickerWaiting = true
        if (!launchVocabularyDocumentPicker(
                registry = registry,
                key = key,
                useSystemPicker = route == PickerRoute.SYSTEM,
                handler = mainHandler,
            ) { result -> handlePickerResult(token, route, result) }
        ) {
            pickerWaiting = false
            loadError = "无法打开文件选择器，请重试。"
        }
    }

    fun handleBack() {
        if (routeSheetOpen) {
            routeSheetOpen = false
            return
        }
        loadJob?.cancel()
        onBack()
    }

    BackHandler { handleBack() }

    val interactionEnabled = !loading && !pickerWaiting

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .testTag("vocabulary_import_flow"),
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
                modifier = Modifier
                    .size(48.dp)
                    .testTag("vocabulary_import_back")
                    .semantics { contentDescription = "返回" },
            ) {
                Text(
                    text = "←",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Text(
                text = "导入预览",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
                    .testTag("vocabulary_import_title")
                    .semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("vocabulary_import_scroll"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            pickerNotice?.let { notice -> PickerRouteNotice(notice) }
            loadError?.let { message ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vocabulary_load_error")
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(message, style = MaterialTheme.typography.bodyMedium)
                        TextButton(
                            onClick = { launchPicker(routePreferences.routeFor(ImportFileKind.VOCABULARY)) },
                            enabled = interactionEnabled,
                            modifier = Modifier.testTag("vocabulary_retry_select"),
                        ) { Text("重新选择文件") }
                    }
                }
            }

            StudySectionCard {
                Text(
                    text = "词库文件",
                    style = MaterialTheme.typography.titleMedium,
                )
                if (draft.hasFile) {
                    Text(
                        text = "文件：${draft.fileName ?: "未知文件名"}",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("vocabulary_file_name"),
                    )
                    Text(
                        text = "UTF-8 · ${draft.configuration.delimiter.label} · " +
                            if (draft.configuration.hasHeaders) "首行是表头" else "无表头",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("vocabulary_file_meta"),
                    )
                } else {
                    Text(
                        text = "选择本地 CSV 或 TSV 词库文件，预览并修正列映射后才能导入。",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("vocabulary_choose_hint"),
                    )
                }
                PickerSourceHint("通过${effectiveRoute.displayLabel}打开")
                SplitPickerAction(
                    label = if (draft.hasFile) "更换文件" else "选择文件",
                    tag = if (draft.hasFile) "change_vocabulary_file" else "select_vocabulary_file",
                    routeTag = "select_vocabulary_route",
                    routeDescription = "切换词库文件选择方式",
                    enabled = interactionEnabled,
                    onPick = { launchPicker(routePreferences.routeFor(ImportFileKind.VOCABULARY)) },
                    onOpenRoutes = {
                        routeCheckTick += 1
                        routeSheetOpen = true
                    },
                    routeOpenerFocus = routeOpenerFocus,
                    onRouteOpenerFocusChanged = { routeOpenerFocused = it },
                )
                if (loading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = "正在读取词库文件…",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("vocabulary_loading"),
                        )
                    }
                }
            }

            if (preview != null) {
                val configuration = draft.configuration
                StudySectionCard {
                    Text(
                        text = "解析与用途",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("vocabulary_configure_title"),
                    )
                    Text("分隔符", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        VocabularyImportDelimiter.entries.forEach { delimiter ->
                            StudyChoiceChip(
                                label = delimiter.label,
                                selected = configuration.delimiter == delimiter,
                                onClick = {
                                    draft = draft.withConfiguration(
                                        configuration.copy(delimiter = delimiter),
                                    )
                                },
                                modifier = Modifier.testTag(
                                    "vocabulary_delimiter_${delimiter.name.lowercase()}",
                                ),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = configuration.hasHeaders,
                                enabled = interactionEnabled,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    draft = draft.withConfiguration(
                                        configuration.copy(hasHeaders = checked),
                                    )
                                },
                            )
                            .testTag("vocabulary_headers_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(
                            checked = configuration.hasHeaders,
                            onCheckedChange = null,
                        )
                        Text(
                            text = "首行是表头（Headings）",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Text("用途", style = MaterialTheme.typography.labelLarge)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StudyChoiceChip(
                            label = "参考词典",
                            selected = configuration.uses.dictionary,
                            onClick = {
                                draft = draft.withConfiguration(
                                    configuration.copy(
                                        uses = configuration.uses.copy(
                                            dictionary = !configuration.uses.dictionary,
                                        ),
                                    ),
                                )
                            },
                            modifier = Modifier.testTag("use_dictionary"),
                        )
                        StudyChoiceChip(
                            label = "分组词表",
                            selected = configuration.uses.membership,
                            onClick = {
                                draft = draft.withConfiguration(
                                    configuration.copy(
                                        uses = configuration.uses.copy(
                                            membership = !configuration.uses.membership,
                                        ),
                                    ),
                                )
                            },
                            modifier = Modifier.testTag("use_membership"),
                        )
                    }
                    Text(
                        text = "默认语言（只填补缺失的语言）",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SupportedLanguage.entries.forEach { language ->
                            StudyChoiceChip(
                                label = language.displayName,
                                selected = configuration.defaultLanguage == language,
                                onClick = {
                                    draft = draft.withConfiguration(
                                        configuration.copy(defaultLanguage = language),
                                    )
                                },
                                modifier = Modifier.testTag("default_language_${language.tag}"),
                            )
                        }
                    }
                    if (configuration.uses.membership) {
                        DestinationGroupControls(
                            configuration = configuration,
                            enabled = interactionEnabled,
                            onChange = { destination ->
                                draft = draft.withConfiguration(
                                    configuration.copy(destinationGroup = destination),
                                )
                            },
                        )
                    }
                }

                if (preview.parseError != null) {
                    StudySectionCard {
                        Text(
                            text = "解析失败：${preview.parseError}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("vocabulary_parse_error"),
                        )
                        Text(
                            text = "请检查分隔符，或更换文件；不会写入任何数据。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    val header = preview.header
                    val sampleByColumn = remember(preview.parsedFile) {
                        val file = preview.parsedFile
                        if (file == null) {
                            emptyList()
                        } else {
                            List(file.columnCount) { column ->
                                file.dataRecords.asSequence()
                                    .mapNotNull { record ->
                                        record.cells.getOrNull(column)?.trim()?.takeIf { it.isNotEmpty() }
                                    }
                                    .firstOrNull()
                            }
                        }
                    }
                    StudySectionCard {
                        Text(
                            text = "列映射",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        VocabularyColumn.entries.forEach { column ->
                            VocabularyColumnSelector(
                                column = column,
                                selectedIndex = configuration.mapping.columnFor(column),
                                header = header,
                                sampleByColumn = sampleByColumn,
                                columnCount = preview.columnCount,
                                enabled = interactionEnabled,
                                onSelect = { index ->
                                    draft = draft.withConfiguration(
                                        configuration.copy(
                                            mapping = configuration.mapping.withColumn(column, index),
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    StudySectionCard {
                        Text(
                            text = "校验结果",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "有效：${preview.validRowCount} 行",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("vocabulary_valid_count"),
                            )
                            Text(
                                text = "错误：${preview.rejectedRowCount} 行",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (preview.rejectedRowCount > 0) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.testTag("vocabulary_rejected_count"),
                            )
                            Text(
                                text = "不同词头：${preview.distinctHeadCount} 个",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("vocabulary_distinct_heads"),
                            )
                        }
                        if (preview.blockers.isNotEmpty()) {
                            Column(
                                modifier = Modifier.testTag("vocabulary_blocking_reasons"),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                preview.blockers.forEach { blocker ->
                                    Text(
                                        text = "无法导入：${blocker.message}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("vocabulary_blocker_${blocker.name}"),
                                    )
                                }
                            }
                        }
                        if (header != null && header.isNotEmpty()) {
                            Text(
                                text = "表头：" + header.mapIndexed { index, name ->
                                    name.ifBlank { "列 ${index + 1}" }
                                }.joinToString(" | "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("vocabulary_preview_header"),
                            )
                        }
                        val shownRows = preview.rows.take(MAX_PREVIEW_ROWS)
                        if (preview.rows.size > shownRows.size) {
                            Text(
                                text = "数据行：显示前 ${shownRows.size} 行，共 ${preview.rows.size} 行",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("vocabulary_preview_row_limit"),
                            )
                        }
                        if (shownRows.isEmpty()) {
                            Text(
                                text = "没有数据行。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("vocabulary_no_rows"),
                            )
                        }
                        shownRows.forEach { row ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { inspectedPreviewRow = row }
                                    .testTag("vocabulary_preview_row_${row.sourceRowNumber}"),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "第 ${row.sourceRowNumber} 行 · " +
                                        if (row.status == VocabularyPreviewRowStatus.VALID) "有效" else "错误",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (row.status == VocabularyPreviewRowStatus.REJECTED) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                )
                                row.reason?.let { reason ->
                                    Text(
                                        text = reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("vocabulary_preview_reason_${row.sourceRowNumber}"),
                                    )
                                }
                                Text(
                                    text = row.cells.joinToString(" | "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        inspectedPreviewRow?.let { row ->
                            PreviewRowInspectDialog(
                                row = row,
                                validRow = preview.validRows.firstOrNull {
                                    it.sourceRowNumber == row.sourceRowNumber
                                },
                                dictionaryPlan = dictionaryPlan,
                                membershipPlan = membershipPlan,
                                onDismiss = { inspectedPreviewRow = null },
                            )
                        }
                        if (!preview.isBlocked && preview.requiresErrorAcknowledgment) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .toggleable(
                                        value = draft.errorsAcknowledged,
                                        enabled = interactionEnabled,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            draft = draft.acknowledgeErrors(checked)
                                        },
                                    )
                                    .testTag("vocabulary_acknowledge_errors"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = draft.errorsAcknowledged,
                                    onCheckedChange = null,
                                )
                                Text(
                                    text = "我确认跳过 ${preview.rejectedRowCount} 个错误行",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        if (preview.isBlocked) {
                            Text(
                                text = "当前预览不可用，请先修正上述问题。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("vocabulary_import_blocked_hint"),
                            )
                        } else if (preview.requiresErrorAcknowledgment && !draft.errorsAcknowledged) {
                            Text(
                                text = "请先确认跳过错误行。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("vocabulary_ack_required"),
                            )
                        }
                    }
                }

                val uses = preview.configuration.uses
                val dictionaryOnlyUse = uses.dictionary && !uses.membership
                val membershipOnlyUse = uses.membership && !uses.dictionary
                val combinedUses = uses.dictionary && uses.membership
                val planMatchesPreview = plannedRows == preview.validRows &&
                    plannedResolutions == resolutions
                val readyDictionaryPlan = if ((dictionaryOnlyUse || combinedUses) && planMatchesPreview) {
                    dictionaryPlan
                } else {
                    null
                }
                val readyMembershipPlan = if ((membershipOnlyUse || combinedUses) && planMatchesPreview) {
                    membershipPlan
                } else {
                    null
                }
                val readyCombinedPlan = if (combinedUses && planMatchesPreview) {
                    combinedPlan
                } else {
                    null
                }
                val readyPlanExists = when {
                    combinedUses -> readyCombinedPlan != null &&
                        readyDictionaryPlan != null &&
                        readyMembershipPlan != null
                    dictionaryOnlyUse -> readyDictionaryPlan != null
                    membershipOnlyUse -> readyMembershipPlan != null
                    else -> false
                }
                val awaitingPlan = (dictionaryOnlyUse && dictionaryImportRepository != null) ||
                    (membershipOnlyUse && membershipImportRepository != null) ||
                    (combinedUses && combinedImportRepository != null)
                if (awaitingPlan && planLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = when {
                                membershipOnlyUse -> "正在比对该分组现有成员…"
                                combinedUses -> "正在比对现有词典与分组…"
                                else -> "正在比对现有词典…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("vocabulary_plan_loading"),
                        )
                    }
                }
                planError?.let { message ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vocabulary_plan_error")
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(message, style = MaterialTheme.typography.bodyMedium)
                            TextButton(
                                onClick = { planRefreshToken += 1 },
                                enabled = interactionEnabled,
                                modifier = Modifier.testTag("vocabulary_plan_retry"),
                            ) { Text("重新比对") }
                        }
                    }
                }

                if (readyCombinedPlan != null) {
                    CombinedPlanSection(plan = readyCombinedPlan)
                }
                if (readyDictionaryPlan != null) {
                    DictionaryPlanSection(
                        plan = readyDictionaryPlan,
                        onBindingResolution = { identity, resolution ->
                            resolutions = resolutions.copy(
                                bindings = resolutions.bindings + (identity to resolution),
                            )
                        },
                        onSenseResolution = { key, resolution ->
                            resolutions = resolutions.copy(
                                senses = resolutions.senses + (key to resolution),
                            )
                        },
                    )
                }
                if (readyMembershipPlan != null) {
                    MembershipPlanSection(plan = readyMembershipPlan)
                }

                combinedAppliedSummary?.let { summary ->
                    CombinedAppliedSummarySection(
                        summary = summary,
                        skippedRows = appliedSkippedRows,
                    )
                }
                appliedSummary?.let { summary ->
                    DictionaryAppliedSummarySection(
                        summary = summary,
                        skippedRows = appliedSkippedRows,
                    )
                }
                membershipAppliedSummary?.let { summary ->
                    MembershipAppliedSummarySection(
                        summary = summary,
                        skippedRows = appliedSkippedRows,
                    )
                }

                stalePlanMessage?.let { message ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vocabulary_stale_plan")
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(message, style = MaterialTheme.typography.bodyMedium)
                            TextButton(
                                onClick = {
                                    stalePlanMessage = null
                                    dictionaryPlan = null
                                    membershipPlan = null
                                    combinedPlan = null
                                    plannedRows = null
                                    planRefreshToken += 1
                                },
                                enabled = interactionEnabled && !applying,
                                modifier = Modifier.testTag("vocabulary_refresh_preview"),
                            ) { Text("刷新预览") }
                        }
                    }
                }

                applyErrorMessage?.let { message ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vocabulary_apply_error")
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(message, style = MaterialTheme.typography.bodyMedium)
                            TextButton(
                                onClick = { confirmImport() },
                                enabled = !applying && readyPlanExists &&
                                    stalePlanMessage == null &&
                                    preview.canConfirm(draft.errorsAcknowledged),
                                modifier = Modifier.testTag("vocabulary_apply_retry"),
                            ) { Text("重试导入") }
                        }
                    }
                }

                if (applying) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        Text(
                            text = when {
                                membershipOnlyUse -> "正在导入分组词表…"
                                combinedUses -> "正在导入词库与分组词表…"
                                else -> "正在导入词库…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("vocabulary_apply_progress"),
                        )
                    }
                }

                Text(
                    text = when {
                        membershipOnlyUse ->
                            "确认导入只写入分组与成员关系，不会创建词典词条、复习卡片、个人标签或修改歌词识别。"
                        combinedUses ->
                            "确认导入只写入参考词典与分组成员，不会创建复习卡片、学习记录或个人标签；被跳过的错误行不会写入任何用途。"
                        else -> "确认导入只写入参考词典，不会创建复习卡片或修改歌词。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vocabulary_import_readonly"),
                )
                val activeRepositoryPresent = (dictionaryOnlyUse && dictionaryImportRepository != null) ||
                    (membershipOnlyUse && membershipImportRepository != null) ||
                    (combinedUses && combinedImportRepository != null)
                val canConfirmNow = activeRepositoryPresent &&
                    readyPlanExists &&
                    !planLoading &&
                    !applying &&
                    stalePlanMessage == null &&
                    appliedSummary == null &&
                    membershipAppliedSummary == null &&
                    combinedAppliedSummary == null &&
                    plannedRows == preview.validRows &&
                    plannedResolutions == resolutions &&
                    preview.canConfirm(draft.errorsAcknowledged)
                PrimaryStudyButton(
                    onClick = { confirmImport() },
                    enabled = canConfirmNow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vocabulary_import_confirm"),
                ) {
                    Text(
                        when {
                            combinedAppliedSummary != null ||
                                appliedSummary != null ||
                                membershipAppliedSummary != null -> "已导入"
                            ((dictionaryOnlyUse && dictionaryImportRepository == null) ||
                                (membershipOnlyUse && membershipImportRepository == null) ||
                                (combinedUses && combinedImportRepository == null)) ->
                                "确认导入（暂未开放）"
                            applying -> "正在导入…"
                            else -> "确认导入"
                        },
                    )
                }
            }

            TertiaryStudyButton(
                onClick = { handleBack() },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vocabulary_import_cancel"),
            ) { Text("取消") }
            Text(
                text = "选择、映射或取消都不会修改现有词库。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vocabulary_import_footer_hint"),
            )
        }
    }

    if (routeSheetOpen) {
        RouteSourceSheet(
            state = RouteSheetUiState(
                kind = ImportFileKind.VOCABULARY,
                currentRoute = effectiveRoute,
                otherAppHandlerLabel = vocabularyOtherAppLabel,
            ),
            onSelectRoute = { _, route ->
                routeSheetOpen = false
                launchPicker(route)
            },
            onDismiss = { routeSheetOpen = false },
        )
    }
}

private const val MAX_PLAN_ITEMS = 12

private fun languageLabel(tag: String): String =
    SupportedLanguage.fromTag(tag)?.displayName ?: tag

private fun sensesLabel(senses: List<VocabularySenseTuple>): String =
    if (senses.isEmpty()) "无释义" else senses.joinToString(" / ") { it.label() }

private fun headChangeLines(head: VocabularyDictionaryHeadPlan): List<String> = buildList {
    if (head.displayFormChanged && head.priorDisplayForm != null) {
        add("词头写法：${head.priorDisplayForm} → ${head.proposedDisplayForm}")
    }
    head.fieldChanges.forEach { change ->
        add(
            "${head.proposedDisplayForm} · ${change.field.label}：" +
                "${change.from ?: "（空）"} → ${change.to}",
        )
    }
    if (head.existedBefore) {
        head.addedSenses.forEach { sense ->
            add("${head.proposedDisplayForm} · 新增释义：${sense.label()}")
        }
    }
}

private fun limitedList(items: List<String>): String =
    if (items.isEmpty()) {
        "无"
    } else if (items.size <= MAX_PLAN_ITEMS) {
        items.joinToString("；")
    } else {
        items.take(MAX_PLAN_ITEMS).joinToString("；") + "；… 共 ${items.size} 项"
    }

@Composable
private fun CombinedPlanSection(
    plan: VocabularyCombinedImportPlan,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(modifier = modifier.testTag("vocabulary_combined_plan")) {
        Text(
            text = "组合导入差异预览",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_combined_plan_title"),
        )
        Text(
            text = "有效输入行 ${plan.validRowCount} 行" +
                " · 词头：新增 ${plan.newHeads} 个，匹配 ${plan.matchedHeads} 个" +
                "（更新 ${plan.updatedHeads}，保留 ${plan.retainedHeads}）" +
                " · 字段冲突 ${plan.fieldConflicts} 个" +
                " · 分组：目标 ${plan.membershipTargetCount} 个，" +
                "新增成员 ${plan.membershipAdditions} 个，已匹配 ${plan.membershipUnchanged} 个",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_combined_plan_totals"),
        )
        Text(
            text = "确认导入会同时应用下方词头差异与分组成员；被跳过的错误行不会写入任何用途，歧义项按明确选择应用。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_combined_plan_note"),
        )
    }
}

@Composable
private fun CombinedAppliedSummarySection(
    summary: VocabularyCombinedAppliedSummary,
    skippedRows: Int,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(modifier = modifier.testTag("vocabulary_combined_applied_summary")) {
        Text(
            text = "组合导入完成",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_combined_applied_title"),
        )
        Text(
            text = "已确认有效输入行 ${summary.validRowCount} 行" +
                " · 词头：新增 ${summary.newHeads} 个，匹配 ${summary.matchedHeads} 个" +
                "（更新 ${summary.updatedHeads}，保留 ${summary.retainedHeads}）" +
                " · 更新字段 ${summary.fieldConflicts} 个" +
                " · 分组：目标 ${summary.membershipTargetCount} 个" +
                "（新建 ${summary.membership.groupCreationCount}），" +
                "新增成员 ${summary.membershipAdditions} 个，已匹配 ${summary.membershipUnchanged} 个",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_combined_applied_totals"),
        )
        Text(
            text = "已跳过错误行 $skippedRows 行 · 未应用待确认 ${summary.dictionary.unresolved} 条",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_combined_applied_skipped"),
        )
        Text(
            text = "未创建新的复习卡片；已有笔记、纠正、歌词位置、学习记录与复习进度保持不变。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_combined_applied_note"),
        )
    }
}

@Composable
private fun DictionaryPlanSection(
    plan: VocabularyDictionaryPlan,
    onBindingResolution: (VocabularyHeadIdentity, VocabularyBindingResolution) -> Unit,
    onSenseResolution: (VocabularySenseResolutionKey, VocabularySenseResolution) -> Unit,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(modifier = modifier.testTag("vocabulary_dictionary_plan")) {
        Text(
            text = "词典差异预览",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_plan_title"),
        )
        Text(
            text = "新增词头 ${plan.additions} 个 · 匹配 ${plan.matches} 个（更新 ${plan.updated}，保留 ${plan.retained}）" +
                " · 新增释义 ${plan.addedSenses} 条 · 变更字段 ${plan.changedFields} 个" +
                " · 保留字段值 ${plan.retainedValues} 个 · 待确认 ${plan.unresolved} 条",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_plan_totals"),
        )
        plan.languages.forEach { languagePlan ->
            DictionaryLanguagePlanSection(
                languagePlan = languagePlan,
                onBindingResolution = onBindingResolution,
                onSenseResolution = onSenseResolution,
            )
        }
        Text(
            text = "仅对无歧义词头自动应用；待确认的歧义释义或词头绑定保留原值，不猜测词头身份或配对读音。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_plan_note"),
        )
    }
}

@Composable
private fun DictionaryLanguagePlanSection(
    languagePlan: VocabularyLanguageDictionaryPlan,
    onBindingResolution: (VocabularyHeadIdentity, VocabularyBindingResolution) -> Unit,
    onSenseResolution: (VocabularySenseResolutionKey, VocabularySenseResolution) -> Unit,
) {
    val language = languagePlan.language
    val name = languageLabel(language)
    var inspectedHead by remember(languagePlan) { mutableStateOf<VocabularyDictionaryHeadPlan?>(null) }
    val inspectableHeads = languagePlan.heads
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vocabulary_plan_language_$language"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "$name：新增 ${languagePlan.additions.size} · 匹配 ${languagePlan.matches.size}" +
                "（更新 ${languagePlan.updated.size}，保留 ${languagePlan.retained.size}）· 待确认 ${languagePlan.unresolvedTuples}",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("vocabulary_plan_summary_$language"),
        )
        val additionLines = languagePlan.additions.map { head ->
            "${head.proposedDisplayForm}（${sensesLabel(head.proposedSenses)}）"
        }
        Text(
            text = "新增词头：${limitedList(additionLines)}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_plan_additions_$language"),
        )
        val matchLines = languagePlan.matches.map { head ->
            val state = if (head.hasChanges) "更新" else "保留"
            "${head.proposedDisplayForm}（$state）"
        }
        Text(
            text = "匹配词头：${limitedList(matchLines)}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_plan_matches_$language"),
        )
        val changeLines = languagePlan.heads.flatMap { headChangeLines(it) }
        Text(
            text = "变更：${limitedList(changeLines)}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_plan_changes_$language"),
        )
        if (inspectableHeads.isNotEmpty()) {
            Text(
                text = "点按词头查看旧值、提议值与生效来源",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("vocabulary_plan_inspect_hint_$language"),
            )
            inspectableHeads.take(MAX_PREVIEW_ROWS).forEach { head ->
                TextButton(
                    onClick = { inspectedHead = head },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vocabulary_plan_inspect_${language}_${head.normalizedForm}"),
                ) {
                    Text(
                        text = head.proposedDisplayForm,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        val retainedHeads = languagePlan.retained.map { it.proposedDisplayForm }
        Text(
            text = "保留：词头 ${languagePlan.retained.size} 个" +
                (if (retainedHeads.isEmpty()) "" else "（${limitedList(retainedHeads)}）") +
                " · 保留字段值 ${languagePlan.retainedValues} 个",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_plan_retained_$language"),
        )
        if (languagePlan.unresolved.isNotEmpty()) {
            val unresolved = languagePlan.unresolved.map { head ->
                "${head.proposedDisplayForm}：${head.unresolvedReasons.joinToString("；")}"
            }
            Text(
                text = "待确认（不应用）：${limitedList(unresolved)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("vocabulary_plan_unresolved_$language"),
            )
        }
        val bindingHeads = languagePlan.heads.filter { it.bindingCandidates.isNotEmpty() }
        if (bindingHeads.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vocabulary_binding_section_$language"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "不确定的日语词头绑定（假名候选仅供参考，未选择时不写入）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                bindingHeads.forEach { head ->
                    BindingResolutionControls(
                        head = head,
                        onBindingResolution = onBindingResolution,
                    )
                }
            }
        }
        val ambiguousHeads = languagePlan.ambiguousSenseHeads
        if (ambiguousHeads.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vocabulary_ambiguous_sense_section_$language"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "歧义释义替换（旧释义全部保留，等待明确选择）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                ambiguousHeads.forEach { head ->
                    AmbiguousSenseControls(
                        head = head,
                        onSenseResolution = onSenseResolution,
                    )
                }
            }
        }
        inspectedHead?.let { head ->
            VocabularyDictionaryHeadInspectDialog(
                head = head,
                onDismiss = { inspectedHead = null },
            )
        }
    }
}

@Composable
private fun VocabularyDictionaryHeadInspectDialog(
    head: VocabularyDictionaryHeadPlan,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("vocabulary_head_inspect_close"),
            ) { Text("关闭") }
        },
        title = { Text(head.proposedDisplayForm) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = when (head.status) {
                        VocabularyDictionaryHeadStatus.ADDITION -> "新增词头"
                        VocabularyDictionaryHeadStatus.UPDATED -> "更新词头"
                        VocabularyDictionaryHeadStatus.RETAINED -> "保留词头"
                        else -> head.status.name
                    },
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.testTag("vocabulary_head_inspect_status"),
                )
                head.fieldChanges.forEach { change ->
                    FieldInspectRow(
                        label = change.field.label,
                        oldValue = change.from,
                        proposedValue = change.to,
                        effectiveSource = "导入词典",
                        tag = "vocabulary_head_field_${change.field.name}",
                    )
                }
                head.retainedValues.forEach { retained ->
                    FieldInspectRow(
                        label = retained.field.label,
                        oldValue = retained.value,
                        proposedValue = retained.value,
                        effectiveSource = "保留原值",
                        tag = "vocabulary_head_retained_${retained.field.name}_${retained.senseIndex}",
                    )
                }
                if (head.addedSenses.isNotEmpty()) {
                    head.addedSenses.forEachIndexed { index, sense ->
                        Text(
                            text = "新增释义 ${index + 1}：${sense.label()}（导入词典）",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("vocabulary_head_added_sense_$index"),
                        )
                    }
                }
                if (head.status == VocabularyDictionaryHeadStatus.ADDITION) {
                    Text(
                        text = "提议：${sensesLabel(head.proposedSenses)}（导入词典）",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("vocabulary_head_proposed_senses"),
                    )
                }
                Text(
                    text = "旧值：" + (head.priorSenses.takeIf { it.isNotEmpty() }?.let(::sensesLabel) ?: "（空）"),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("vocabulary_head_inspect_old"),
                )
                Text(
                    text = "提议：" + sensesLabel(head.proposedSenses),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("vocabulary_head_inspect_proposed"),
                )
                Text(
                    text = "生效来源：" + when (head.status) {
                        VocabularyDictionaryHeadStatus.RETAINED -> "保留原值"
                        else -> "导入词典"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("vocabulary_head_inspect_source"),
                )
            }
        },
        modifier = Modifier.testTag("vocabulary_head_inspect_dialog"),
    )
}

@Composable
private fun FieldInspectRow(
    label: String,
    oldValue: String?,
    proposedValue: String?,
    effectiveSource: String,
    tag: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(text = label, style = MaterialTheme.typography.labelMedium)
        Text(
            text = "旧值：${oldValue ?: "（空）"}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = "提议：${proposedValue ?: "（空）"}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = "生效来源：$effectiveSource",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun BindingResolutionControls(
    head: VocabularyDictionaryHeadPlan,
    onBindingResolution: (VocabularyHeadIdentity, VocabularyBindingResolution) -> Unit,
) {
    val source = head.sourceIdentity
    val suffix = "${source.language}_${source.normalizedForm}"
    val resolution = head.bindingResolution
    val candidateLines = head.bindingCandidates.joinToString("、") {
        "${it.displayForm}（${it.source.label}）"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vocabulary_binding_$suffix"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "词头「${source.normalizedForm}」可能对应：$candidateLines",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_binding_candidates_$suffix"),
        )
        Text(
            text = when (resolution) {
                null, VocabularyBindingResolution.Unresolved ->
                    "尚未选择：此词头暂不写入。请选择绑定目标、作为独立词头导入，或不应用。"
                VocabularyBindingResolution.KeepSeparate -> "已选择：作为独立词头导入"
                VocabularyBindingResolution.LeaveUnapplied -> "已选择：不应用此词头"
                is VocabularyBindingResolution.BindTo ->
                    "已选择：绑定到 ${resolution.identity.normalizedForm}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_binding_state_$suffix"),
        )
        head.bindingCandidates.forEach { candidate ->
            val selected = (resolution as? VocabularyBindingResolution.BindTo)
                ?.identity == candidate.identity
            StudyChoiceChip(
                label = "绑定到 ${candidate.displayForm}（${candidate.source.label}）",
                selected = selected,
                onClick = { onBindingResolution(source, VocabularyBindingResolution.BindTo(candidate.identity)) },
                modifier = Modifier.testTag(
                    "vocabulary_binding_candidate_${suffix}_${candidate.identity.normalizedForm}",
                ),
            )
        }
        StudyChoiceChip(
            label = "作为独立词头导入",
            selected = resolution == VocabularyBindingResolution.KeepSeparate,
            onClick = { onBindingResolution(source, VocabularyBindingResolution.KeepSeparate) },
            modifier = Modifier.testTag("vocabulary_binding_separate_$suffix"),
        )
        StudyChoiceChip(
            label = "不应用此词头",
            selected = resolution == VocabularyBindingResolution.LeaveUnapplied,
            onClick = { onBindingResolution(source, VocabularyBindingResolution.LeaveUnapplied) },
            modifier = Modifier.testTag("vocabulary_binding_skip_$suffix"),
        )
    }
}

@Composable
private fun AmbiguousSenseControls(
    head: VocabularyDictionaryHeadPlan,
    onSenseResolution: (VocabularySenseResolutionKey, VocabularySenseResolution) -> Unit,
) {
    val suffix = "${head.language}_${head.normalizedForm}"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vocabulary_ambiguous_senses_$suffix"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "词头「${head.proposedDisplayForm}」现有释义：" +
                head.priorSenses.mapIndexed { index, tuple -> "${index + 1}. ${tuple.label()}" }
                    .joinToString("；"),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_ambiguous_old_$suffix"),
        )
        head.ambiguousSenses.forEachIndexed { ambiguousIndex, ambiguous ->
            val key = VocabularySenseResolutionKey(head.identity, ambiguous.incoming)
            Text(
                text = "待确认「${ambiguous.incoming.label()}」：${ambiguous.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(
                    "vocabulary_ambiguous_entry_${suffix}_$ambiguousIndex",
                ),
            )
            ambiguous.candidateSenseIndexes.forEach { senseIndex ->
                val old = head.priorSenses.getOrNull(senseIndex)
                StudyChoiceChip(
                    label = "更新第 ${senseIndex + 1} 条：${old?.label() ?: "旧释义"}",
                    selected = false,
                    onClick = {
                        onSenseResolution(
                            key,
                            VocabularySenseResolution.PatchExisting(senseIndex),
                        )
                    },
                    modifier = Modifier.testTag(
                        "vocabulary_sense_patch_${suffix}_${ambiguousIndex}_$senseIndex",
                    ),
                )
            }
            StudyChoiceChip(
                label = "新增为独立释义：${ambiguous.incoming.label()}",
                selected = false,
                onClick = { onSenseResolution(key, VocabularySenseResolution.AddNew) },
                modifier = Modifier.testTag(
                    "vocabulary_sense_add_${suffix}_$ambiguousIndex",
                ),
            )
            StudyChoiceChip(
                label = "不应用这条释义",
                selected = false,
                onClick = { onSenseResolution(key, VocabularySenseResolution.LeaveUnapplied) },
                modifier = Modifier.testTag(
                    "vocabulary_sense_skip_${suffix}_$ambiguousIndex",
                ),
            )
        }
    }
}

@Composable
private fun DictionaryAppliedSummarySection(
    summary: VocabularyDictionaryAppliedSummary,
    skippedRows: Int,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(modifier = modifier.testTag("vocabulary_applied_summary")) {
        Text(
            text = "导入完成",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_applied_title"),
        )
        Text(
            text = "新增词头 ${summary.additions} 个 · 匹配 ${summary.matches} 个（更新 ${summary.updated}，保留 ${summary.retained}）",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_applied_totals"),
        )
        Text(
            text = "新增释义 ${summary.addedSenses} 条 · 更新字段 ${summary.changedFields} 个 · 保留字段值 ${summary.retainedValues} 个",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_applied_fields"),
        )
        Text(
            text = "未应用待确认 ${summary.unresolved} 条 · 已跳过错误行 $skippedRows 行",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_applied_skipped"),
        )
        summary.languages.forEach { language ->
            Text(
                text = "${languageLabel(language.language)}：新增 ${language.additions} · 匹配 ${language.matches}" +
                    "（更新 ${language.updated}，保留 ${language.retained}）· 新增释义 ${language.addedSenses}" +
                    " · 待确认 ${language.unresolved}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("vocabulary_applied_language_${language.language}"),
            )
        }
        Text(
            text = "未创建新的复习卡片；已有笔记、纠正、歌词位置、学习记录与复习进度保持不变。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_applied_note"),
        )
    }
}

@Composable
private fun MembershipPlanSection(
    plan: VocabularyMembershipPlan,
    modifier: Modifier = Modifier,
) {
    var inspectedTarget by remember(plan) { mutableStateOf<VocabularyMembershipTargetPlan?>(null) }
    var inspectedMember by remember(plan) { mutableStateOf<VocabularyMembershipMemberPlan?>(null) }
    StudySectionCard(modifier = modifier.testTag("vocabulary_membership_plan")) {
        Text(
            text = "分组词表差异预览",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_membership_plan_title"),
        )
        Text(
            text = "目标分组 ${plan.targetCount} 个（新建 ${plan.groupCreationCount}，已有 ${plan.existingGroupCount}）" +
                " · 未匹配新增 ${plan.additions} 个 · 已匹配 ${plan.unchanged} 个" +
                " · 合并重复行 ${plan.duplicateRows} 行",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_membership_plan_totals"),
        )
        plan.targets.forEach { target ->
            MembershipTargetSection(
                target = target,
                onInspectTarget = {
                    inspectedMember = null
                    inspectedTarget = target
                },
                onInspectMember = { member ->
                    inspectedTarget = target
                    inspectedMember = member
                },
            )
        }
        val target = inspectedTarget
        if (target != null) {
            MembershipInspectDialog(
                target = target,
                member = inspectedMember,
                onDismiss = {
                    inspectedTarget = null
                    inspectedMember = null
                },
            )
        }
        Text(
            text = "仅新增缺少的成员；已是成员的词头只保留一次，未出现在文件中的成员和其他分组保持不变。预设或自定义分组在首次使用时保存名称。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_membership_plan_note"),
        )
    }
}

@Composable
private fun MembershipTargetSection(
    target: VocabularyMembershipTargetPlan,
    onInspectTarget: () -> Unit,
    onInspectMember: (VocabularyMembershipMemberPlan) -> Unit,
) {
    val suffix = "${target.language}_${target.groupKey}"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vocabulary_membership_target_$suffix"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
            TextButton(
            onClick = onInspectTarget,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("vocabulary_membership_target_title_$suffix"),
        ) {
            Text(
                text = "${target.displayName}（${languageLabel(target.language)}）· " +
                    if (target.groupExistedBefore) "已有分组" else "新建分组",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text(
            text = "未匹配新增 ${target.additions.size} 个 · 已匹配 ${target.unchanged.size} 个" +
                " · 合并重复行 ${target.duplicateRows} 行",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_membership_target_summary_$suffix"),
        )
        Text(
            text = "新增成员：${limitedList(target.additions.map { it.displayForm })}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_membership_target_additions_$suffix"),
        )
        target.additions.take(MAX_PREVIEW_ROWS).forEach { member ->
            TextButton(
                onClick = { onInspectMember(member) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vocabulary_membership_member_inspect_${suffix}_${member.normalizedForm}"),
            ) {
                Text(
                    text = member.displayForm,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Text(
            text = "已匹配成员：${limitedList(target.unchanged.map { it.displayForm })}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("vocabulary_membership_target_matches_$suffix"),
        )
        target.unchanged.take(MAX_PREVIEW_ROWS).forEach { member ->
            TextButton(
                onClick = { onInspectMember(member) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vocabulary_membership_member_inspect_${suffix}_${member.normalizedForm}"),
            ) {
                Text(
                    text = member.displayForm,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun PreviewRowInspectDialog(
    row: VocabularyPreviewRow,
    validRow: VocabularyValidRow?,
    dictionaryPlan: VocabularyDictionaryPlan?,
    membershipPlan: VocabularyMembershipPlan?,
    onDismiss: () -> Unit,
) {
    val head = validRow?.let { valid ->
        dictionaryPlan?.languages
            ?.firstOrNull { it.language == valid.language.tag }
            ?.heads
            ?.firstOrNull { it.normalizedForm == valid.normalizedForm }
    }
    val member = validRow?.let { valid ->
        membershipPlan?.targets
            ?.firstOrNull { target ->
                target.language == valid.language.tag &&
                    (valid.groupKey == null || target.groupKey == valid.groupKey)
            }
            ?.members
            ?.firstOrNull { it.normalizedForm == valid.normalizedForm }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("vocabulary_preview_row_inspect_close"),
            ) { Text("关闭") }
        },
        title = { Text("第 ${row.sourceRowNumber} 行") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (row.status == VocabularyPreviewRowStatus.VALID) "有效行" else "错误行",
                    modifier = Modifier.testTag("vocabulary_preview_row_inspect_status"),
                )
                row.reason?.let { reason ->
                    Text(
                        text = reason,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("vocabulary_preview_row_inspect_reason"),
                    )
                }
                Text(
                    text = "旧值：" + when {
                        head != null -> head.priorSenses.takeIf { it.isNotEmpty() }?.let(::sensesLabel) ?: "（空）"
                        member?.alreadyMember == true -> "已是成员"
                        else -> "（空）"
                    },
                    modifier = Modifier.testTag("vocabulary_preview_row_inspect_old"),
                )
                Text(
                    text = "提议：" + when {
                        row.status == VocabularyPreviewRowStatus.REJECTED -> "不应用"
                        head != null -> sensesLabel(head.proposedSenses)
                        member != null && !member.alreadyMember -> "新增成员"
                        member?.alreadyMember == true -> "保留成员"
                        else -> row.cells.joinToString(" | ")
                    },
                    modifier = Modifier.testTag("vocabulary_preview_row_inspect_proposed"),
                )
                Text(
                    text = "生效来源：" + when {
                        row.status == VocabularyPreviewRowStatus.REJECTED -> "错误行未应用"
                        head != null -> "导入词典"
                        member != null -> "分组词表"
                        else -> "导入文件"
                    },
                    modifier = Modifier.testTag("vocabulary_preview_row_inspect_source"),
                )
            }
        },
        modifier = Modifier.testTag("vocabulary_preview_row_inspect_dialog"),
    )
}

@Composable
private fun MembershipInspectDialog(
    target: VocabularyMembershipTargetPlan,
    member: VocabularyMembershipMemberPlan?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("vocabulary_membership_inspect_close"),
            ) { Text("关闭") }
        },
        title = { Text(member?.displayForm ?: target.displayName) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "旧值：" + when {
                        member == null && target.groupExistedBefore ->
                            target.priorDisplayName ?: target.displayName
                        member?.alreadyMember == true -> "已是成员"
                        member != null -> "（空）"
                        else -> "（空）"
                    },
                    modifier = Modifier.testTag("vocabulary_membership_inspect_old"),
                )
                Text(
                    text = "提议：" + when {
                        member == null -> target.displayName
                        member.alreadyMember -> "保留成员"
                        else -> "新增成员"
                    },
                    modifier = Modifier.testTag("vocabulary_membership_inspect_proposed"),
                )
                Text(
                    text = "生效来源：分组词表",
                    modifier = Modifier.testTag("vocabulary_membership_inspect_source"),
                )
            }
        },
        modifier = Modifier.testTag("vocabulary_membership_inspect_dialog"),
    )
}

@Composable
private fun MembershipAppliedSummarySection(
    summary: VocabularyMembershipAppliedSummary,
    skippedRows: Int,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(modifier = modifier.testTag("vocabulary_membership_applied_summary")) {
        Text(
            text = "分组词表导入完成",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("vocabulary_membership_applied_title"),
        )
        Text(
            text = "目标分组 ${summary.targetCount} 个（新建 ${summary.groupCreationCount}）" +
                " · 新增成员 ${summary.additions} 个 · 已匹配 ${summary.unchanged} 个" +
                " · 合并重复行 ${summary.duplicateRows} 行",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_membership_applied_totals"),
        )
        Text(
            text = "已跳过错误行 $skippedRows 行",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("vocabulary_membership_applied_skipped"),
        )
        summary.targets.forEach { target ->
            val suffix = "${target.language}_${target.groupKey}"
            Text(
                text = "${target.displayName}（${languageLabel(target.language)}）：新增 ${target.added} 个" +
                    " · 已是成员 ${target.unchanged} 个 · 合并重复行 ${target.duplicateRows} 行" +
                    if (target.groupCreated) " · 新建分组" else "",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("vocabulary_membership_applied_target_$suffix"),
            )
        }
        Text(
            text = "未创建词典词条、学习记录或个人标签；既有词典、笔记、评分、复习计划及其它分组保持不变。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("vocabulary_membership_applied_note"),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DestinationGroupControls(
    configuration: VocabularyImportConfiguration,
    enabled: Boolean,
    onChange: (String?) -> Unit,
) {
    val destinationKey = configuration.destinationGroup?.takeIf { it.isNotBlank() }
        ?.let { VocabularyGroupPolicy.normalizeKey(it) }
    Text(
        text = "目标分组（分组列留空时使用）",
        style = MaterialTheme.typography.labelLarge,
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        VocabularyGroupPolicy.presetsFor(configuration.defaultLanguage).forEach { preset ->
            val selected = destinationKey == VocabularyGroupPolicy.normalizeKey(preset)
            StudyChoiceChip(
                label = preset,
                selected = selected,
                enabled = enabled,
                onClick = { onChange(if (selected) null else preset) },
                modifier = Modifier.testTag("destination_preset_$preset"),
            )
        }
    }
    OutlinedTextField(
        value = configuration.destinationGroup.orEmpty(),
        onValueChange = { value ->
            onChange(value.takeIf { it.isNotEmpty() })
        },
        enabled = enabled,
        singleLine = true,
        label = { Text("自定义目标分组") },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("destination_group_input"),
    )
}

@Composable
private fun VocabularyColumnSelector(
    column: VocabularyColumn,
    selectedIndex: Int?,
    header: List<String>?,
    sampleByColumn: List<String?>,
    columnCount: Int,
    enabled: Boolean,
    onSelect: (Int?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = selectedIndex?.let { columnLabel(it, header, sampleByColumn) } ?: "未映射"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = column.label + if (column == VocabularyColumn.HEADWORD) " *" else "",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(0.4f),
        )
        Box(modifier = Modifier.weight(0.6f)) {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("map_${column.key}"),
            ) {
                Text(
                    text = selectedLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("未映射") },
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                    modifier = Modifier.testTag("map_${column.key}_none"),
                )
                for (index in 0 until columnCount) {
                    DropdownMenuItem(
                        text = { Text(columnLabel(index, header, sampleByColumn)) },
                        onClick = {
                            expanded = false
                            onSelect(index)
                        },
                        modifier = Modifier.testTag("map_${column.key}_col_$index"),
                    )
                }
            }
        }
    }
}

private fun columnLabel(
    index: Int,
    header: List<String>?,
    sampleByColumn: List<String?>,
): String {
    val headerName = header?.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
    val base = if (headerName != null) "$headerName（列 ${index + 1}）" else "列 ${index + 1}"
    val sample = sampleByColumn.getOrNull(index)?.take(18)?.takeIf { it.isNotBlank() }
    return if (sample != null) "$base · $sample" else base
}
