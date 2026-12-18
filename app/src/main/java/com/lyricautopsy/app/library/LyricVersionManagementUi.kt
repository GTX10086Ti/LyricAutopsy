package com.lyricautopsy.app.library

import androidx.activity.result.ActivityResultRegistry

import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.ui.PrimaryStudyButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

private const val LYRIC_VERSION_SAVE_FAILED_PREFIX = "保存失败："

/**
 * Ticket 18/19/20 · S4.02–04, S4.07, S4.09–10 · Stories 27–30, 31–35, 43–44, 46, 52
 * · Database §§2, 4–6.
 *
 * 歌词管理: only this Song's versions, newest first with the UUID tie-breaker,
 * each identified by A's check/outline/当前 marker and a separate row overflow
 * target. Tapping an inactive row switches the active version through the
 * guarded transaction while the reader keeps the same whole-song playback
 * position [LyricVersionSwitchOutcome]; the notice matches S4.09 and the hint
 * under the list states that practice stops. Ticket 20 adds the A footer
 * 导入歌词 entry, which opens the lyrics-only flow with the displayed active
 * version captured as the expected selection; exact matches are offered for
 * reuse and new versions are saved with 保存并启用. Reparse and guarded
 * deletion is confirmed and guarded by the captured active selection. The
 * current and sole version expose delete protection in their row menu
 * (disabled 删除版本 with the reason).
 */
