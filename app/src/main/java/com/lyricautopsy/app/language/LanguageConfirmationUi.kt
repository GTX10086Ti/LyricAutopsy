package com.lyricautopsy.app.language

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.StudySectionCard
import kotlin.math.roundToInt

/**
 * Pre-save language confirmation. Detection is only a suggestion: saving stays
 * blocked until [confirmed] is true, and [confirmed] is only set by an explicit
 * user action (tapping a language chip or the confirm button). A preselected
 * high-confidence result is therefore still just a suggestion.
 */
@Composable
fun LanguageConfirmationSection(
    detection: TrackLanguageDetection,
    selectedLanguage: SupportedLanguage?,
    isMixedLanguage: Boolean,
    confirmed: Boolean,
    onSelectLanguage: (SupportedLanguage) -> Unit,
    onMixedLanguageChange: (Boolean) -> Unit,
    onConfirmLanguage: () -> Unit,
    interactionEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    StudySectionCard(
        modifier = modifier.testTag("language_confirmation_section"),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "语言确认",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = detectionSummary(detection),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("language_detection_summary"),
            )
            Text(
                text = "置信度：${(detection.confidence * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("language_confidence"),
            )
            Text(
                text = scriptSummary(detection.scriptBreakdown),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("language_script_breakdown"),
            )
            if (detection.isMixed || lineLanguageSummary(detection) != null) {
                Text(
                    text = "检测到混合语言：" + (lineLanguageSummary(detection) ?: "存在不同语言的行"),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("language_mixed_detection"),
                )
            }
            if (detection.needsManualConfirmation) {
                Text(
                    text = "检测置信度不足，请手动选择英语或日语。",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("language_manual_required"),
                )
            }
            if (!confirmed) {
                Text(
                    text = suggestionPrompt(detection),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("language_suggestion"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SupportedLanguage.entries.forEach { language ->
                    FilterChip(
                        selected = selectedLanguage == language,
                        onClick = { if (interactionEnabled) onSelectLanguage(language) },
                        enabled = interactionEnabled,
                        label = { Text("${language.displayName} ${language.englishName}") },
                        modifier = Modifier.testTag("select_language_${language.tag}"),
                    )
                }
            }
            if (!confirmed) {
                PrimaryStudyButton(
                    onClick = onConfirmLanguage,
                    enabled = interactionEnabled && selectedLanguage != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("confirm_language"),
                ) {
                    Text("确认语言")
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = isMixedLanguage,
                        enabled = interactionEnabled,
                        onValueChange = {
                            if (interactionEnabled) onMixedLanguageChange(it)
                        },
                    )
                    .testTag("mixed_language_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(checked = isMixedLanguage, onCheckedChange = null)
                Text(
                    text = "标记为混合语言歌曲（逐行语言可能不同）",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (confirmed) {
                Text(
                    text = confirmationStatus(selectedLanguage, isMixedLanguage, confirmed),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("language_confirmation_status"),
                )
            }
        }
    }
}

internal fun detectionSummary(detection: TrackLanguageDetection): String {
    val language = detection.primaryLanguage
        ?: return "检测：未能确定语言（置信度 ${(detection.confidence * 100).roundToInt()}%）"
    return "检测：${language.displayName}（置信度 ${(detection.confidence * 100).roundToInt()}%）"
}

/** Detection is a suggestion only; the user must confirm it before saving. */
internal fun suggestionPrompt(detection: TrackLanguageDetection): String {
    val language = detection.primaryLanguage
        ?: return "建议：未能确定语言，请手动选择英语或日语后确认。"
    return "建议：${language.displayName}（置信度 ${(detection.confidence * 100).roundToInt()}%）"
}

internal fun scriptSummary(breakdown: ScriptBreakdown): String =
    "字符统计：拉丁 ${breakdown.latin} · 假名 ${breakdown.kana} · 汉字 ${breakdown.han} · 其他 ${breakdown.other}"

internal fun lineLanguageSummary(detection: TrackLanguageDetection): String? {
    if (detection.lines.isEmpty()) return null
    val englishLines = detection.lines.count { it.lineLanguage == SupportedLanguage.ENGLISH }
    val japaneseLines = detection.lines.count { it.lineLanguage == SupportedLanguage.JAPANESE }
    return when {
        englishLines > 0 && japaneseLines > 0 ->
            "英语行 $englishLines / 日语行 $japaneseLines"
        else -> null
    }
}

internal fun confirmationStatus(
    selectedLanguage: SupportedLanguage?,
    isMixedLanguage: Boolean,
    confirmed: Boolean,
): String {
    if (selectedLanguage == null) {
        return "语言尚未确认：请选择英语或日语后再保存。"
    }
    if (!confirmed) {
        return "语言尚未确认：已选择${selectedLanguage.displayName}，请点击「确认语言」后再保存。"
    }
    val suffix = if (isMixedLanguage) " · 混合语言" else ""
    return "已确认语言：${selectedLanguage.displayName}（${selectedLanguage.tag}）$suffix"
}
