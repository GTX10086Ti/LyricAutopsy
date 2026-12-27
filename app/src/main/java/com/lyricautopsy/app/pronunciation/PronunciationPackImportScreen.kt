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
    var rejected by remember { mutableStateOf<PronunciationPackInspectionOutcome.Rejected?>(null) }
    var acknowledged by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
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
                        is PronunciationPackArchiveLoad.Ready -> {
                            val inspection = repository.inspect(
                                archiveFile = load.file,
                                archiveFileName = load.displayName,
                                archivePrivateBytes = if (load.privateCopy) load.byteSize else 0L,
                            )
                            LoadedArchive.Ready(
                                file = load.file,
                                displayName = load.displayName,
                                privateCopy = load.privateCopy,
                                inspection = inspection,
                            )
                        }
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
                }
                is LoadedArchive.Ready -> {
                    archiveDisplayName = loaded.displayName
                    when (val inspection = loaded.inspection) {
                        is PronunciationPackInspectionOutcome.Rejected -> {
                            rejected = inspection
                            if (loaded.privateCopy) {
                                environment.deletePrivateArchive(loaded.file)
                            }
                        }
                        is PronunciationPackInspectionOutcome.Preview -> {
                            archiveFile = loaded.file
                            archivePrivateCopy = loaded.privateCopy
                            if (loaded.privateCopy) {
                                privateArchiveFile = loaded.file
                            }
                            preview = inspection.preview
                            acknowledged = false
                        }
                    }
                }
            }
            loading = false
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
        if (installing || applied != null || !current.canConfirm(acknowledged)) return
        installing = true
        installError = null
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { repository.install(current, acknowledged) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInstallOutcome.Failed(
                    "安装发音包失败，未写入任何更改：" +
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
                                    text = "选择本地标准 ZIP 发音包（日语 / 英语）。检查通过并确认后才会复制到应用私有存储。",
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

private sealed interface LoadedArchive {
    data class Failed(val displayName: String?, val reason: String) : LoadedArchive
    data class Ready(
        val file: File,
        val displayName: String,
        val privateCopy: Boolean,
        val inspection: PronunciationPackInspectionOutcome,
    ) : LoadedArchive
}

@Composable
private fun PreviewContent(
    preview: PronunciationPackPreview,
    acknowledged: Boolean,
    onAcknowledge: (Boolean) -> Unit,
    installing: Boolean,
    installError: String?,
    applied: PronunciationPackAppliedSummary?,
    interactionEnabled: Boolean,
    onConfirm: () -> Unit,
    onDone: () -> Unit,
) {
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
                    text = preview.manifest.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("pack_preview_name"),
                )
                Text(
                    text = "v${preview.manifest.version} · ${preview.language.displayName} · " +
                        preview.manifest.typeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_preview_meta"),
                )
                Text(
                    text = "包 ID：${preview.manifest.packageId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_preview_package_id"),
                )
                Text(
                    text = "文件：${preview.archiveFileName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("pack_import_file_name"),
                )
                preview.manifest.author?.let { author ->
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
            text = "可用录音 ${preview.validCount} 条 · 预计占用 ${formatByteSize(preview.installedBytes)}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("pack_preview_valid"),
        )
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
        if (preview.existingPack != null) {
            Text(
                text = "新增 ${preview.additions} 条 · 保留 ${preview.retained} 条 · 移除 ${preview.removals} 条",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_preview_changes"),
            )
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
                        enabled = interactionEnabled && applied == null,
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
        if (!acknowledged && applied == null) {
            Text(
                text = "请先确认跳过错误文件。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_import_ack_required"),
            )
        }
    }

    Text(
        text = "确认导入只把录音复制到应用私有存储，不会创建词条、学习记录或修改词典。",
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
                text = "$languageLabel · ${summary.displayName} · v${summary.version}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("pack_import_applied_pack"),
            )
            Text(
                text = "已安装录音 ${summary.recordingCount} 条 · 占用 ${formatByteSize(summary.installedBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("pack_import_applied_counts"),
            )
            if (summary.rejectedCount > 0) {
                Text(
                    text = "已跳过错误文件 ${summary.rejectedCount} 个",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_import_applied_skipped"),
                )
            }
            if (summary.removedRecordings > 0) {
                Text(
                    text = "已移除旧录音 ${summary.removedRecordings} 条",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("pack_import_applied_removed"),
                )
            }
            Text(
                text = "未创建新的学习记录或修改词典；可安全删除源压缩包。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pack_import_applied_note"),
            )
        }
    }

    if (applied == null) {
        PrimaryStudyButton(
            onClick = onConfirm,
            enabled = preview.canConfirm(acknowledged) && !installing && interactionEnabled,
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