@Composable
fun LyricVersionManagementScreen(
    source: LyricVersionManagementSource,
    trackId: Long,
    trackTitle: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** Ticket 20: same LRC reader used by the guided import; null disables add. */
    lrcImportInteractor: LrcImportInteractor? = null,
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    lyricImportPreferencesStore: LyricImportPreferencesStore? = null,
    pickerRouteResolver: PickerRouteResolver? = null,
    lrcRegistryProvider: (() -> ActivityResultRegistry?)? = null,
    /** Ticket 20: called only after a committed add or reuse activation. */
    onVersionActivated: (Long, String) -> Unit = { _, _ -> },
) {
    val versionsFlow = remember(source, trackId) {
        if (trackId > 0L) source.observeVersions(trackId) else flowOf(emptyList())
    }
    val versionsState by versionsFlow.collectAsState(initial = null)
    val versions = versionsState
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    // Ticket 20: non-null while the lyrics-only add flow is open; holds the
    // expected active selection captured when the learner tapped 导入歌词.
    var addExpectedActiveVersionUuid by rememberSaveable(trackId) {
        mutableStateOf<String?>(null)
    }
    var reparseTargetUuid by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var reparseInput by remember(trackId) { mutableStateOf<ReparseLyricSource?>(null) }
    var reparseLoadedUuid by remember(trackId) { mutableStateOf<String?>(null) }
    var reparseExpectedSelection by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var reparseLoading by remember(trackId) { mutableStateOf(false) }

    // Dialog state survives rotation: target UUID and the edited draft name.
    var renameTargetUuid by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var renameDraftName by rememberSaveable(trackId) { mutableStateOf("") }
    var renameError by remember(trackId) { mutableStateOf<String?>(null) }
    var renameSaving by remember(trackId) { mutableStateOf(false) }
    var deleteTargetUuid by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var deleteExpectedActiveUuid by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var deleteError by remember(trackId) { mutableStateOf<String?>(null) }
    var deleteSaving by remember(trackId) { mutableStateOf(false) }
    // Ticket 19: the switch in flight, its S4.09 notice and any rejection or
    // storage failure. Success also arrives through the observed list (the
    // 当前 marker moves); these states only explain what happened.
    var switchingVersionUuid by remember(trackId) { mutableStateOf<String?>(null) }
    var switchNotice by rememberSaveable(trackId) { mutableStateOf<String?>(null) }
    var switchError by remember(trackId) { mutableStateOf<String?>(null) }
    // After dismissal, focus returns to the row's overflow target.
    var restoreFocusUuid by remember(trackId) { mutableStateOf<String?>(null) }
    val focusRequesters = remember(trackId) { mutableMapOf<String, FocusRequester>() }
    val overflowFocusStates = remember(trackId) { mutableStateMapOf<String, Boolean>() }
    val pendingRestoreFocus = rememberUpdatedState(restoreFocusUuid)

    // The management screen owns system Back while no dialog and no add flow
    // is open; the dialog window and the lyrics-only flow handle their own.
    BackHandler(enabled = addExpectedActiveVersionUuid == null, onBack = onBack)

    LaunchedEffect(reparseTargetUuid, source, trackId) {
        val target = reparseTargetUuid ?: return@LaunchedEffect
        reparseLoading = true
        try {
            reparseInput = source.reparseSource(trackId, target)
                ?: error("Selected lyric version is no longer available")
            // A null source row is the legacy/missing-source case and opens
            // the shared flow at the LRC picker. Database read errors instead
            // keep the saved Song untouched and return to management.
            reparseLoadedUuid = target
            reparseLoading = false
        } catch (failure: Exception) {
            reparseLoading = false
            reparseTargetUuid = null
            reparseExpectedSelection = null
            reparseInput = null
            reparseLoadedUuid = null
            switchError = "无法读取已保存的歌词，请重新打开后重试"
        }
    }

    LaunchedEffect(versions, renameTargetUuid) {
        val list = versions
        val target = renameTargetUuid
        if (list != null && target != null && list.none { it.versionUuid == target }) {
            renameTargetUuid = null
            renameError = null
            renameSaving = false
        }
    }

    LaunchedEffect(restoreFocusUuid, versions) {
        val uuid = restoreFocusUuid ?: return@LaunchedEffect
        val list = versions ?: return@LaunchedEffect
        if (list.none { it.versionUuid == uuid }) {
            restoreFocusUuid = null
            return@LaunchedEffect
        }
        // The dialog window releases its own focus after disposal; retry over
        // frames until the row's overflow target reports focused, so keyboard
        // and screen-reader focus return to the control that opened the menu.
        repeat(30) {
            withFrameNanos { }
            if (overflowFocusStates[uuid] != true) {
                runCatching { focusRequesters[uuid]?.requestFocus() }
            }
            if (overflowFocusStates[uuid] == true) {
                restoreFocusUuid = null
                return@LaunchedEffect
            }
        }
        restoreFocusUuid = null
    }

    // A modal dialog can take window focus while closing; once the window is
    // focused again, hand focus back if the frame retry above has not won yet.
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus) {
                pendingRestoreFocus.value?.let { uuid ->
                    runCatching { focusRequesters[uuid]?.requestFocus() }
                }
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

    fun openRenameDialog(version: LyricVersionSummary) {
        renameTargetUuid = version.versionUuid
        renameDraftName = version.displayName
        renameError = null
    }

    fun closeRenameDialog(restoreFocus: Boolean) {
        val target = renameTargetUuid
        renameTargetUuid = null
        renameError = null
        renameSaving = false
        if (restoreFocus && target != null) restoreFocusUuid = target
    }

    fun submitSwitch(version: LyricVersionSummary) {
        // The active row is already selected; re-selecting it writes nothing.
        if (version.isActive || switchingVersionUuid != null) return
        val expected = versions?.firstOrNull { it.isActive }?.versionUuid
        if (expected == null) {
            switchNotice = null
            switchError = LYRIC_VERSION_SWITCH_STALE_ERROR
            return
        }
        switchingVersionUuid = version.versionUuid
        switchNotice = null
        switchError = null
        scope.launch {
            val outcome = try {
                source.switchVersion(trackId, expected, version.versionUuid)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LyricVersionSwitchOutcome.Rejected(
                    LYRIC_VERSION_SWITCH_FAILED_PREFIX + (error.message ?: "本机数据不可用"),
                )
            }
            switchingVersionUuid = null
            when (outcome) {
                is LyricVersionSwitchOutcome.Switched -> {
                    switchError = null
                    switchNotice = lyricVersionSwitchedNotice(outcome.displayName)
                }
                is LyricVersionSwitchOutcome.Unchanged -> {
                    switchError = null
                    switchNotice = lyricVersionSwitchedNotice(outcome.displayName)
                }
                is LyricVersionSwitchOutcome.Rejected -> {
                    switchNotice = null
                    switchError = outcome.message
                }
            }
        }
    }

    fun submitRename() {
        val target = renameTargetUuid ?: return
        if (renameSaving) return
        if (normalizeLyricVersionName(renameDraftName) == null) {
            renameError = LYRIC_VERSION_BLANK_NAME_ERROR
            return
        }
        renameSaving = true
        renameError = null
        scope.launch {
            val outcome = try {
                source.renameVersion(trackId, target, renameDraftName)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                LyricVersionRenameOutcome.Rejected(
                    LYRIC_VERSION_SAVE_FAILED_PREFIX + (error.message ?: "本机数据不可用"),
                )
            }
            renameSaving = false
            when (outcome) {
                is LyricVersionRenameOutcome.Renamed -> closeRenameDialog(restoreFocus = true)
                is LyricVersionRenameOutcome.Rejected -> renameError = outcome.message
            }
        }
    }

    fun submitDelete() {
        val target = deleteTargetUuid ?: return
        val expected = deleteExpectedActiveUuid ?: return
        if (deleteSaving) return
        deleteSaving = true
        deleteError = null
        scope.launch {
            val outcome = try { source.deleteVersion(trackId, expected, target) }
            catch (cancellation: CancellationException) { throw cancellation }
            catch (error: Exception) {
                LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_FAILED_PREFIX + (error.message ?: "本机数据不可用"))
            }
            deleteSaving = false
            when (outcome) {
                LyricVersionDeleteOutcome.Deleted -> { deleteTargetUuid = null; restoreFocusUuid = null }
                is LyricVersionDeleteOutcome.Rejected -> deleteError = outcome.message
            }
        }
    }

    val addExpectedActive = addExpectedActiveVersionUuid
    val reparseExpectedActive = reparseExpectedSelection
    if (reparseTargetUuid != null && reparseLoadedUuid == reparseTargetUuid &&
        !reparseLoading && lrcImportInteractor != null
    ) {
        val expected = reparseExpectedActive
        if (expected != null) {
            AddLyricsFlowView(
                source = source, trackId = trackId, trackTitle = trackTitle,
                expectedActiveVersionUuid = expected, initialReparse = reparseInput,
                reparseMode = true,
                lrcImportInteractor = lrcImportInteractor,
                lyricImportPreferencesStore = lyricImportPreferencesStore,
                importRoutePreferencesStore = importRoutePreferencesStore,
                pickerRouteResolver = pickerRouteResolver,
                lrcRegistryProvider = lrcRegistryProvider,
                onVersionActivated = onVersionActivated,
                onClose = { notice ->
                    reparseTargetUuid = null
                    reparseInput = null
                    reparseExpectedSelection = null
                    reparseLoadedUuid = null
                    if (notice != null) { switchError = null; switchNotice = notice }
                },
                modifier = Modifier.fillMaxSize(),
            )
            return
        }
    }
    if (addExpectedActive != null && lrcImportInteractor != null) {
        AddLyricsFlowView(
            source = source,
            trackId = trackId,
            trackTitle = trackTitle,
            expectedActiveVersionUuid = addExpectedActive,
            lrcImportInteractor = lrcImportInteractor,
            lyricImportPreferencesStore = lyricImportPreferencesStore,
            importRoutePreferencesStore = importRoutePreferencesStore,
            pickerRouteResolver = pickerRouteResolver,
            lrcRegistryProvider = lrcRegistryProvider,
            onVersionActivated = onVersionActivated,
            onClose = { notice ->
                addExpectedActiveVersionUuid = null
                if (notice != null) {
                    switchError = null
                    switchNotice = notice
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("lyric_management_screen"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("lyric_management_back"),
            ) {
                Text("返回")
            }
            Text(
                text = "歌词管理",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .testTag("lyric_management_title")
                    .semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("lyric_management_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = SongDisplayName.title(trackTitle),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lyric_management_song_title")
                    .semantics { heading() },
            )
            switchNotice?.let { notice ->
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyric_version_switch_notice")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            switchError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lyric_version_switch_error")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            when {
                versions == null -> {
                    Text(
                        text = "正在读取歌词版本…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lyric_management_loading"),
                    )
                }
                versions.isEmpty() -> {
                    Text(
                        text = "0 个版本",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lyric_management_version_count"),
                    )
                    Text(
                        text = "暂无歌词版本。",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("lyric_management_empty"),
                    )
                }
                else -> {
                    Text(
                        text = "${versions.size} 个版本",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lyric_management_version_count"),
                    )
                    versions.forEach { version ->
                        val requester = focusRequesters.getOrPut(version.versionUuid) { FocusRequester() }
                        LyricVersionRow(
                            version = version,
                            versionCount = versions.size,
                            switchEnabled = switchingVersionUuid == null,
                            onSelect = { submitSwitch(version) },
                            overflowFocusRequester = requester,
                            onOverflowFocusChanged = { focused ->
                                overflowFocusStates[version.versionUuid] = focused
                            },
                            onRename = { openRenameDialog(version) },
                            onReparse = {
                                val activeUuid = versions.firstOrNull { it.isActive }?.versionUuid
                                    ?: return@LyricVersionRow
                                reparseInput = null
                                reparseLoadedUuid = null
                                reparseExpectedSelection = activeUuid
                                reparseTargetUuid = version.versionUuid
                                reparseLoading = true
                            },
                            reparseEnabled = !reparseLoading,
                            onDelete = {
                                deleteTargetUuid = version.versionUuid
                                deleteExpectedActiveUuid = versions.firstOrNull { it.isActive }?.versionUuid
                                deleteError = null
                            },
                        )
                    }
                    Text(
                        text = LYRIC_VERSION_SWITCH_HINT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lyric_version_switch_hint"),
                    )
                }
            }
        }
        // Ticket 20 · S4.07/S4.10: fixed footer entry for adding lyrics to
        // this existing Song without selecting audio again. Disabled until the
        // list and displayed active selection are available.
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val canAdd = versions != null && versions.isNotEmpty() &&
                lrcImportInteractor != null && switchingVersionUuid == null
            PrimaryStudyButton(
                onClick = {
                    val expected = versions?.firstOrNull { it.isActive }?.versionUuid
                    if (expected != null) {
                        switchError = null
                        addExpectedActiveVersionUuid = expected
                    }
                },
                enabled = canAdd,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("add_lyrics_version"),
            ) {
                Text("导入歌词")
            }
        }
    }

    val renameTarget = versions?.firstOrNull { it.versionUuid == renameTargetUuid }
    if (renameTarget != null) {
        LyricVersionRenameDialog(
            name = renameDraftName,
            onNameChange = { value ->
                renameDraftName = value
                if (renameError != null) renameError = null
            },
            error = renameError,
            saving = renameSaving,
            onDismiss = { if (!renameSaving) closeRenameDialog(restoreFocus = true) },
            onConfirm = { submitRename() },
        )
    }
    val deleteTarget = versions?.firstOrNull { it.versionUuid == deleteTargetUuid }
    if (deleteTarget != null) {
        Dialog(onDismissRequest = { if (!deleteSaving) { deleteTargetUuid = null; deleteError = null; restoreFocusUuid = deleteTarget.versionUuid } }) {
            Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.testTag("lyric_version_delete_dialog")) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("删除版本", style = MaterialTheme.typography.titleLarge)
                    Text("删除「${deleteTarget.displayName}」的歌词和标注？保存的练习片段会保留。")
                    deleteError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !deleteSaving, onClick = { deleteTargetUuid = null; deleteError = null; restoreFocusUuid = deleteTarget.versionUuid }) { Text("取消") }
                        TextButton(enabled = !deleteSaving, onClick = { submitDelete() }, modifier = Modifier.testTag("lyric_version_delete_confirm")) { Text("删除") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricVersionRow(
    version: LyricVersionSummary,
    versionCount: Int,
    switchEnabled: Boolean,
    onSelect: () -> Unit,
    overflowFocusRequester: FocusRequester,
    onOverflowFocusChanged: (Boolean) -> Unit,
    onRename: () -> Unit,
    onReparse: () -> Unit,
    reparseEnabled: Boolean,
    onDelete: () -> Unit,
) {
    val active = version.isActive
    val colors = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }
    val deleteProtection = lyricVersionDeleteProtectionMessage(version, versionCount)
    // Tapping the row body switches; the separate ⋮ target still opens the
    // row menu. The active row stays selected and exposes no switch action.
    val canSelect = switchEnabled && !active

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lyric_version_row_${version.versionUuid}")
            .semantics {
                selected = active
                if (canSelect) {
                    role = Role.RadioButton
                    onClick(label = "切换到 ${version.displayName}") {
                        onSelect()
                        true
                    }
                }
            }
            .then(
                if (canSelect) {
                    Modifier.pointerInput(version.versionUuid, canSelect) {
                        detectTapGestures { onSelect() }
                    }
                } else {
                    Modifier
                },
            ),
        border = BorderStroke(
            width = if (active) 2.dp else 1.dp,
            color = if (active) colors.primary else colors.outlineVariant,
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (active) colors.surfaceContainerHigh else colors.surfaceVariant,
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // A's leading mark: a check on the outlined current row, a radio
            // outline elsewhere. Decorative for accessibility; the active row
            // also carries the visible 当前 badge and selected semantics.
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .testTag("lyric_version_mark_${version.versionUuid}"),
            ) {
                Text(
                    text = if (active) "✓" else "○",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (active) colors.primary else colors.onSurfaceVariant,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = version.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .testTag("lyric_version_name_${version.versionUuid}"),
                    )
                    if (active) {
                        Text(
                            text = "当前",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.primary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("lyric_version_current_${version.versionUuid}"),
                        )
                    }
                }
                Text(
                    text = lyricVersionMetaLabel(version),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("lyric_version_meta_${version.versionUuid}"),
                )
                Text(
                    text = lyricVersionImportDateLabel(version.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag("lyric_version_date_${version.versionUuid}"),
                )
            }
            // Separate per-row overflow target (>= 48 dp), labeled with the
            // version name for screen readers.
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier
                        .size(48.dp)
                        .focusRequester(overflowFocusRequester)
                        .onFocusChanged { state -> onOverflowFocusChanged(state.isFocused) }
                        .focusable()
                        .testTag("lyric_version_overflow_${version.versionUuid}")
                        .semantics { contentDescription = "${version.displayName} 的更多操作" },
                ) {
                    Text("⋮", style = MaterialTheme.typography.titleLarge)
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                        modifier = Modifier.testTag("lyric_version_menu_rename_${version.versionUuid}"),
                    )
                    DropdownMenuItem(
                        text = { Text("重新解析") },
                        onClick = { menuExpanded = false; onReparse() },
                        enabled = reparseEnabled,
                        modifier = Modifier.testTag("lyric_version_menu_reparse_${version.versionUuid}"),
                    )
                    if (deleteProtection != null) {
                        DropdownMenuItem(
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("删除版本")
                                    Text(
                                        text = deleteProtection,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            },
                            onClick = {},
                            enabled = false,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("lyric_version_menu_delete_protected_${version.versionUuid}"),
                        )
                    } else {
                        DropdownMenuItem(text = { Text("删除版本") }, onClick = onDelete,
                            modifier = Modifier.testTag("lyric_version_menu_delete_${version.versionUuid}"))
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricVersionRenameDialog(
    name: String,
    onNameChange: (String) -> Unit,
    error: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val inputFocusRequester = remember { FocusRequester() }
    val blank = name.trim().isEmpty()
    LaunchedEffect(Unit) {
        runCatching { inputFocusRequester.requestFocus() }
    }
    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            // Keep the dialog clear of the system keyboard on short screens
            // and when the font scale is enlarged.
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .testTag("lyric_version_rename_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "重命名歌词版本",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = onNameChange,
                    singleLine = true,
                    enabled = !saving,
                    label = { Text("歌词版本名称") },
                    supportingText = if (blank) {
                        { Text(LYRIC_VERSION_BLANK_NAME_ERROR) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = { if (!saving && !blank) onConfirm() },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .testTag("lyric_version_rename_input"),
                )
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("lyric_version_rename_error")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        enabled = !saving,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("lyric_version_rename_cancel"),
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = onConfirm,
                        enabled = !saving && !blank,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("lyric_version_rename_confirm"),
                    ) {
                        Text("保存")
                    }
                }
            }
        }
    }
}
