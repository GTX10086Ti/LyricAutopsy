package com.lyricautopsy.app.pronunciation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.data.InstalledPronunciationPackRow
import com.lyricautopsy.app.data.PronunciationResourceDao
import com.lyricautopsy.app.ui.StudyChoiceChip
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Ticket 11 · 发音库 (Storyboard A 10).
 *
 * Shows optional dictionary, audio and combined resources per language, the
 * real local installed counts and a local import route. The app never downloads
 * or fetches anything; a verified destination opens an external browser only on
 * an explicit tap.
 *
 * Ticket 16 adds management: per-language priority, disabling and re-enabling,
 * and a removal preview that names the whole imported dictionary and each
 * selected pack before anything is deleted.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PronunciationLibraryScreen(
    onBack: () -> Unit,
    onLocalImport: (PronunciationLanguage) -> Unit,
    modifier: Modifier = Modifier,
    resourceDao: PronunciationResourceDao? = null,
    catalog: PronunciationResourceCatalog = PronunciationResourceCatalog.default(),
    linkLauncher: ExternalLinkLauncher? = null,
    onImportPack: (PronunciationLanguage) -> Unit = {},
    focusLanguage: PronunciationLanguage? = null,
    management: PronunciationPackManagement? = null,
    onPackAvailabilityChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val launcher = linkLauncher ?: remember(context) {
        AndroidExternalLinkLauncher(context.applicationContext)
    }
    val links = remember(launcher) { PronunciationResourceLinks(launcher) }
    var state by rememberSaveable(stateSaver = PronunciationLibraryStateSaver) {
        mutableStateOf(PronunciationLibraryState())
    }
    var downloadsOpen by rememberSaveable { mutableStateOf(false) }

    val japaneseInstalled by remember(resourceDao) {
        resourceDao.installedSummaryFlow(PronunciationLanguage.JAPANESE)
    }.collectAsState(initial = InstalledResourceSummary())
    val englishInstalled by remember(resourceDao) {
        resourceDao.installedSummaryFlow(PronunciationLanguage.ENGLISH)
    }.collectAsState(initial = InstalledResourceSummary())
    val japanesePacks by remember(resourceDao) {
        resourceDao.installedPacksFlow(PronunciationLanguage.JAPANESE)
    }.collectAsState(initial = emptyList())
    val englishPacks by remember(resourceDao) {
        resourceDao.installedPacksFlow(PronunciationLanguage.ENGLISH)
    }.collectAsState(initial = emptyList())
    val installedPacks = if (state.selectedLanguage == PronunciationLanguage.JAPANESE) {
        japanesePacks
    } else {
        englishPacks
    }
    val selectedTag = state.selectedLanguage.tag
    val scope = rememberCoroutineScope()
    var managementMessage by remember { mutableStateOf<String?>(null) }
    /** Non-null while the removal sheet is open; the value is the preselected packs. */
    var removalRequest by remember { mutableStateOf<Set<String>?>(null) }
    var removalInventory by remember { mutableStateOf<PackRemovalInventory?>(null) }
    var removalDictionary by remember { mutableStateOf(false) }
    var removalPackUuids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var removalError by remember { mutableStateOf<String?>(null) }
    var removalSaving by remember { mutableStateOf(false) }
    val removalPlan = removalInventory?.let { inventory ->
        planPackRemoval(inventory, dictionary = removalDictionary, packUuids = removalPackUuids)
    }

    LaunchedEffect(removalRequest, selectedTag, management) {
        val preset = removalRequest ?: return@LaunchedEffect
        val active = management ?: return@LaunchedEffect
        val loaded = active.removalInventory(selectedTag)
        removalInventory = loaded
        removalDictionary = false
        removalPackUuids = preset.filterTo(mutableSetOf()) { uuid ->
            loaded.packs.any { it.packUuid == uuid }
        }
        removalError = null
    }

    fun movePack(packUuid: String, delta: Int) {
        val active = management ?: return
        val order = installedPacks.map { it.packUuid }.toMutableList()
        val from = order.indexOf(packUuid)
        if (from < 0) return
        val to = from + delta
        if (to !in order.indices) return
        order.removeAt(from)
        order.add(to, packUuid)
        scope.launch {
            when (val outcome = active.reorderPacks(selectedTag, order)) {
                is PackManagementOutcome.Failed -> managementMessage = outcome.reason
                PackManagementOutcome.Updated -> managementMessage = null
            }
        }
    }

    fun togglePack(packUuid: String, enabled: Boolean) {
        val active = management ?: return
        scope.launch {
            when (val outcome = active.setPackEnabled(packUuid, enabled)) {
                is PackManagementOutcome.Failed -> managementMessage = outcome.reason
                PackManagementOutcome.Updated -> {
                    managementMessage = null
                    onPackAvailabilityChanged()
                }
            }
        }
    }

    fun confirmRemoval() {
        val active = management ?: return
        val plan = removalPlan ?: return
        if (removalSaving || plan.blocker != null) return
        removalSaving = true
        removalError = null
        scope.launch {
            when (val outcome = active.removeSelection(plan)) {
                is PackRemovalOutcome.Removed -> {
                    removalSaving = false
                    removalRequest = null
                    removalInventory = null
                    managementMessage = outcome.summary.message
                }
                is PackRemovalOutcome.Stale -> {
                    removalSaving = false
                    removalError = outcome.reason
                }
                is PackRemovalOutcome.Failed -> {
                    removalSaving = false
                    removalError = outcome.reason
                }
            }
        }
    }

    LaunchedEffect(japaneseInstalled) {
        state = state.withInstalled(PronunciationLanguage.JAPANESE, japaneseInstalled)
    }
    LaunchedEffect(englishInstalled) {
        state = state.withInstalled(PronunciationLanguage.ENGLISH, englishInstalled)
    }
    LaunchedEffect(focusLanguage) {
        if (focusLanguage != null) {
            state = state.selectLanguage(focusLanguage)
        }
    }

    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("pronunciation_library_screen"),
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
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pronunciation_library_back")
                            .semantics { contentDescription = "返回" },
                    ) {
                        Text(
                            text = "←",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    Text(
                        text = "发音库",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                            .testTag("pronunciation_library_title")
                            .semantics { heading() },
                    )
                    TextButton(
                        onClick = { onLocalImport(state.selectedLanguage) },
                        modifier = Modifier.testTag("pronunciation_library_import"),
                    ) { Text("导入资源") }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .testTag("pronunciation_library_scroll"),
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pronunciation_library_offline_card"),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        shape = RoundedCornerShape(17.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(15.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "离线资源",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "内置核心语言包（日语、英语）始终可用；可选资源不会自动下载或联网。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SectionEyeline(
                        title = "已安装内容",
                        tag = "本地数据",
                        titleTag = "installed_resources_title",
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StudyChoiceChip(
                            label = PronunciationLanguage.JAPANESE.displayName,
                            selected = state.selectedLanguage == PronunciationLanguage.JAPANESE,
                            onClick = {
                                managementMessage = null
                                state = state.selectLanguage(PronunciationLanguage.JAPANESE)
                            },
                            modifier = Modifier.testTag("pronunciation_language_ja"),
                        )
                        StudyChoiceChip(
                            label = PronunciationLanguage.ENGLISH.displayName,
                            selected = state.selectedLanguage == PronunciationLanguage.ENGLISH,
                            onClick = {
                                managementMessage = null
                                state = state.selectLanguage(PronunciationLanguage.ENGLISH)
                            },
                            modifier = Modifier.testTag("pronunciation_language_en"),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    val installed = state.installed
                    if (installed.isEmpty) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("installed_resources_empty")
                                .semantics(mergeDescendants = true) {},
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                            shape = RoundedCornerShape(17.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(15.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = "尚未安装${state.selectedLanguage.displayName}资源",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "可继续使用内置词库，或导入本地词典；安装后无需联网。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 9.dp, horizontal = 2.dp)
                                .testTag("installed_resources_summary")
                                .semantics(mergeDescendants = true) {},
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = state.selectedLanguage.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = installed.summaryLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    managementMessage?.let { message ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .testTag("installed_resources_notice")
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = message,
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (installedPacks.isNotEmpty()) {
                        SectionEyeline(
                            title = "已安装发音包",
                            titleTag = "installed_packs_title",
                            tag = "本地",
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("installed_packs_list"),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            installedPacks.forEachIndexed { index, pack ->
                                InstalledPackRow(
                                    pack = pack,
                                    position = index + 1,
                                    canMoveUp = index > 0,
                                    canMoveDown = index < installedPacks.lastIndex,
                                    managementAvailable = management != null,
                                    onMoveUp = { movePack(pack.packUuid, -1) },
                                    onMoveDown = { movePack(pack.packUuid, 1) },
                                    onToggle = { togglePack(pack.packUuid, !pack.enabled) },
                                    onRemove = { removalRequest = setOf(pack.packUuid) },
                                )
                            }
                        }
                    }
                    if (management != null &&
                        (installedPacks.isNotEmpty() || installed.dictionaryEntries > 0)
                    ) {
                        SectionEyeline(
                            title = "管理已安装内容",
                            titleTag = "installed_management_title",
                        )
                        ResourceRow(
                            leading = "−",
                            title = "移除已安装资源",
                            subtitle = "按范围预览计数与预计节省空间；内置词典与学习记录保留",
                            onClick = { removalRequest = emptySet() },
                            modifier = Modifier.testTag("installed_resources_remove"),
                        )
                    }
                    SectionEyeline(
                        title = "可选资源",
                        titleTag = "optional_resources_title",
                    )
                    ResourceRow(
                        leading = "⇧",
                        title = "导入资源包",
                        subtitle = "标准 ZIP 格式 1 · 日语 / 英语发音包，离线安装",
                        onClick = { onImportPack(state.selectedLanguage) },
                        modifier = Modifier.testTag("pronunciation_import_pack"),
                    )
                    ResourceRow(
                        leading = "⇩",
                        title = "导入本地资源",
                        subtitle = "导入本地 CSV / TSV 词典（V1.3）",
                        onClick = { onLocalImport(state.selectedLanguage) },
                        modifier = Modifier.testTag("pronunciation_import_local"),
                    )
                    ResourceRow(
                        leading = "↗",
                        title = "查看独立下载",
                        subtitle = "日语 8,000 词 · 英语 5,000 词",
                        onClick = {
                            state = state.copy(notice = null)
                            downloadsOpen = true
                        },
                        modifier = Modifier.testTag("pronunciation_open_downloads"),
                    )
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }

    if (removalRequest != null && management != null) {
        PackRemovalSheet(
            plan = removalPlan,
            saving = removalSaving,
            error = removalError,
            dictionaryChecked = removalDictionary,
            onToggleDictionary = { removalDictionary = !removalDictionary },
            onTogglePack = { packUuid ->
                removalPackUuids = if (packUuid in removalPackUuids) {
                    removalPackUuids - packUuid
                } else {
                    removalPackUuids + packUuid
                }
            },
            onConfirm = { confirmRemoval() },
            onCancel = {
                if (!removalSaving) {
                    removalRequest = null
                    removalInventory = null
                    removalError = null
                }
            },
        )
    }

    if (downloadsOpen) {
        ModalBottomSheet(
            onDismissRequest = { downloadsOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            modifier = Modifier.testTag("pronunciation_downloads_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "可选下载",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .testTag("downloads_sheet_title")
                            .semantics { heading() },
                    )
                    TextButton(
                        onClick = { downloadsOpen = false },
                        modifier = Modifier.testTag("downloads_sheet_close"),
                    ) { Text("关闭") }
                }
                Text(
                    text = "正式资源单独发布。应用不会自动下载文件；选择后由外部浏览器打开。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("downloads_sheet_subtitle"),
                )
                state.notice?.let { message ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("downloads_sheet_notice")
                            .semantics(mergeDescendants = true) {
                                liveRegion = LiveRegionMode.Polite
                            },
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(
                            text = message,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                PronunciationLanguage.entries.forEach { language ->
                    ResourceLanguageCard(
                        language = language,
                        resources = catalog.resourcesFor(language),
                        onAction = { resource ->
                            state = state.withLinkOutcome(links.open(resource))
                        },
                        modifier = Modifier.testTag("downloads_card_${language.tag}"),
                    )
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
    }
}

private val PronunciationLibraryStateSaver = listSaver<PronunciationLibraryState, Any?>(
    save = { listOf(it.selectedLanguage.name, it.notice) },
    restore = { saved ->
        PronunciationLibraryState(
            selectedLanguage = PronunciationLanguage.valueOf(saved[0] as String),
            notice = saved[1] as String?,
        )
    },
)

private fun PronunciationResourceDao?.installedSummaryFlow(
    language: PronunciationLanguage,
): Flow<InstalledResourceSummary> {
    val dao = this ?: return flowOf(InstalledResourceSummary())
    return dao.observeInstalledCounts(language.tag).map { counts ->
        InstalledResourceSummary(
            dictionaryEntries = counts.dictionaryEntries,
            pronunciationPacks = counts.pronunciationPacks,
            pronunciationRecordings = counts.pronunciationRecordings,
        )
    }
}

private fun PronunciationResourceDao?.installedPacksFlow(
    language: PronunciationLanguage,
): Flow<List<InstalledPronunciationPackRow>> {
    val dao = this ?: return flowOf(emptyList())
    return dao.observeInstalledPacks(language.tag)
}

@Composable
private fun InstalledPackRow(
    pack: InstalledPronunciationPackRow,
    position: Int,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    managementAvailable: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp, horizontal = 2.dp)
            .testTag("installed_pack_row_${pack.packUuid}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = pack.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("installed_pack_name"),
                    )
                    Text(
                        text = "优先 $position",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("installed_pack_priority_${pack.packUuid}"),
                    )
                    if (!pack.enabled) {
                        Text(
                            text = "已停用",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("installed_pack_disabled_${pack.packUuid}"),
                        )
                    }
                }
                Text(
                    text = "${pack.recordingCount} 条 · ${formatByteSize(pack.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("installed_pack_meta"),
                )
            }
            if (managementAvailable) {
                TextButton(
                    onClick = onToggle,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pack_toggle_${pack.packUuid}"),
                ) { Text(if (pack.enabled) "停用" else "启用") }
            }
        }
        if (managementAvailable) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onMoveUp,
                    enabled = canMoveUp,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pack_priority_up_${pack.packUuid}"),
                ) { Text("↑ 上调") }
                TextButton(
                    onClick = onMoveDown,
                    enabled = canMoveDown,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pack_priority_down_${pack.packUuid}"),
                ) { Text("↓ 下调") }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pack_remove_${pack.packUuid}"),
                ) { Text("移除") }
            }
        }
    }
}

