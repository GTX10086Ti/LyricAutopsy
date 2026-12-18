package com.lyricautopsy.app.vocabulary

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.background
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

                Text(
                    text = "仅预览：本次不会写入词库。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("vocabulary_import_readonly"),
                )
                PrimaryStudyButton(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vocabulary_import_confirm"),
                ) { Text("确认导入（暂未开放）") }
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
