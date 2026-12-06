package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcImportSection
import com.lyricautopsy.app.lyricimport.LrcLoadOutcome
import com.lyricautopsy.app.lyricimport.OpenLrcDocument
import com.lyricautopsy.app.library.ImportStage
import com.lyricautopsy.app.library.ImportState
import com.lyricautopsy.app.library.TrackImportPersistenceSection
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.previewRow
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleSummary
import com.lyricautopsy.app.trackbundle.TrackBundleSummarySection
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.toSummary
import kotlinx.coroutines.launch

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
    var importState by remember { mutableStateOf<ImportState>(ImportState.Waiting) }
    var relinkTrackId by remember { mutableStateOf<Long?>(null) }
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
    }

    fun clearImportDraftState() {
        clearLrcImportState()
        importState = ImportState.Waiting
    }

    val audioPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        if (result == null) return@rememberLauncherForActivityResult
        val draft = audioImportDraftFactory.createDraft(
            uriString = result.uriString,
            grant = UriGrantSnapshot(
                hasReadPermission = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                canPersistReadPermission =
                    result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
            ),
        )
        savedUri = draft.uriString
        savedFileName = draft.fileName
        savedPermissionKey = draft.permissionState.storageKey()
        savedPermissionMessage = (draft.permissionState as? AudioUriPermissionState.Error)?.message
        clearImportDraftState()
    }

    val relinkPicker = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        val trackId = relinkTrackId
        relinkTrackId = null
        if (result == null || trackId == null) return@rememberLauncherForActivityResult
        val draft = audioImportDraftFactory.createDraft(
            uriString = result.uriString,
            grant = UriGrantSnapshot(
                hasReadPermission = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                canPersistReadPermission =
                    result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
            ),
        )
        scope.launch {
            importState = when (
                val outcome = trackImportRepository.relinkMedia(trackId, draft)
            ) {
                is TrackRelinkResult.Success -> ImportState.Success(
                    "已重新关联音频；歌词与学习数据保持不变。",
                )
                is TrackRelinkResult.Rejected -> ImportState.Failure(
                    stage = ImportStage.WRITING,
                    reason = outcome.reason,
                )
                TrackRelinkResult.TrackNotFound -> ImportState.Failure(
                    stage = ImportStage.WRITING,
                    reason = "未找到需要重新关联的曲目。",
                )
            }
        }
    }

    val lrcPicker = rememberLauncherForActivityResult(OpenLrcDocument()) { result ->
        if (result == null) {
            clearImportDraftState()
            return@rememberLauncherForActivityResult
        }
        importState = ImportState.Parsing
        when (
            val outcome = lrcImportInteractor.load(
                uriString = result.uriString,
                hasReadGrant = result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
            )
        ) {
            is LrcLoadOutcome.Success -> {
                val audioDraft = currentAudioDraft()
                if (audioDraft == null || !audioDraft.canProceedToLyrics) {
                    val reason = "音频草稿不可用，无法生成 Track Bundle。"
                    savedLrcFileName = outcome.fileName
                    savedLrcPreviewRows = outcome.result.lines.map { it.previewRow() }
                    savedLrcError = reason
                    savedTrackBundleSummary = null
                    currentTrackBundle = null
                    importState = ImportState.Failure(ImportStage.PARSING, reason)
                } else {
                    val bundle = trackImporter.createBundle(
                        audioDraft = audioDraft,
                        lrcFileName = outcome.fileName,
                        lrcResult = outcome.result,
                    )
                    savedLrcFileName = outcome.fileName
                    savedLrcPreviewRows = outcome.result.lines.map { it.previewRow() }
                    savedLrcError = null
                    savedTrackBundleSummary = bundle.toSummary()
                    currentTrackBundle = bundle
                    importState = ImportState.Waiting
                }
            }
            is LrcLoadOutcome.Failure -> {
                savedLrcFileName = outcome.fileName
                savedLrcPreviewRows = emptyList()
                savedLrcError = outcome.reason
                savedTrackBundleSummary = null
                currentTrackBundle = null
                importState = ImportState.Failure(ImportStage.PARSING, outcome.reason)
            }
        }
    }

    val draft = currentAudioDraft()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = contentProvider.summary(PrimaryDestination.SongLearning),
            style = MaterialTheme.typography.bodyLarge,
        )
        AudioImportDraftSection(
            draft = draft,
            onSelectAudio = {
                clearImportDraftState()
                audioPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
            },
            onCancel = {
                savedUri = null
                savedFileName = ""
                savedPermissionKey = ""
                savedPermissionMessage = null
                clearImportDraftState()
            },
            onNext = {
                lrcPicker.launch(Unit)
            },
        )
        LrcImportSection(
            audioSelected = draft?.canProceedToLyrics == true,
            fileName = savedLrcFileName,
            previewRows = savedLrcPreviewRows,
            errorMessage = savedLrcError,
        )
        TrackBundleSummarySection(summary = savedTrackBundleSummary)
        TrackImportPersistenceSection(
            bundle = currentTrackBundle,
            repository = trackImportRepository,
            importState = importState,
            onImportStateChange = { importState = it },
            onReselectFiles = {
                clearImportDraftState()
                audioPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
            },
            onRelinkTrack = { trackId ->
                relinkTrackId = trackId
                relinkPicker.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
            },
        )
    }
}

@Composable
fun AudioImportDraftSection(
    draft: AudioImportDraft?,
    onSelectAudio: () -> Unit,
    onCancel: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "导入歌曲",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = "支持 MP3、FLAC 及常见音频格式。文件保留在本机。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(
            onClick = onSelectAudio,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("select_audio"),
        ) {
            Text("选择本地音频")
        }

        if (draft == null) {
            Text(
                text = "尚未选择音频；选择后才能进入下一步。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("audio_import_hint"),
            )
        } else {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "文件名：${draft.fileName}",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("audio_file_name"),
                    )
                    Text(
                        text = "URI：${draft.uriString}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("audio_uri"),
                    )
                    Text(
                        text = "URI 状态：${draft.permissionState.displayLabel()}",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag("audio_uri_status"),
                    )
                }
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier.testTag("cancel_audio_selection"),
            ) {
                Text("取消选择")
            }
        }

        Button(
            onClick = onNext,
            enabled = draft?.canProceedToLyrics == true,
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
    AudioUriPermissionState.Persisted -> "读取权限已持久保存"
    AudioUriPermissionState.NotPersistable -> "此来源不支持持久保存读取权限，仅本次会话可读"
    is AudioUriPermissionState.Error -> message
}