/**
 * Ticket 16: the removal preview. Names the entire imported dictionary for the
 * language and every selected pack, shows the affected counts and the estimated
 * saving, and refuses an empty or stale selection before the learner confirms.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PackRemovalSheet(
    plan: PackRemovalPlan?,
    saving: Boolean,
    error: String?,
    dictionaryChecked: Boolean,
    onToggleDictionary: () -> Unit,
    onTogglePack: (String) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        modifier = Modifier.testTag("pack_removal_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "移除已安装资源",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .testTag("pack_removal_title")
                    .semantics { heading() },
            )
            Text(
                text = "只移除所选内容；内置词典、个人文件、学习记录与纠正保留。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_removal_subtitle"),
            )
            if (plan == null) {
                Text(
                    text = "正在读取已安装内容…",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_removal_loading"),
                )
                return@Column
            }
            val inventory = plan.inventory
            RemovalChoiceRow(
                checked = dictionaryChecked && inventory.dictionaryAvailable,
                enabled = inventory.dictionaryAvailable,
                title = "${inventory.languageName} · 整本导入词典",
                subtitle = "${inventory.dictionaryEntries} 词 · 移除后无法只撤下单个词条的词典贡献",
                tag = "pack_removal_dictionary",
                onToggle = onToggleDictionary,
            )
            inventory.packs.forEach { pack ->
                RemovalChoiceRow(
                    checked = pack.packUuid in plan.packUuids,
                    enabled = true,
                    title = pack.displayName,
                    subtitle = "${pack.recordingCount} 条 · ${formatByteSize(pack.totalBytes)}",
                    tag = "pack_removal_pack_${pack.packUuid}",
                    onToggle = { onTogglePack(pack.packUuid) },
                )
            }
            Text(
                text = "移除范围：" + plan.selectedNames.ifEmpty { listOf("未选择") }
                    .joinToString("、"),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .testTag("pack_removal_scope")
                    .semantics(mergeDescendants = true) {},
            )
            Text(
                text = buildString {
                    append("将移除：")
                    if (plan.namesDictionary) append("词典 ${plan.dictionaryEntries} 词 · ")
                    append("录音 ${plan.recordingsRemoved} 条")
                    append(" · 预计释放 ${formatByteSize(plan.estimatedSavingsBytes)}")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .testTag("pack_removal_summary")
                    .semantics(mergeDescendants = true) {},
            )
            plan.blocker?.let { blocker ->
                Text(
                    text = blocker,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("pack_removal_blocker"),
                )
            }
            error?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("pack_removal_error"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onCancel,
                    enabled = !saving,
                    modifier = Modifier.testTag("pack_removal_cancel"),
                ) { Text("取消") }
                Button(
                    onClick = onConfirm,
                    enabled = !saving && plan.blocker == null,
                    modifier = Modifier.testTag("pack_removal_confirm"),
                ) { Text(if (saving) "正在移除…" else "确认移除") }
            }
        }
    }
}

@Composable
private fun RemovalChoiceRow(
    checked: Boolean,
    enabled: Boolean,
    title: String,
    subtitle: String,
    tag: String,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onToggle)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() },
            enabled = enabled,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionEyeline(
    title: String,
    titleTag: String,
    tag: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 17.dp, bottom = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag(titleTag),
        )
        tag?.let { label ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(6.dp),
            ) {
                Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ResourceRow(
    leading: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 7.dp)
            .semantics(mergeDescendants = true) { role = Role.Button },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = leading,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ResourceLanguageCard(
    language: PronunciationLanguage,
    resources: List<OptionalResource>,
    onAction: (OptionalResource) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.background,
        ),
        shape = RoundedCornerShape(17.dp),
    ) {
        Column(
            modifier = Modifier.padding(15.dp),
        ) {
            Text(
                text = language.targetLabel,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                ResourceActionButton(
                    resource = resources.first { it.kind == ResourceKind.DICTIONARY },
                    onAction = onAction,
                    primary = false,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("resource_action_${language.tag}_dictionary"),
                )
                ResourceActionButton(
                    resource = resources.first { it.kind == ResourceKind.AUDIO },
                    onAction = onAction,
                    primary = false,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("resource_action_${language.tag}_audio"),
                )
            }
            Spacer(Modifier.height(12.dp))
            ResourceActionButton(
                resource = resources.first { it.kind == ResourceKind.COMBINED },
                onAction = onAction,
                primary = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("resource_action_${language.tag}_combined"),
            )
        }
    }
}

@Composable
private fun ResourceActionButton(
    resource: OptionalResource,
    onAction: (OptionalResource) -> Unit,
    primary: Boolean,
    modifier: Modifier = Modifier,
) {
    val verified = resource.isVerified
    val containerColor = if (primary) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = if (primary) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Button(
        onClick = { onAction(resource) },
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(13.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = resource.kind.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = resource.statusLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (verified) {
                    if (primary) contentColor else MaterialTheme.colorScheme.primary
                } else {
                    contentColor.copy(alpha = 0.72f)
                },
            )
        }
    }
}
