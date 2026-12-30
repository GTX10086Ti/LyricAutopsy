package com.lyricautopsy.app.pronunciation

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.NewLexemeDialog
import com.lyricautopsy.app.audioimport.AudioSelectionResult
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.PendingPronunciationEntity
import com.lyricautopsy.app.data.PendingPronunciationRow
import com.lyricautopsy.app.library.AndroidSelectionClipboard
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.LexemeCreationPolicy
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
import com.lyricautopsy.app.library.NewLexemePrefill
import com.lyricautopsy.app.library.RecallCueOutcome
import com.lyricautopsy.app.library.SelectionClipboard
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.playback.PlaybackController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val PRONUNCIATION_TASKS_TAB_ISSUES = "issues"
const val PRONUNCIATION_TASKS_TAB_PENDING = "pending"

/**
 * Ticket 26 + Ticket 27 · Stories 47–50 · Storyboard A 08 `发音清单`.
 *
 * Two tabs: **发音存疑 N** (the independent Ticket 24 flag/note list) and
 * **待补充发音 M** (literal pending requests addressed by `requestUuid`).
 * The pending tab supports subset/all batch copy and RFC-4180 CSV export, plus
 * **绑定文件**: pick one personal recording, preview it, then choose an existing
 * lexeme identity or create a new one. Staging and the single atomic commit of
 * attachment + new lexeme + removal of exactly that `requestUuid` belong to
 * [PendingPronunciationBindingRepository]. Cancelling the picker or target
 * selection separately, or any decoding/storage/commit failure, leaves all
 * requests, flags and notes untouched.
 */
