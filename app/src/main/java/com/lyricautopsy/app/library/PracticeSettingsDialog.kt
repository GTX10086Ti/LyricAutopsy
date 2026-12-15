package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

private fun formatStepSeconds(ms: Long): String = when {
    ms % 1_000L == 0L -> "${ms / 1_000L} 秒"
    ms % 100L == 0L -> "0.${ms / 100L} 秒"
    else -> "0.0${ms / 10L} 秒"
}

/** Short label used on the inline nudge buttons, e.g. `0.05s` or `1s`. */
internal fun formatPracticeStep(ms: Long): String = when {
    ms % 1_000L == 0L -> "${ms / 1_000L}s"
    ms % 100L == 0L -> "0.${ms / 100L}s"
    else -> "0.0${ms / 10L}s"
}

/**
 * The shared 精听设置 surface, reachable from the expanded editor and from the
 * song actions. Cards and labels follow the storyboard's settings() markup.
 * Automatic boundary audition is exposed here so a learner can edit quietly;
 * Ticket 06 adds the shared playback speed and repeat-count choices; ticket 07
 * adds the 跟读留白 gap.
 */
@Composable
internal fun PracticeSettingsDialog(
    preferences: PracticePreferences,
    onChangeLayout: (PracticeLayout) -> Unit,
    onChangeDragStep: (Long) -> Unit,
    onChangeNudgeStep: (Long) -> Unit,
    onChangeAutoAudition: (Boolean) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onChangeRepeatCount: (Int) -> Unit,
    onChangeGapMs: (Long) -> Unit,
    onReset: () -> Unit,
    onApplyPreferences: (PracticePreferences) -> Unit,
    onBeforeLayoutApply: (PracticeLayout) -> Unit = {},
    onDismiss: () -> Unit,
    preferencesTransfer: PracticePreferencesTransfer? = null,
) {
    if (preferencesTransfer == null) {
        PracticeSettingsDialogContent(
            preferences = preferences,
            onChangeLayout = onChangeLayout,
            onChangeDragStep = onChangeDragStep,
            onChangeNudgeStep = onChangeNudgeStep,
            onChangeAutoAudition = onChangeAutoAudition,
            onChangeSpeed = onChangeSpeed,
            onChangeRepeatCount = onChangeRepeatCount,
            onChangeGapMs = onChangeGapMs,
            onReset = onReset,
            onApplyPreferences = onApplyPreferences,
            onBeforeLayoutApply = onBeforeLayoutApply,
            onDismiss = onDismiss,
            transfer = rememberPracticePreferencesTransfer(),
        )
    } else {
        PracticeSettingsDialogContent(
            preferences = preferences,
            onChangeLayout = onChangeLayout,
            onChangeDragStep = onChangeDragStep,
            onChangeNudgeStep = onChangeNudgeStep,
            onChangeAutoAudition = onChangeAutoAudition,
            onChangeSpeed = onChangeSpeed,
            onChangeRepeatCount = onChangeRepeatCount,
            onChangeGapMs = onChangeGapMs,
            onReset = onReset,
            onApplyPreferences = onApplyPreferences,
            onBeforeLayoutApply = onBeforeLayoutApply,
            onDismiss = onDismiss,
            transfer = preferencesTransfer,
        )
    }
}

