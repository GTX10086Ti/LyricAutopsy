package com.lyricautopsy.app.pronunciation

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ticket 12 · 导入预览 (Storyboard A 9) for one standard pronunciation ZIP.
 *
 * Choosing, inspecting and cancelling are read-only: the picked archive is
 * copied to a temporary private file only so it can be streamed more than
 * once. Confirmation stages accepted audio into private storage and publishes
 * the index in one transaction; rejected input writes nothing.
 */
@Composable
fun PronunciationPackImportScreen(
    repository: PronunciationPackRepository,
    environment: PronunciationPackEnvironment,
    onBack: () -> Unit,
    onInstalled: (PronunciationLanguage) -> Unit = {},
    modifier: Modifier = Modifier,
    picker: PronunciationPackPicker? = null,
    registryProvider: (() -> ActivityResultRegistry?)? = null,
) {
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val registryOwner = LocalActivityResultRegistryOwner.current
    val pickerKeyPrefix = remember { UUID.randomUUID().toString() }

    var archiveFile by remember { mutableStateOf<File?>(null) }
    var archivePrivateCopy by remember { mutableStateOf(false) }
    var privateArchiveFile by remember { mutableStateOf<File?>(null) }
    var archiveDisplayName by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<PronunciationPackPreview?>(null) }
    var components by remember { mutableStateOf(ResourceComponentSelection.NONE) }
    var dictionaryDiffOpen by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf<PronunciationPackInspectionOutcome.Rejected?>(null) }
    var languagePrompt by remember {
        mutableStateOf<PronunciationPackInspectionOutcome.NeedsLanguage?>(null)
    }
    var acknowledged by remember { mutableStateOf(false) }
    var replaceConfirmed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var retargeting by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf(false) }
    var installError by remember { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf<PronunciationPackAppliedSummary?>(null) }
    var pickerWaiting by remember { mutableStateOf(false) }
    var requestToken by remember { mutableIntStateOf(0) }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            privateArchiveFile?.let { environment.deletePrivateArchive(it) }
        }
    }

    fun releaseCurrentArchive() {
        val privateFile = privateArchiveFile
        if (privateFile != null) {
            environment.deletePrivateArchive(privateFile)
        }
        privateArchiveFile = null
        archiveFile = null
        archivePrivateCopy = false
    }

    /**
     * Ticket 14: a simple ZIP has no manifest, so its language is chosen during
     * preview. Inspecting without a language returns that prompt and keeps the
     * picked file available for the retry.
     */
    fun inspectLoadedArchive(
        file: File,
        displayName: String,
        privateCopy: Boolean,
        language: SupportedLanguage?,
    ) {
        requestToken += 1
        val token = requestToken
        loadJob?.cancel()
        archiveDisplayName = displayName
        preview = null
        rejected = null
        installError = null
        acknowledged = false
        replaceConfirmed = false
        dictionaryDiffOpen = false
        components = ResourceComponentSelection.NONE
        languagePrompt = null
        loadError = null
        loading = true
        loadJob = scope.launch {
            val inspection = try {
                withContext(Dispatchers.IO) {
                    repository.inspect(
                        archiveFile = file,
                        archiveFileName = displayName,
                        archivePrivateBytes = if (privateCopy) file.length() else 0L,
                        simpleLanguage = language,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInspectionOutcome.Rejected(
                    exception.message?.takeIf { it.isNotBlank() }
                        ?: "读取压缩包失败，请重新选择。",
                )
            }
            if (token != requestToken) return@launch
            when (inspection) {
                is PronunciationPackInspectionOutcome.Rejected -> {
                    rejected = inspection
                    privateArchiveFile?.let { environment.deletePrivateArchive(it) }
                    privateArchiveFile = null
                    archiveFile = null
                    archivePrivateCopy = false
                }
                is PronunciationPackInspectionOutcome.NeedsLanguage -> {
                    archiveFile = file
                    archivePrivateCopy = privateCopy
                    if (privateCopy) privateArchiveFile = file
                    languagePrompt = inspection
                }
                is PronunciationPackInspectionOutcome.Preview -> {
                    archiveFile = file
                    archivePrivateCopy = privateCopy
                    if (privateCopy) privateArchiveFile = file
                    preview = inspection.preview
                    components = inspection.preview.defaultSelection
                    acknowledged = false
                    replaceConfirmed = false
                    dictionaryDiffOpen = false
                }
            }
            loading = false
        }
    }

    fun chooseSimpleLanguage(language: PronunciationLanguage) {
        val file = archiveFile ?: return
        if (loading || installing) return
        inspectLoadedArchive(
            file = file,
            displayName = archiveDisplayName ?: "未知文件名",
            privateCopy = archivePrivateCopy,
            language = language.language,
        )
    }

    /**
     * Ticket 15: a simple ZIP has no package identity, so the learner names the
     * installed collection to replace (or none for a new one). Re-planning keeps
     * the probed rows and only re-derives the counts.
     */
    fun selectSimpleTarget(targetPackUuid: String?) {
        val current = preview ?: return
        if (current.simple == null) return
        if (loading || installing || retargeting || applied != null) return
        if (current.selectedSimpleTargetUuid == targetPackUuid) return
        requestToken += 1
        val token = requestToken
        installError = null
        acknowledged = false
        replaceConfirmed = false
        retargeting = true
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    repository.selectSimpleTarget(current, targetPackUuid)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInspectionOutcome.Rejected(
                    exception.message?.takeIf { it.isNotBlank() }
                        ?: "无法切换替换目标，请重新预览。",
                )
            }
            if (token != requestToken) return@launch
            when (outcome) {
                is PronunciationPackInspectionOutcome.Preview -> {
                    preview = outcome.preview
                    installError = null
                }
                is PronunciationPackInspectionOutcome.Rejected -> {
                    installError = outcome.reason
                }
                is PronunciationPackInspectionOutcome.NeedsLanguage -> Unit
            }
            retargeting = false
        }
    }

    fun handleSelection(selection: PronunciationPackSelection?) {
        if (selection == null) return
        val uri = selection.uriString
        val isFileUri = uri.startsWith("file:")
        if (!isFileUri && !selection.hasReadGrant) {
            loadError = "系统未授予读取权限，请重新选择压缩包。"
            return
        }
        requestToken += 1
        val token = requestToken
        loadJob?.cancel()
        releaseCurrentArchive()
        preview = null
        rejected = null
        applied = null
        installError = null
        acknowledged = false
        replaceConfirmed = false
        dictionaryDiffOpen = false
        components = ResourceComponentSelection.NONE
        languagePrompt = null
        loadError = null
        loading = true
        loadJob = scope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) {
                    when (val load = environment.openArchive(uri, repository.limits.maxArchiveBytes)) {
                        is PronunciationPackArchiveLoad.Failed -> LoadedArchive.Failed(
                            displayName = load.displayName,
                            reason = load.reason,
                        )
                        is PronunciationPackArchiveLoad.Ready -> LoadedArchive.Ready(
                            file = load.file,
                            displayName = load.displayName,
                            privateCopy = load.privateCopy,
                        )
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                LoadedArchive.Failed(
                    displayName = null,
                    reason = exception.message?.takeIf { it.isNotBlank() }
                        ?: "读取压缩包失败，请重新选择。",
                )
            }
            if (token != requestToken) return@launch
            when (loaded) {
                is LoadedArchive.Failed -> {
                    loadError = if (loaded.displayName != null && loaded.displayName != "未知文件名") {
                        "${loaded.displayName}：${loaded.reason}"
                    } else {
                        loaded.reason
                    }
                    loading = false
                }
                is LoadedArchive.Ready -> inspectLoadedArchive(
                    file = loaded.file,
                    displayName = loaded.displayName,
                    privateCopy = loaded.privateCopy,
                    language = null,
                )
            }
        }
    }

    fun launchPicker() {
        if (loading || installing || pickerWaiting) return
        val injected = picker
        if (injected != null) {
            pickerWaiting = true
            injected.pick { selection ->
                pickerWaiting = false
                handleSelection(selection)
            }
            return
        }
        val registry = registryProvider?.invoke()
            ?: runCatching { registryOwner?.activityResultRegistry }.getOrNull()
        if (registry == null) {
            loadError = "无法打开文件选择器，请重试。"
            return
        }
        requestToken += 1
        val token = requestToken
        pickerWaiting = true
        if (!launchPronunciationPackPicker(
                registry = registry,
                key = "$pickerKeyPrefix:pack:$token",
                handler = mainHandler,
            ) { selection ->
                if (token != requestToken) return@launchPronunciationPackPicker
                pickerWaiting = false
                handleSelection(selection)
            }
        ) {
            pickerWaiting = false
            loadError = "无法打开文件选择器，请重试。"
        }
    }

    fun confirmInstall() {
        val current = preview ?: return
        if (installing || applied != null ||
            !current.canConfirm(components, acknowledged, replaceConfirmed)
        ) {
            return
        }
        installing = true
        installError = null
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) {
                    repository.install(current, components, acknowledged, replaceConfirmed)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInstallOutcome.Failed(
                    "安装资源包失败，未写入任何更改：" +
                        (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                )
            }
            when (outcome) {
                is PronunciationPackInstallOutcome.Applied -> {
                    applied = outcome.summary
                    installError = null
                    PronunciationLanguage.entries
                        .firstOrNull { it.tag == outcome.summary.language }
                        ?.let(onInstalled)
                    val privateFile = privateArchiveFile
                    if (privateFile != null) {
                        environment.deletePrivateArchive(privateFile)
                    }
                    privateArchiveFile = null
                    archiveFile = null
                    archivePrivateCopy = false
                }
                is PronunciationPackInstallOutcome.Stale -> installError = outcome.reason
                is PronunciationPackInstallOutcome.Failed -> installError = outcome.reason
            }
            installing = false
        }
    }

    fun handleBack() {
        if (installing) return
        loadJob?.cancel()
        releaseCurrentArchive()
        onBack()
    }

    BackHandler { handleBack() }

    Dialog(
        onDismissRequest = { if (!installing) handleBack() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("pack_import_screen"),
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
                            .testTag("pack_import_back")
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
                            .testTag("pack_import_title")
                            .semantics { heading() },
                    )
                    if (preview != null || rejected != null) {
                        TextButton(
                            onClick = { launchPicker() },
                            enabled = !loading && !installing && !pickerWaiting,
                            modifier = Modifier.testTag("pack_import_reselect"),
                        ) { Text("更换文件") }
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("pack_import_scroll"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    loadError?.let { message ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pack_import_error")
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                },
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = RoundedCornerShape(17.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(message, style = MaterialTheme.typography.bodyMedium)
                                TextButton(
                                    onClick = { launchPicker() },
                                    enabled = !loading && !installing,
                                    modifier = Modifier.testTag("pack_import_retry_select"),
                                ) { Text("重新选择文件") }
                            }
                        }
                    }

                    if (preview == null) {
                        StudySectionCard(modifier = Modifier.testTag("pack_import_file_card")) {
                            Text(
                                text = "资源包文件",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val fileName = archiveDisplayName
                            if (fileName != null) {
                                Text(
                                    text = "文件：$fileName",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("pack_import_file_name"),
                                )
                            } else {
                                Text(
                                    text = "选择本地 ZIP：标准资源包，或按文件名命名的个人录音集合（日语 / 英语）。" +
                                        "检查通过并确认后才会复制到应用私有存储。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.testTag("pack_import_choose_hint"),
                                )
                            }
                            PrimaryStudyButton(
                                onClick = { launchPicker() },
                                enabled = !loading && !installing && !pickerWaiting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pack_import_select"),
                            ) {
                                Text(if (fileName != null) "更换 ZIP 资源包" else "选择 ZIP 资源包")
                            }
                            if (loading) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                                    Text(
                                        text = "正在检查压缩包与解码录音…",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.testTag("pack_import_loading"),
                                    )
                                }
                            } else if (pickerWaiting) {
                                Text(
                                    text = "等待文件选择器…",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("pack_import_picker_waiting"),
                                )
                            }
                        }
                    } else if (loading || pickerWaiting) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (loading) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                                Text(
                                    text = "正在检查压缩包与解码录音…",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("pack_import_loading"),
                                )
                            } else {
                                Text(
                                    text = "等待文件选择器…",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("pack_import_picker_waiting"),
                                )
                            }
                        }
                    }

                    languagePrompt?.let { prompt ->
                        StudySectionCard(
                            modifier = Modifier
                                .testTag("pack_simple_language_prompt")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                text = "这些文件没有资源包清单",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.testTag("pack_simple_language_title"),
                            )
                            Text(
                                text = "检测到 ${prompt.fileCount} 个文件，其中 " +
                                    "${prompt.recognizedCount} 个可按文件名识别词条。" +
                                    "请选择这些录音的语言，预览会按该语言解析词条与读音。",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("pack_simple_language_subtitle"),
                            )
                            Text(
                                text = "简单 ZIP 没有权威的包 ID 或录音 ID；词条、读音和标签只从文件名解析，" +
                                    "未标注读音的录音保留待确认。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("pack_simple_language_note"),
                            )
                            PronunciationLanguage.entries.forEachIndexed { index, language ->
                                if (index == 0) {
                                    PrimaryStudyButton(
                                        onClick = { chooseSimpleLanguage(language) },
                                        enabled = !loading && !installing,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("pack_simple_language_${language.tag}"),
                                    ) {
                                        Text("这些是${language.displayName}录音")
                                    }
                                } else {
                                    TertiaryStudyButton(
                                        onClick = { chooseSimpleLanguage(language) },
                                        enabled = !loading && !installing,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("pack_simple_language_${language.tag}"),
                                    ) {
                                        Text("这些是${language.displayName}录音")
                                    }
                                }
                            }
                        }
                    }

                    rejected?.let { failure ->
                        StudySectionCard(
                            modifier = Modifier
                                .testTag("pack_import_rejected")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                text = "无法导入：${failure.reason}",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("pack_import_rejected_reason"),
                            )
                            failure.details.forEachIndexed { index, detail ->
                                Text(
                                    text = "· $detail",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("pack_import_rejected_detail_$index"),
                                )
                            }
                            Text(
                                text = "未写入任何数据，现有发音库保持不变。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("pack_import_rejected_note"),
                            )
                        }
                    }

                    preview?.let { current ->
                        PreviewContent(
                            preview = current,
                            acknowledged = acknowledged,
                            onAcknowledge = { acknowledged = it },
                            replaceConfirmed = replaceConfirmed,
                            onReplaceConfirm = { replaceConfirmed = it },
                            selection = components,
                            onSelectionChange = {
                                components = it
                                acknowledged = false
                                replaceConfirmed = false
                            },
                            onSimpleTargetChange = { selectSimpleTarget(it) },
                            retargeting = retargeting,
                            dictionaryDiffOpen = dictionaryDiffOpen,
                            onOpenDictionaryDiff = { dictionaryDiffOpen = true },
                            onCloseDictionaryDiff = { dictionaryDiffOpen = false },
                            installing = installing,
                            installError = installError,
                            applied = applied,
                            interactionEnabled = !loading && !installing && !pickerWaiting,
                            onConfirm = { confirmInstall() },
                            onDone = { handleBack() },
                        )
                    }
                }
            }
        }
    }
}

