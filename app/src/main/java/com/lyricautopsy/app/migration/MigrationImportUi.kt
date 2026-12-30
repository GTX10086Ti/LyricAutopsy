package com.lyricautopsy.app.migration

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.InputStream

/** SAF OpenDocument for a local migration package; no cloud provider is contacted. */
class OpenMigrationPackageDocument : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): String? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent?.data?.toString()
    }
}

/**
 * T17 entry point, hosted next to the export controls in the same data-tools
 * area: no new primary destination and no Room query in this composable.
 *
 * The document is only opened to build a preview; the controller discards it
 * on cancel without ever calling the write service. Merge and replace are two
 * separate buttons and are disabled while conflicts are blocking.
 */
@Composable
fun MigrationImportControls(
    controller: MigrationImportUiController?,
    modifier: Modifier = Modifier,
    /** Test seam: hands over a reopenable stream instead of launching SAF. */
    onRequestDocument: (((() -> InputStream) -> Unit) -> Unit)? = null,
) {
    if (controller == null) {
        Text(
            text = "迁移包导入不可用：本机数据层未就绪",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.testTag("migration_import_unavailable"),
        )
        return
    }

    val state by controller.state.collectAsState(initial = MigrationImportUiState())
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var diagnosticsExpanded by remember { mutableStateOf(false) }
    // Fresh decisions per preview; anything unset keeps the local link (default).
    val occurrenceChoices = remember(state.preview) {
        mutableStateMapOf<String, MigrationOccurrenceChoice>()
    }
    val openDocument = rememberLauncherForActivityResult(OpenMigrationPackageDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        controller.prepare { context.contentResolver.openInputStream(Uri.parse(uri))!! }
    }
    LaunchedEffect(state.preview) { diagnosticsExpanded = false }

    fun chooseDocument() {
        if (onRequestDocument != null) {
            onRequestDocument { stream -> controller.prepare(stream) }
        } else {
            openDocument.launch(Unit)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("migration_import_toggle"),
        ) {
            Text(if (expanded) "收起迁移包导入" else "导入迁移包")
        }
        if (!expanded) return@Column

        TextButton(
            onClick = ::chooseDocument,
            enabled = state.phase != MigrationImportPhase.PREPARING &&
                state.phase != MigrationImportPhase.WRITING,
            modifier = Modifier.testTag("migration_import_choose"),
        ) { Text("选择迁移包并预览") }

        state.preview?.let { preview ->
            Text("歌曲 ${preview.summary.tracks} 首", modifier = Modifier.testTag("migration_import_song_count"))
            Text("词条 ${preview.summary.lexemes} 个", modifier = Modifier.testTag("migration_import_lexeme_count"))
            Text("复习记录 ${preview.summary.reviewEvents} 条", modifier = Modifier.testTag("migration_import_event_count"))
            Text("音频 ${preview.summary.audioFiles} 个", modifier = Modifier.testTag("migration_import_audio_count"))
            Text(
                "歌词版本 ${preview.summary.lyricVersions} 个",
                modifier = Modifier.testTag("migration_import_version_count"),
            )
            Text(
                "练习片段 ${preview.summary.practiceClips} 条",
                modifier = Modifier.testTag("migration_import_clip_count"),
            )
            if (preview.schemaVersion >= MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION) {
                Text(
                    "词汇分组 ${preview.summary.vocabularyGroups} 个",
                    modifier = Modifier.testTag("migration_import_vocabulary_group_count"),
                )
                Text(
                    "分组词条 ${preview.summary.vocabularyMemberships} 条",
                    modifier = Modifier.testTag("migration_import_vocabulary_membership_count"),
                )
                Text(
                    "导入词典词条 ${preview.summary.vocabularyEntries} 个",
                    modifier = Modifier.testTag("migration_import_vocabulary_entry_count"),
                )
                Text(
                    "学习偏好 ${preview.summary.studyPreferences} 条",
                    modifier = Modifier.testTag("migration_import_study_preference_count"),
                )
            }
            Text(
                text = "已核对备份内容；音频文件也已检查。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_import_verified"),
            )
            preview.conflicts.forEachIndexed { index, conflict ->
                Text(
                    text = conflict.kind.learnerSummary(conflict.blocking),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conflict.blocking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .testTag("migration_import_conflict_$index"),
                )
            }
            if (preview.occurrenceAssignments.isNotEmpty()) {
                Text(
                    text = "歌词关联冲突 ${preview.occurrenceAssignments.size} 处：" +
                        "同一句歌词的同一处与本机关联不同。默认保留本机，也可以明确采用备份。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("migration_occurrence_assignment_summary"),
                )
                preview.occurrenceAssignments.forEachIndexed { index, assignment ->
                    val label = assignment.position.label()
                    val choice = occurrenceChoices[label] ?: assignment.defaultChoice
                    Text(
                        text = assignment.describe(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .testTag("migration_occurrence_assignment_$index"),
                    )
                    if (assignment.clipCount > 0) {
                        Text(
                            text = "精听片段 ${assignment.clipCount} 条：合并后仍是一处歌词位置，" +
                                "保留原区间。",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("migration_occurrence_clip_$index"),
                        )
                    }
                    OccurrenceChoiceRow(
                        selected = choice == MigrationOccurrenceChoice.KEEP_LOCAL,
                        title = "保留本机（默认）",
                        detail = assignment.localLexemeLabel +
                            if (assignment.localManuallyAssigned) " · 已手动选择" else " · 本机关联",
                        modifier = Modifier.testTag("migration_occurrence_keep_$index"),
                        onClick = {
                            occurrenceChoices[label] = MigrationOccurrenceChoice.KEEP_LOCAL
                        },
                    )
                    OccurrenceChoiceRow(
                        selected = choice == MigrationOccurrenceChoice.USE_BACKUP,
                        title = "采用备份",
                        detail = assignment.backupLexemeLabel + " · 旧备份",
                        modifier = Modifier.testTag("migration_occurrence_backup_$index"),
                        onClick = {
                            occurrenceChoices[label] = MigrationOccurrenceChoice.USE_BACKUP
                        },
                    )
                }
            }
            if (preview.relinkCount > 0) {
                Text(
                    text = "${preview.relinkCount} 首歌曲需要重新选择音频才能播放。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("migration_import_audio_relink_summary"),
                )
            }
            val media = preview.pronunciationMedia
            if (media.personalRecordings > 0 || media.packCount > 0 || media.packRecordings > 0) {
                Text(
                    text = "个人发音 ${media.personalRecordings} 个 · 发音包 ${media.packCount} 个" +
                        if (media.packRecordings > 0) " · 包内录音 ${media.packRecordings} 条" else "",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("migration_import_pronunciation_summary"),
                )
            }
            if (media.hasMissingMedia) {
                Text(
                    text = media.reimportGuidance(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("migration_import_missing_media_guidance")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            TextButton(
                onClick = { diagnosticsExpanded = !diagnosticsExpanded },
                modifier = Modifier.testTag("migration_import_diagnostics_toggle"),
            ) { Text(if (diagnosticsExpanded) "收起备份诊断信息" else "备份诊断信息") }
            if (diagnosticsExpanded) {
                Column(
                    modifier = Modifier.testTag("migration_import_package_diagnostics"),
                ) {
                    Text("备份版本：${preview.appVersionName}")
                    Text("数据格式编号：${preview.schemaVersion}")
                    preview.conflicts.forEach { conflict ->
                        Text("${conflict.kind.name} · ${conflict.identity} · ${conflict.detail}")
                    }
                    preview.audio.forEach { audio ->
                        val packagePath = audio.entryName?.let { " · 文件位置 $it" }.orEmpty()
                        val reason = audio.reason?.let { " · $it" }.orEmpty()
                        Text("歌曲标识 ${audio.trackUuid}$packagePath$reason")
                    }
                }
            }

            Row {
                Button(
                    onClick = {
                        controller.confirm(MigrationImportMode.MERGE, occurrenceChoices.toMap())
                    },
                    enabled = !preview.isBlocked && state.phase == MigrationImportPhase.READY,
                    modifier = Modifier.testTag("migration_import_merge"),
                ) { Text("合并导入") }
                Button(
                    onClick = {
                        controller.confirm(MigrationImportMode.REPLACE, occurrenceChoices.toMap())
                    },
                    enabled = !preview.isBlocked && state.phase == MigrationImportPhase.READY,
                    modifier = Modifier.padding(start = 8.dp).testTag("migration_import_replace"),
                ) { Text("替换导入") }
                TextButton(
                    onClick = { controller.cancel() },
                    modifier = Modifier.testTag("migration_import_cancel"),
                ) { Text("取消") }
            }
            if (preview.isBlocked) {
                Text(
                    text = "有重复内容无法自动合并，请取消导入并先解决重复项。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("migration_import_blocked")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        if (state.failure != null) {
            Text(
                text = "导入失败：${state.failure}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("migration_import_failure")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.canRetry) {
            TextButton(
                onClick = { controller.retry() },
                modifier = Modifier.testTag("migration_import_retry"),
            ) { Text("重试导入") }
        }
        if (state.phase == MigrationImportPhase.CANCELLED) {
            Text(
                text = "已取消导入，本机数据未发生变化。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_import_cancelled")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        state.result?.let { result ->
            val assignmentNote = if (result.keptLocalAssignments + result.adoptedBackupAssignments > 0) {
                "歌词关联保留本机 ${result.keptLocalAssignments} 处、" +
                    "采用备份 ${result.adoptedBackupAssignments} 处。"
            } else {
                ""
            }
            Text(
                text = "${result.mode.label}完成：新增歌曲 ${result.insertedTracks} 首，" +
                    "保留 ${result.keptTracks} 首；需要重新关联 ${result.relinkTracks} 首。" +
                    assignmentNote,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_import_success")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** One of the two choices for a conflicting lyric position; local is the default. */
@Composable
private fun OccurrenceChoiceRow(
    selected: Boolean,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun MigrationImportConflictKind.learnerSummary(blocking: Boolean): String = when (this) {
    MigrationImportConflictKind.DUPLICATE_ID_IN_PACKAGE ->
        "备份中有重复内容，无法继续导入。"
    MigrationImportConflictKind.TRACK_UUID_EXISTS ->
        "本机已有这首歌曲；选择合并或替换来决定如何处理。"
    MigrationImportConflictKind.TRACK_FINGERPRINT_COLLISION ->
        "发现内容相同但来源不同的歌曲，无法自动合并。"
    MigrationImportConflictKind.LEXEME_UUID_EXISTS ->
        "本机已有这个词条；选择合并或替换来决定如何处理。"
    MigrationImportConflictKind.LEXEME_HEAD_FORM_COLLISION ->
        "本机已有词形相同的词条，无法自动合并。"
    MigrationImportConflictKind.RECOGNITION_DEFAULT_CONFLICT ->
        "备份词条声明为识别默认，但本机该词头已有默认词条；合并时保留本机选择。"
    MigrationImportConflictKind.REVIEW_STATE_EXISTS ->
        "本机已有部分词条的复习进度；按所选方式处理。"
    MigrationImportConflictKind.REVIEW_EVENT_EXISTS ->
        "备份中包含本机已有的复习记录。"
    MigrationImportConflictKind.GRAMMAR_PACK_EXISTS ->
        "本机已有部分歌曲的语法提示资料。"
    MigrationImportConflictKind.USER_CONTENT_EXISTS ->
        "本机已有部分词条的笔记或释义修正。"
    MigrationImportConflictKind.PRACTICE_CLIP_EXISTS ->
        "本机已有相同标识的练习片段；按所选方式处理。"
    MigrationImportConflictKind.LYRIC_VERSION_EXISTS ->
        "本机已有相同内容的歌词版本，不会重复添加。"
    MigrationImportConflictKind.LYRIC_VERSION_FOREIGN_OWNER ->
        "歌词版本的标识已属于另一首歌曲，无法合并。"
    MigrationImportConflictKind.LYRIC_VERSION_CONTENT_CONFLICT ->
        "相同歌词版本标识下的原文或歌词与本机不一致，无法合并。"
    MigrationImportConflictKind.LYRIC_VERSION_FINGERPRINT_COLLISION ->
        "歌词版本的指纹相同但内容不同，无法合并。"
    MigrationImportConflictKind.LEXEME_IDENTITY_CONFLICT ->
        "词条标识在本机对应不同的语言或词形，无法合并。"
    MigrationImportConflictKind.PRACTICE_CLIP_CONTENT_CONFLICT ->
        "练习片段标识与本机已有内容冲突，无法合并。"
    MigrationImportConflictKind.PRACTICE_CLIP_LIVE_LINK_CHANGED ->
        "练习片段快照相同但本机关联词条不同，将保留本机关联。"
    MigrationImportConflictKind.OCCURRENCE_RANGE_COLLISION ->
        "本机同一歌词位置存在旧版重复记录，会保留并报告，不会合并成普通关联。"
    MigrationImportConflictKind.OCCURRENCE_ASSIGNMENT_CONFLICT ->
        "备份与本机给同一处歌词关联了不同词条；默认保留本机关联，也可以明确改用备份关联。"
    MigrationImportConflictKind.RESTORE_VERSION_NOT_SUPPORTED ->
        "此备份版本包含词汇与学习设置，当前版本尚不能还原；请取消导入并更新应用后重试。"
}.let { summary ->
    if (blocking) "$summary 请先处理冲突。" else summary
}