@Composable
private fun PracticeSettingsDialogContent(
    preferences: PracticePreferences,
    onChangeLayout: (PracticeLayout) -> Unit,
    onChangeDragStep: (Long) -> Unit,
    onChangeNudgeStep: (Long) -> Unit,
    onChangeAutoAudition: (Boolean) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onChangeRepeatCount: (Int) -> Unit,
    onChangeGapMs: (Long) -> Unit,
    onReset: () -> Unit,
    onApplyPreferences: (PracticePreferences) -> Unit,
    onBeforeLayoutApply: (PracticeLayout) -> Unit,
    onDismiss: () -> Unit,
    transfer: PracticePreferencesTransfer,
) {
    var transferStatus by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("practice_settings_dialog"),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "精听设置",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("practice_settings_close"),
                    ) { Text("关闭") }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "练习布局",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "所有歌曲和复习共用同一选择；切换不会开始播放或保存片段。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        PracticeLayoutSelector(
                            current = preferences.layout,
                            onSelect = onChangeLayout,
                            tagPrefix = "practice_settings_layout",
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "选区调节",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        StepChoices(
                            label = "拖动步长",
                            values = PracticePreferences.DRAG_STEP_CHOICES,
                            selected = preferences.dragStepMs,
                            tagPrefix = "practice_settings_drag_",
                            onSelect = onChangeDragStep,
                        )
                        StepChoices(
                            label = "按钮步长",
                            values = PracticePreferences.NUDGE_STEP_CHOICES,
                            selected = preferences.nudgeStepMs,
                            tagPrefix = "practice_settings_fine_",
                            onSelect = onChangeNudgeStep,
                        )
                        Text(
                            text = "以调整前的时间为基准，保留毫秒部分。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "播放与跟读",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        ChoiceChips(
                            label = "练习速度",
                            values = PracticePreferences.SPEED_CHOICES,
                            selected = preferences.speed,
                            tagPrefix = "practice_settings_speed_",
                            labelOf = { "${formatPracticeSpeed(it)}×" },
                            onSelect = onChangeSpeed,
                            tagOf = { formatPracticeSpeed(it) },
                        )
                        ChoiceChips(
                            label = "循环次数",
                            values = PracticePreferences.REPEAT_COUNT_CHOICES,
                            selected = preferences.repeatCount,
                            tagPrefix = "practice_settings_count_",
                            labelOf = {
                                if (it == 0) "无限循环" else "$it 次"
                            },
                            onSelect = onChangeRepeatCount,
                        )
                        ChoiceChips(
                            label = "跟读留白",
                            values = PracticePreferences.GAP_CHOICES,
                            selected = preferences.gapMs,
                            tagPrefix = "practice_settings_gap_",
                            labelOf = { formatPracticeGap(it) },
                            onSelect = onChangeGapMs,
                        )
                    }
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "全局偏好",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                            TextButton(
                                onClick = onReset,
                                modifier = Modifier.testTag("practice_settings_reset"),
                            ) { Text("恢复默认") }
                        }
                        Text(
                            text = "修改即时生效，重启后同样保留。重置只恢复偏好，不改片段与选区。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    transfer.source.pick { read ->
                                        when (read) {
                                            PracticePreferencesFileRead.Cancelled ->
                                                transferStatus = "已取消导入；所有偏好未改动。"
                                            is PracticePreferencesFileRead.Unreadable ->
                                                transferStatus = "${read.reason}；偏好未改动。"
                                            is PracticePreferencesFileRead.Text ->
                                                when (
                                                    val decoded = decodePracticePreferences(
                                                        read.json,
                                                        currentLayout = preferences.layout,
                                                    )
                                                ) {
                                                    is PracticePreferencesDecode.Rejected ->
                                                        transferStatus = "${decoded.reason}偏好未改动。"
                                                    is PracticePreferencesDecode.Valid -> {
                                                        val imported = decoded.preferences
                                                        if (imported.layout != preferences.layout) {
                                                            onBeforeLayoutApply(imported.layout)
                                                        }
                                                        onApplyPreferences(imported)
                                                        transferStatus = "已导入设置；歌词、片段与学习数据未改动。"
                                                    }
                                                }
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("practice_settings_import"),
                            ) { Text("导入设置") }
                            TextButton(
                                onClick = {
                                    transfer.destination.write(
                                        encodePracticePreferences(preferences),
                                    ) { failure ->
                                        transferStatus = failure?.let { "$it；偏好未改动。" }
                                            ?: "已导出设置；文件仅包含偏好。"
                                    }
                                },
                                modifier = Modifier.testTag("practice_settings_export"),
                            ) { Text("导出设置") }
                        }
                        if (transferStatus.isNotBlank()) {
                            Text(
                                text = transferStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("practice_settings_transfer_status"),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "微调后自动试听",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("practice_settings_auto_label"),
                            )
                            Switch(
                                checked = preferences.autoAudition,
                                onCheckedChange = onChangeAutoAudition,
                                modifier = Modifier.testTag("practice_settings_auto"),
                            )
                        }
                    }
                }

            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("practice_settings_done"),
        ) { Text("回到精听") }
        }
    }
}

@Composable
private fun StepChoices(
    label: String,
    values: List<Long>,
    selected: Long,
    tagPrefix: String,
    onSelect: (Long) -> Unit,
) {
    ChoiceChips(
        label = label,
        values = values,
        selected = selected,
        tagPrefix = tagPrefix,
        labelOf = { formatStepSeconds(it) },
        onSelect = onSelect,
    )
}

@Composable
private fun <T> ChoiceChips(
    label: String,
    values: List<T>,
    selected: T,
    tagPrefix: String,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    tagOf: (T) -> String = { it.toString() },
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { value ->
                FilterChip(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    label = {
                        Text(
                            labelOf(value),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("$tagPrefix${tagOf(value)}"),
                )
            }
        }
    }
}