/** How many parsed voices the preview lists before summarising the rest. */
private const val SIMPLE_VOICE_PREVIEW_LIMIT = 20

private sealed interface LoadedArchive {
    data class Failed(val displayName: String?, val reason: String) : LoadedArchive
    data class Ready(
        val file: File,
        val displayName: String,
        val privateCopy: Boolean,
    ) : LoadedArchive
}

@Composable
private fun PreviewContent(
    preview: PronunciationPackPreview,
    acknowledged: Boolean,
    onAcknowledge: (Boolean) -> Unit,
    replaceConfirmed: Boolean,
    onReplaceConfirm: (Boolean) -> Unit,
    selection: ResourceComponentSelection,
    onSelectionChange: (ResourceComponentSelection) -> Unit,
    onSimpleTargetChange: (String?) -> Unit,
    retargeting: Boolean,
    dictionaryDiffOpen: Boolean,
    onOpenDictionaryDiff: () -> Unit,
    onCloseDictionaryDiff: () -> Unit,
    installing: Boolean,
    installError: String?,
    applied: PronunciationPackAppliedSummary?,
    interactionEnabled: Boolean,
    onConfirm: () -> Unit,
    onDone: () -> Unit,
) {
    if (dictionaryDiffOpen) {
        DictionaryDiffDialog(preview = preview, onClose = onCloseDictionaryDiff)
    }
    StudySectionCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pack_preview_summary"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = preview.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("pack_preview_name"),
                )
                Text(
                    text = preview.originLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_preview_meta"),
                )
                val packageId = preview.manifest?.packageId
                if (packageId != null) {
                    Text(
                        text = "包 ID：$packageId",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("pack_preview_package_id"),
                    )
                } else {
                    Text(
                        text = "无权威包 ID 或录音 ID：词条、读音与标签只按文件名解析",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("pack_preview_simple_note"),
                    )
                }
                Text(
                    text = "文件：${preview.archiveFileName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_import_file_name"),
                )
                preview.manifest?.author?.let { author ->
                    Text(
                        text = "作者：$author",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("pack_preview_author"),
                    )
                }
            }
            Surface(
                color = if (preview.isIdentical) {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                },
                contentColor = if (preview.isIdentical) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                },
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    text = preview.statusLabel,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("pack_preview_status"),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        Text(
            text = if (preview.hasAudioComponent) {
                "可用录音 ${preview.validCount} 条 · 预计占用 ${formatByteSize(preview.installedBytes)}"
            } else {
                "仅含词典文本 · 不需要录音空间"
            },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("pack_preview_valid"),
        )
        if (preview.dictionary != null) {
            Text(
                text = "可用词条 ${preview.dictionaryValidCount} 条 · " +
                    "新增 ${preview.dictionaryAdditions} · 更新 ${preview.dictionaryUpdated} · " +
                    "保留 ${preview.dictionaryRetained}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("pack_preview_dictionary_counts"),
            )
        }
        if (preview.hasAudioComponent) {
            Text(
                text = "错误 ${preview.rejectedCount} 项",
                style = MaterialTheme.typography.bodyMedium,
                color = if (preview.rejectedCount > 0) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.testTag("pack_preview_rejected_count"),
            )
            Text(
                text = "峰值空间：${formatByteSize(preview.peakBytes)}（含暂存与现有发音包）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_preview_peak_space"),
            )
        }
        if (preview.hasAudioComponent) {
            Text(
                text = "保留 ${preview.retainedUnchanged} 条 · 变更 ${preview.changedRecordings} 条 · " +
                    "新增 ${preview.additions} 条 · 移除 ${preview.removals} 条 · " +
                    "跳过 ${preview.skippedRecordings} 条",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_preview_changes"),
            )
            if (preview.lostRecordings > 0) {
                Text(
                    text = "整包替换后将失去 ${preview.lostRecordings} 条此前可播放的录音",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("pack_preview_lost"),
                )
            }
        }
        if (preview.spaceBlocked) {
            Text(
                text = "存储空间不足：需要 ${formatByteSize(preview.spaceRequiredBytes)}，" +
                    "可用 ${formatByteSize(preview.spaceAvailableBytes ?: 0L)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("pack_preview_space_blocked"),
            )
        }
    }

    preview.simple?.let { simple ->
        StudySectionCard(modifier = Modifier.testTag("pack_simple_voices")) {
            Text(
                text = "解析出 ${simple.voiceCount} 组语音 · ${simple.recordingCount} 条录音",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("pack_simple_voices_title"),
            )
            if (simple.missingReadingCount > 0) {
                Text(
                    text = "未标注读音 ${simple.missingReadingCount} 条：保留待确认，" +
                        "不会按文件名指派发音",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_simple_missing_readings"),
                )
            }
            preview.accepted.take(SIMPLE_VOICE_PREVIEW_LIMIT).forEachIndexed { index, row ->
                Text(
                    text = "${row.displayHeadword} · " +
                        "${row.readingKey ?: "未标注读音"} · " +
                        (row.label.ifEmpty { "未标注标签" }) +
                        " · ${row.durationMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_simple_voice_$index"),
                )
            }
            if (preview.accepted.size > SIMPLE_VOICE_PREVIEW_LIMIT) {
                Text(
                    text = "另有 ${preview.accepted.size - SIMPLE_VOICE_PREVIEW_LIMIT} 条录音未在此列出。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_simple_voices_more"),
                )
            }
        }
    }

    if (preview.simple != null && preview.simpleTargets.isNotEmpty()) {
        StudySectionCard(modifier = Modifier.testTag("pack_simple_target_section")) {
            Text(
                text = "替换目标",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("pack_simple_target_title"),
            )
            Text(
                text = "简单 ZIP 没有包 ID：必须明确选择要替换的发音包，" +
                    "或者保留现有集合。只有内容、语言、词条与读音一致才会沿用旧偏好。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_simple_target_note"),
            )
            SimpleTargetRow(
                title = "新发音包",
                detail = "保留现有集合，不替换任何已安装发音包",
                selected = preview.selectedSimpleTargetUuid == null,
                enabled = interactionEnabled && applied == null && !retargeting,
                tag = "pack_simple_target_new",
                onClick = { onSimpleTargetChange(null) },
            )
            preview.simpleTargets.forEach { target ->
                SimpleTargetRow(
                    title = target.displayName,
                    detail = "${target.recordingCount} 条 · ${formatByteSize(target.installedBytes)}",
                    selected = preview.selectedSimpleTargetUuid == target.packUuid,
                    enabled = interactionEnabled && applied == null && !retargeting,
                    tag = "pack_simple_target_${target.packUuid}",
                    onClick = { onSimpleTargetChange(target.packUuid) },
                )
            }
            if (retargeting) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    Text(
                        text = "正在重新计算替换结果…",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("pack_simple_target_loading"),
                    )
                }
            }
        }
    }

    if (preview.hasDictionaryComponent || preview.hasAudioComponent) {
        StudySectionCard(modifier = Modifier.testTag("pack_components_section")) {
            Text(
                text = "选择导入内容",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("pack_components_title"),
            )
            if (preview.dictionary != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = selection.dictionary,
                            enabled = interactionEnabled && applied == null,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                onSelectionChange(selection.copy(dictionary = checked))
                            },
                        )
                        .testTag("pack_component_dictionary"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = selection.dictionary, onCheckedChange = null)
                    Text(
                        text = "词条词典",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = dictionaryComponentDetail(preview),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 40.dp)
                        .testTag("pack_component_dictionary_detail"),
                )
                TextButton(
                    onClick = onOpenDictionaryDiff,
                    enabled = interactionEnabled && applied == null,
                    modifier = Modifier.testTag("pack_dictionary_diff"),
                ) { Text("查看词典差异") }
                if (preview.dictionaryLocalChanges) {
                    Text(
                        text = "本地词典已有修改或补充内容，需确认差异后才会重新应用文本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("pack_dictionary_local_changes"),
                    )
                }
                if (preview.dictionaryRejectedCount > 0) {
                    Text(
                        text = "词条放弃 ${preview.dictionaryRejectedCount} 行",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("pack_dictionary_rejected_count"),
                    )
                }
            }
            if (preview.hasAudioComponent) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = selection.audio,
                            enabled = interactionEnabled && applied == null,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                onSelectionChange(selection.copy(audio = checked))
                            },
                        )
                        .testTag("pack_component_audio"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = selection.audio, onCheckedChange = null)
                    Text(
                        text = "配套发音包",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = audioComponentDetail(preview),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 40.dp)
                        .testTag("pack_component_audio_detail"),
                )
            }
            preview.selectionBlocker(selection)?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("pack_selection_blocked"),
                )
            }
        }
    }

    if (preview.rejected.isNotEmpty()) {
        StudySectionCard(modifier = Modifier.testTag("pack_errors_section")) {
            Text(
                text = "${preview.rejectedCount} 个文件无法导入",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("pack_errors_title"),
            )
            Text(
                text = preview.rejectionSummary(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_errors_summary"),
            )
            preview.rejected.forEachIndexed { index, row ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pack_error_row_$index"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "第 ${row.sourceRowNumber} 行 · ${row.recordingId ?: "—"} · " +
                            (row.audioPath ?: "—"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = "${row.kind.label}：${row.reason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("pack_error_reason_$index"),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = acknowledged,
                        enabled = interactionEnabled && applied == null &&
                            preview.requiresAcknowledgement(selection),
                        role = Role.Checkbox,
                        onValueChange = onAcknowledge,
                    )
                    .testTag("pack_import_acknowledge"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = acknowledged,
                    onCheckedChange = null,
                )
                Text(
                    text = "我确认跳过 ${preview.rejectedCount} 个文件",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (preview.requiresAcknowledgement(selection) && !acknowledged && applied == null) {
            Text(
                text = "请先确认跳过错误文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_import_ack_required"),
            )
        }
    }

    if (preview.requiresWholePackConfirmation(selection) && applied == null) {
        StudySectionCard(
            modifier = Modifier.testTag("pack_replace_section")
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                text = "整包替换",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("pack_replace_title"),
            )
            Text(
                text = "确认后会整体切换到新的发音包：共移除 ${preview.removals} 条旧录音，" +
                    "其中 ${preview.lostRecordings} 条此前可播放的录音将无法再播放。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_replace_summary"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = replaceConfirmed,
                        enabled = interactionEnabled && !installing,
                        role = Role.Checkbox,
                        onValueChange = onReplaceConfirm,
                    )
                    .testTag("pack_replace_confirm"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = replaceConfirmed, onCheckedChange = null)
                Text(
                    text = "我确认整包替换现有发音包",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (!replaceConfirmed) {
                Text(
                    text = "取消会保留完整旧包。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_replace_required"),
                )
            }
        }
    }

    Text(
        text = if (preview.hasDictionaryComponent) {
            "确认导入只把所选内容写入本地：词典按现有合并规则更新，录音复制到应用私有存储；" +
                "不会创建学习记录。"
        } else {
            "确认导入只把录音复制到应用私有存储，不会创建词条、学习记录或修改词典。"
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("pack_import_readonly"),
    )

    installError?.let { message ->
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pack_import_install_error")
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
            shape = RoundedCornerShape(17.dp),
        ) {
            Text(
                text = message,
                modifier = Modifier.padding(12.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    if (installing) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp))
            Text(
                text = "正在暂存并校验录音…",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("pack_import_installing"),
            )
        }
    }

    applied?.let { summary ->
        StudySectionCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pack_import_applied")
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                text = if (summary.noChange) "内容一致，无需更改" else "安装完成",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("pack_import_applied_title"),
            )
            val languageLabel = PronunciationLanguage.entries
                .firstOrNull { it.tag == summary.language }?.displayName ?: summary.language
            Text(
                text = if (summary.isSimpleArchive) {
                    "$languageLabel · ${summary.displayName} · 简单 ZIP"
                } else {
                    "$languageLabel · ${summary.displayName} · v${summary.version}"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("pack_import_applied_pack"),
            )
            Text(
                text = if (summary.audioApplied) {
                    "已安装录音 ${summary.recordingCount} 条 · 占用 ${formatByteSize(summary.installedBytes)}"
                } else {
                    "未改动录音"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("pack_import_applied_counts"),
            )
            if (summary.dictionaryApplied) {
                Text(
                    text = "已更新词典：新增 ${summary.dictionaryAdditions} · " +
                        "更新 ${summary.dictionaryUpdated} · 保留 ${summary.dictionaryRetained}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("pack_import_applied_dictionary"),
                )
            }
            summary.appliedDictionaryRevision?.let { revision ->
                Text(
                    text = "已应用词典版本 v${summary.version} · 合并后修订 $revision",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_import_applied_dictionary_revision"),
                )
            }
            if (summary.rejectedCount > 0) {
                Text(
                    text = "已跳过错误文件 ${summary.rejectedCount} 个",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_import_applied_skipped"),
                )
            }
            if (summary.removedRecordings > 0) {
                Text(
                    text = "已移除旧录音 ${summary.removedRecordings} 条" +
                        if (summary.lostRecordings > 0) {
                            " · 其中 ${summary.lostRecordings} 条此前可播放"
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_import_applied_removed"),
                )
            }
            Text(
                text = "未创建新的学习记录；可安全删除源压缩包。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_import_applied_note"),
            )
        }
    }

    if (applied == null) {
        PrimaryStudyButton(
            onClick = onConfirm,
            enabled = preview.canConfirm(selection, acknowledged, replaceConfirmed) &&
                !installing && interactionEnabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pack_import_confirm"),
        ) {
            Text(
                when {
                    installing -> "正在导入…"
                    preview.isIdentical -> "确认导入（无更改）"
                    else -> "确认导入"
                },
            )
        }
        Spacer(Modifier.height(2.dp))
        TertiaryStudyButton(
            onClick = { onDone() },
            enabled = !installing,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pack_import_cancel"),
        ) { Text("取消") }
        Text(
            text = "选择、检查或取消都不会修改现有发音库。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("pack_import_footer_hint"),
        )
    } else {
        PrimaryStudyButton(
            onClick = onDone,
            enabled = !installing,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pack_import_done"),
        ) { Text("完成") }
    }
}

private fun dictionaryComponentDetail(preview: PronunciationPackPreview): String {
    if (preview.dictionaryValidCount == 0) return "包内没有可用的词条"
    val parts = buildList {
        add("可用 ${preview.dictionaryValidCount} 条")
        add("新增 ${preview.dictionaryAdditions}")
        add("更新 ${preview.dictionaryUpdated}")
        add("保留 ${preview.dictionaryRetained}")
        if (preview.dictionaryUnresolved > 0) add("待确认 ${preview.dictionaryUnresolved}")
        if (preview.dictionaryLocalChanges) add("本地已有修改")
        if (preview.dictionaryAppliedFromThisEdition) add("已应用此版本")
    }
    return parts.joinToString(" · ")
}

private fun audioComponentDetail(preview: PronunciationPackPreview): String {
    if (preview.accepted.isEmpty()) return "包内没有可用的录音文件"
    val parts = buildList {
        add("可用 ${preview.validCount} 条")
        add("预计占用 ${formatByteSize(preview.installedBytes)}")
        if (preview.existingPack != null) {
            add("新增 ${preview.additions}")
            add("保留 ${preview.retained}")
            add("移除 ${preview.removals}")
        }
        if (preview.isIdentical) add("已安装")
    }
    return parts.joinToString(" · ")
}

/** Ticket 15: one explicit simple-ZIP replacement target, radio style. */
@Composable
private fun SimpleTargetRow(
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onValueChange = { checked -> if (checked) onClick() },
            )
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Ticket 13: 查看词典差异 — local values beside the package's proposed text. */
@Composable
private fun DictionaryDiffDialog(
    preview: PronunciationPackPreview,
    onClose: () -> Unit,
) {
    val diff = remember(preview.dictionaryPlan) {
        resourceDictionaryDiff(preview.dictionaryPlan)
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .testTag("pack_dictionary_diff_sheet"),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(17.dp),
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "词典差异",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("pack_dictionary_diff_title"),
                )
                Text(
                    text = "共 ${diff.totalChanged} 条变化 · 新增 ${diff.additions} · " +
                        "更新 ${diff.updates} · 保留 ${diff.retained}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_dictionary_diff_summary"),
                )
                if (diff.isEmpty) {
                    Text(
                        text = "包内文本与本地内容一致，没有需要重新应用的词条。",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("pack_dictionary_diff_empty"),
                    )
                }
                diff.entries.forEachIndexed { index, entry ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("pack_dictionary_diff_row_$index"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = entry.headword,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (entry.localValues.isEmpty()) {
                                "本地：尚未收录"
                            } else {
                                "本地：" + entry.localValues.joinToString(" / ")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "包内：" + entry.packageValues.joinToString(" / "),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (diff.totalChanged > diff.entries.size) {
                    Text(
                        text = "另有 ${diff.totalChanged - diff.entries.size} 条变化未在此列出。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (preview.dictionaryLocalChanges) {
                    Text(
                        text = "本地修改不会被静默覆盖：保持「词条词典」未选中即可只补录音，显式选中后才重新应用文本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TertiaryStudyButton(
                    onClick = onClose,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pack_dictionary_diff_close"),
                ) { Text("返回预览") }
            }
        }
    }
}