@Composable
fun PronunciationTasksScreen(
    pendingRepository: PendingPronunciationRepository,
    modifier: Modifier = Modifier,
    flagRepository: PronunciationFlagRepository? = null,
    selectionClipboard: SelectionClipboard? = null,
    csvExportSink: ((String) -> Unit)? = null,
    initialTab: String = PRONUNCIATION_TASKS_TAB_PENDING,
    /** Ticket 27: real lexeme identities offered as binding targets. */
    lexemeDao: LexemeDao? = null,
    bindingRepository: PendingPronunciationBindingRepository? = null,
    resolveUriDisplayName: ((String) -> String)? = null,
    /** Test seam for the SAF file picker; production leaves null. */
    pickAudioResults: (() -> List<AudioSelectionResult>)? = null,
    audioPreviewer: PersonalAudioPreviewer? = null,
    playback: PlaybackController? = null,
    onBound: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val fallbackClipboard = remember(context) { AndroidSelectionClipboard(context) }
    val clipboard = selectionClipboard ?: fallbackClipboard
    val scope = rememberCoroutineScope()
    val displayNameResolver = resolveUriDisplayName
        ?: remember(context) { { uri: String -> AndroidPronunciationPackEnvironment(context).resolveDisplayName(uri) } }
    val bindPreviewer: PersonalAudioPreviewer = remember(context, audioPreviewer, playback) {
        audioPreviewer ?: PersonalAudioUriPreview(context, playback)
    }

    // Ticket 27: separate picker and target-selection steps. All state is scoped
    // to one requestUuid; cancelling or failing never mutates DB or managed files.
    var bindRequest by remember { mutableStateOf<PendingPronunciationRow?>(null) }
    var pickedAudio by remember { mutableStateOf<NewLexemePersonalAudio?>(null) }
    var targetChooserOpen by remember { mutableStateOf(false) }
    var createTargetOpen by remember { mutableStateOf(false) }
    var targetLexemes by remember { mutableStateOf<List<LexemeEntity>>(emptyList()) }
    var previewingBindAudio by remember { mutableStateOf(false) }
    var bindingInProgress by remember { mutableStateOf(false) }
    var bindError by remember { mutableStateOf<String?>(null) }
    var bindStatus by remember { mutableStateOf<String?>(null) }
    val currentPickAudioResults by rememberUpdatedState(pickAudioResults)
    val currentDisplayNameResolver by rememberUpdatedState(displayNameResolver)

    DisposableEffect(bindPreviewer) {
        onDispose { bindPreviewer.stop() }
    }
    LaunchedEffect(targetChooserOpen, lexemeDao) {
        if (targetChooserOpen && lexemeDao != null) {
            targetLexemes = lexemeDao.lexemes()
        }
    }

    fun stopBindPreview() {
        bindPreviewer.stop()
        previewingBindAudio = false
    }

    fun closeBindingFlow(keepStatus: Boolean = false) {
        stopBindPreview()
        bindRequest = null
        pickedAudio = null
        targetChooserOpen = false
        createTargetOpen = false
        bindingInProgress = false
        bindError = null
        if (!keepStatus) bindStatus = null
    }

    fun handlePickedBindAudio(results: List<AudioSelectionResult>) {
        val request = bindRequest
        val pick = results.firstOrNull()
        if (request == null || pick == null) {
            // Picker cancelled: return to the list without opening target selection.
            closeBindingFlow()
            return
        }
        stopBindPreview()
        pickedAudio = NewLexemePersonalAudio(
            uriString = pick.uriString,
            displayName = currentDisplayNameResolver(pick.uriString),
        )
        bindError = null
        createTargetOpen = false
        targetChooserOpen = true
    }

    val bindAudioPicker = rememberLauncherForActivityResult(OpenPersonalAudioDocuments()) { results ->
        handlePickedBindAudio(results)
    }

    fun beginBind(item: PendingPronunciationRow) {
        if (bindingInProgress) return
        stopBindPreview()
        bindRequest = item
        pickedAudio = null
        bindError = null
        bindStatus = null
        val injected = currentPickAudioResults
        if (injected != null) {
            handlePickedBindAudio(injected())
        } else {
            bindAudioPicker.launch(Unit)
        }
    }

    fun bindToTarget(target: PendingBindingTarget) {
        val request = bindRequest
        val audio = pickedAudio
        val repository = bindingRepository
        if (request == null || audio == null || repository == null || bindingInProgress) return
        stopBindPreview()
        bindingInProgress = true
        bindError = null
        scope.launch {
            when (val outcome = repository.bindToExisting(request.requestUuid, target.lexemeId, audio)) {
                is PendingBindingOutcome.Bound -> {
                    bindStatus = "已绑定至 ${outcome.displayForm} · ${request.selectedText}"
                    closeBindingFlow(keepStatus = true)
                    onBound()
                }
                is PendingBindingOutcome.Invalid -> {
                    bindingInProgress = false
                    bindError = outcome.reason
                }
                is PendingBindingOutcome.Failed -> {
                    bindingInProgress = false
                    bindError = outcome.reason
                }
            }
        }
    }

    val pendingCreateAdapter = remember(bindingRepository, bindRequest) {
        val repository = bindingRepository
        val request = bindRequest
        if (repository == null || request == null) {
            null
        } else {
            object : LexemeLibraryRepository {
                override suspend fun create(
                    draft: NewLexemeDraft,
                    personalAudio: NewLexemePersonalAudio?,
                ): LexemeCreationOutcome {
                    val audio = personalAudio
                        ?: return LexemeCreationOutcome.Failed("请先选择发音文件")
                    return when (val outcome = repository.bindToNewLexeme(request.requestUuid, draft, audio)) {
                        is PendingBindingOutcome.Bound -> LexemeCreationOutcome.Created(
                            lexemeId = outcome.lexemeId,
                            externalUuid = "",
                            preference = LexemeCreationPolicy.studyPreferenceFor(draft.includeInStudyScope),
                            recognitionDefault = null,
                            personalAudioAttached = true,
                        )
                        is PendingBindingOutcome.Invalid -> LexemeCreationOutcome.Failed(outcome.reason)
                        is PendingBindingOutcome.Failed -> LexemeCreationOutcome.Failed(outcome.reason)
                    }
                }

                override suspend fun setRecallCue(lexemeId: Long, cue: String?): RecallCueOutcome =
                    RecallCueOutcome.Failed("不可用")
            }
        }
    }

    var activeTab by rememberSaveable(initialTab) {
        mutableStateOf(if (initialTab == PRONUNCIATION_TASKS_TAB_ISSUES) PRONUNCIATION_TASKS_TAB_ISSUES else PRONUNCIATION_TASKS_TAB_PENDING)
    }
    val pendingRows by remember(pendingRepository) { pendingRepository.observePending() }
        .collectAsState(initial = emptyList())
    val flaggedFlow = remember(flagRepository) {
        flagRepository?.observeFlaggedTargets() ?: flowOf(emptyList<FlaggedPronunciationEntry>())
    }
    val flaggedEntries by flaggedFlow.collectAsState(initial = emptyList())
    val flaggedVisible = remember(flaggedEntries) { filterFlaggedPronunciations(flaggedEntries, "") }

    // Null means "all currently loaded rows selected" until the learner first
    // changes selection explicitly. Identity is always requestUuid, never text.
    var explicitSelection by remember { mutableStateOf<Set<String>?>(null) }
    val selectedIds = remember(pendingRows, explicitSelection) {
        val allIds = pendingRows.map { it.requestUuid }.toSet()
        (explicitSelection ?: allIds).filter { it in allIds }.toSet()
    }
    val selectedRows = remember(pendingRows, selectedIds) {
        pendingRows.filter { it.requestUuid in selectedIds }.map { row ->
            PendingPronunciationEntity(
                requestUuid = row.requestUuid,
                language = row.language,
                selectedText = row.selectedText,
                lexemeId = row.lexemeId,
                trackExternalUuid = row.trackExternalUuid,
                versionUuid = row.versionUuid,
                lineKey = row.lineKey,
                contextText = row.contextText,
                createdAt = row.createdAt,
            )
        }
    }
    val allSelected = selectedRows.size == pendingRows.size && pendingRows.isNotEmpty()
    var exportStatus by remember { mutableStateOf<String?>(null) }
    val currentSelectedRows by rememberUpdatedState(selectedRows)

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PENDING_CSV_MIME_TYPE),
    ) { uri ->
        val rowsSnapshot = currentSelectedRows
        scope.launch {
            val result = performPendingCsvSafWrite(
                uri = uri,
                rows = rowsSnapshot,
                writeCsv = { targetUri, bytes ->
                    withContext(Dispatchers.IO) {
                        val stream = context.contentResolver.openOutputStream(targetUri)
                            ?: error("无法写入所选文件")
                        stream.use { it.write(bytes) }
                    }
                },
            )
            exportStatus = result.statusMessage
        }
    }

    fun beginExportCsv() {
        val rowsSnapshot = currentSelectedRows
        if (rowsSnapshot.isEmpty()) return
        val sink = csvExportSink
        if (sink != null) {
            scope.launch {
                exportStatus = runCatching {
                    val csv = buildPendingPronunciationsCsv(rowsSnapshot)
                    sink(csv)
                    "已导出 ${rowsSnapshot.size} 条待补充发音"
                }.getOrElse { "导出失败，请重试。请求已保留" }
            }
        } else {
            createDocument.launch(PENDING_CSV_FILE_NAME)
        }
    }

    BackHandler {
        if (createTargetOpen || targetChooserOpen || bindRequest != null) {
            closeBindingFlow()
        } else {
            onBack()
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("pronunciation_tasks_dialog"),
        ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onBack,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pronunciation_tasks_back")
                            .semantics { contentDescription = "返回" },
                    ) {
                        Text("← 返回", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "发音清单",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                            .testTag("pronunciation_tasks_title")
                            .semantics { heading() },
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(modifier = Modifier.padding(4.dp)) {
                        TasksTabButton(
                            label = "发音存疑 ${flaggedVisible.size}",
                            selected = activeTab == PRONUNCIATION_TASKS_TAB_ISSUES,
                            onClick = { activeTab = PRONUNCIATION_TASKS_TAB_ISSUES },
                            tag = "tasks_tab_issues",
                            modifier = Modifier.weight(1f),
                        )
                        TasksTabButton(
                            label = "待补充发音 ${pendingRows.size}",
                            selected = activeTab == PRONUNCIATION_TASKS_TAB_PENDING,
                            onClick = { activeTab = PRONUNCIATION_TASKS_TAB_PENDING },
                            tag = "tasks_tab_pending",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                if (activeTab == PRONUNCIATION_TASKS_TAB_PENDING) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Text(
                                text = "在外部准备录音后，回到这里选择绑定目标。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "点「绑定文件」选择录音与目标词条；也可批量复制或导出 CSV 准备录音。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            bindStatus?.let { message ->
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .testTag("pending_bind_status"),
                                )
                            }
                        }
                        if (pendingRows.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "待补充列表已清空",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("pending_empty_state"),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("pending_list"),
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(items = pendingRows, key = { it.requestUuid }) { item ->
                                    PendingRequestCard(
                                        item = item,
                                        selected = item.requestUuid in selectedIds,
                                        onToggle = {
                                            explicitSelection =
                                                togglePendingSelection(selectedIds, item.requestUuid)
                                        },
                                        onBind = { beginBind(item) },
                                        bindEnabled = bindingRepository != null,
                                    )
                                }
                            }
                        }

                        Surface(
                            tonalElevation = 3.dp,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TextButton(
                                        onClick = {
                                            explicitSelection = pendingSelectAllTarget(
                                                currentSelected = selectedIds,
                                                allIds = pendingRows.map { it.requestUuid }.toSet(),
                                            )
                                        },
                                        enabled = pendingRows.isNotEmpty(),
                                        modifier = Modifier
                                            .heightIn(min = 40.dp)
                                            .testTag("pending_select_all"),
                                    ) {
                                        Text(if (allSelected) "取消全选" else "全选")
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    Text(
                                        text = "已选 ${selectedRows.size} / ${pendingRows.size}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("pending_selection_count"),
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            if (selectedRows.isEmpty()) return@OutlinedButton
                                            clipboard.copy(buildPendingPronunciationsCopyText(selectedRows))
                                            exportStatus = "已复制 ${selectedRows.size} 条待补充发音"
                                        },
                                        enabled = selectedRows.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("pending_copy_selected"),
                                    ) {
                                        Text(
                                            text = if (allSelected) "复制全部" else "复制所选",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Button(
                                        onClick = { beginExportCsv() },
                                        enabled = selectedRows.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("pending_export_csv"),
                                    ) {
                                        Text(
                                            text = "导出 CSV",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                                exportStatus?.let { message ->
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .padding(top = 4.dp)
                                            .testTag("pending_export_status"),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) {
                        Text(
                            text = "与搜索页的「发音存疑」筛选同步；存疑标记、读音备注与待补充请求互不影响。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        if (flaggedVisible.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "暂时没有存疑词条",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("issues_empty_state"),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(vertical = 4.dp),
                            ) {
                                items(items = flaggedVisible, key = { it.ownerKey }) { entry ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        tonalElevation = 1.dp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Text(
                                                text = entry.displayForm,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                            )
                                            val langLabel = SupportedLanguage.fromTag(entry.language)
                                                ?.displayName ?: entry.language
                                            Text(
                                                text = listOfNotNull(langLabel, entry.reading?.takeIf { r -> r.isNotBlank() })
                                                    .joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Text(
                                                text = entry.readingNote ?: "尚未填写备注",
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
            }
        }
    }
    if (targetChooserOpen && bindRequest != null && pickedAudio != null) {
        val request = bindRequest!!
        val audio = pickedAudio!!
        PendingBindingTargetChooser(
            request = request,
            audio = audio,
            targets = PendingBindingPolicy.targetsFor(request.language, targetLexemes),
            previewing = previewingBindAudio,
            binding = bindingInProgress,
            error = bindError,
            onPreview = {
                if (previewingBindAudio) {
                    stopBindPreview()
                } else {
                    stopBindPreview()
                    bindPreviewer.preview(
                        uriString = audio.uriString,
                        onSpeaking = { previewingBindAudio = true },
                        onFinished = { previewingBindAudio = false },
                        onFailed = { reason ->
                            previewingBindAudio = false
                            bindError = reason
                        },
                    )
                }
            },
            onRepick = {
                val injected = currentPickAudioResults
                if (injected != null) handlePickedBindAudio(injected()) else bindAudioPicker.launch(Unit)
            },
            onCancel = { closeBindingFlow() },
            onCreateNew = {
                stopBindPreview()
                targetChooserOpen = false
                createTargetOpen = true
            },
            onSelect = { target -> bindToTarget(target) },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(10f),
        )
    }
    if (createTargetOpen && bindRequest != null && pickedAudio != null && pendingCreateAdapter != null) {
        val request = bindRequest!!
        NewLexemeDialog(
            initialLanguage = request.language,
            prefill = NewLexemePrefill(
                language = request.language,
                headword = request.selectedText,
            ),
            prefillPersonalAudio = pickedAudio,
            repository = pendingCreateAdapter,
            onCancel = { closeBindingFlow() },
            onCreated = {
                bindStatus = "已创建新词条并绑定 · ${request.selectedText}"
                closeBindingFlow(keepStatus = true)
                onBound()
            },
            resolveUriDisplayName = displayNameResolver,
            pickPersonalAudioResults = currentPickAudioResults,
            audioPreviewer = bindPreviewer,
            playback = playback,
        )
    }
    }
}

@Composable
private fun PendingBindingTargetChooser(
    request: PendingPronunciationRow,
    audio: NewLexemePersonalAudio,
    targets: List<PendingBindingTarget>,
    previewing: Boolean,
    binding: Boolean,
    error: String?,
    onPreview: () -> Unit,
    onRepick: () -> Unit,
    onCancel: () -> Unit,
    onCreateNew: () -> Unit,
    onSelect: (PendingBindingTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.systemBarsPadding(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("pending_bind_chooser"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onCancel,
                    enabled = !binding,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pending_bind_cancel")
                        .semantics { contentDescription = "取消绑定" },
                ) { Text("← 取消") }
                Text(
                    text = "绑定个人发音",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .testTag("pending_bind_title")
                        .semantics { heading() },
                )
            }
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    text = "待补 · ${request.selectedText}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("pending_bind_request_text"),
                )
                Text(
                    text = "已选 · ${audio.displayName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pending_bind_file_name"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = onPreview,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("pending_bind_preview"),
                    ) { Text(if (previewing) "停止试听" else "试听") }
                    TextButton(
                        onClick = onRepick,
                        enabled = !binding,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("pending_bind_repick"),
                    ) { Text("重新选择") }
                }
                error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .testTag("pending_bind_error"),
                    )
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("pending_bind_targets"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            ) {
                item {
                    OutlinedButton(
                        onClick = onCreateNew,
                        enabled = !binding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(vertical = 4.dp)
                            .testTag("pending_bind_create_new"),
                    ) { Text("创建新词条并绑定样例") }
                }
                items(items = targets, key = { it.lexemeId }) { target ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        tonalElevation = 1.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clickable(enabled = !binding) { onSelect(target) }
                            .testTag("pending_bind_target_${target.lexemeId}"),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = target.displayForm,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("pending_bind_target_text_${target.lexemeId}"),
                                )
                                Text(
                                    text = target.secondaryLabel.ifBlank { "暂无读音或释义" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("pending_bind_target_meta_${target.lexemeId}"),
                                )
                            }
                            Text(
                                text = if (binding) "绑定中…" else "选择",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TasksTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(9.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = modifier
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .testTag(tag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .heightIn(min = 40.dp)
                .padding(horizontal = 6.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PendingRequestCard(
    item: PendingPronunciationRow,
    selected: Boolean,
    onToggle: () -> Unit,
    onBind: () -> Unit,
    bindEnabled: Boolean,
) {
    val langLabel = SupportedLanguage.fromTag(item.language)?.displayName ?: item.language
    val missingSource = item.trackExternalUuid != null && item.trackTitle == null
    val sourceLabel = when {
        item.trackExternalUuid != null && item.trackTitle != null -> item.trackTitle
        missingSource -> "原歌曲已删除"
        else -> "无关联歌曲"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        tonalElevation = 1.dp,
        color = if (selected) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("pending_card_${item.requestUuid}"),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.testTag("pending_item_checkbox_${item.requestUuid}"),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Text(
                    text = item.selectedText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("pending_item_text_${item.requestUuid}"),
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "$langLabel · $sourceLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (missingSource) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.testTag("pending_item_source_${item.requestUuid}"),
                )
                if (!item.contextText.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "原句：${item.contextText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("pending_item_context_${item.requestUuid}"),
                    )
                }
            }
            TextButton(
                onClick = onBind,
                enabled = bindEnabled,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("pending_bind_${item.requestUuid}")
                    .semantics { contentDescription = "绑定文件 ${item.selectedText}" },
            ) {
                Text(
                    text = "绑定文件",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
