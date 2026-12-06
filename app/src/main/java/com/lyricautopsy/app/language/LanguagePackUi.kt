package com.lyricautopsy.app.language

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackEntity
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Read-only language pack status. Installation state is always written out as
 * text (未安装 / 已安装) so a missing pack is never conveyed by color alone.
 *
 * An empty list is an explicit state, not a spinner: it means the descriptors
 * are not seeded yet or reading them failed, so the catalog placeholders are
 * rendered with an uninitialized label instead of an open-ended "加载中…".
 */
@Composable
fun LanguagePackSection(
    packs: List<LanguagePackEntity>,
    modifier: Modifier = Modifier,
) {
    val isUninitialized = packs.isEmpty()
    val visiblePacks = if (isUninitialized) LanguagePackCatalog.descriptors(0L) else packs
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("language_pack_section"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "语言包",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "英语与日语均为内置核心包（本地规则与核心词表）；未安装的语言包会明确显示状态。",
                style = MaterialTheme.typography.bodySmall,
            )
            if (isUninitialized) {
                Text(
                    text = "语言包状态尚未初始化或读取失败，以下为内置描述。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("language_pack_uninitialized"),
                )
            }
            visiblePacks.forEach { pack ->
                LanguagePackCard(pack = pack, uninitialized = isUninitialized)
            }
        }
    }
}

@Composable
private fun LanguagePackCard(
    pack: LanguagePackEntity,
    uninitialized: Boolean,
) {
    val language = SupportedLanguage.fromTag(pack.language)
    val name = language?.displayName ?: pack.language
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("language_pack_${pack.language}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "语言：$name（${pack.language}）",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("language_pack_${pack.language}_language"),
            )
            Text(
                text = "版本：${pack.version}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("language_pack_${pack.language}_version"),
            )
            Text(
                text = "体积：约 ${formatByteSize(pack.sizeBytes)}" +
                    "（${LanguagePackCatalog.sizeNote(pack.version)}；${pack.sizeBytes} 字节）",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("language_pack_${pack.language}_size"),
            )
            Text(
                text = "许可证：${pack.license}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("language_pack_${pack.language}_license"),
            )
            Text(
                text = "安装状态：${installationLabel(pack.installationState, uninitialized)}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("language_pack_${pack.language}_state"),
            )
        }
    }
}

internal fun installationLabel(value: String, uninitialized: Boolean = false): String =
    when (LanguagePackInstallationState.fromStorageKey(value)) {
        // The English core pack ships inside the app, so it is installed even
        // while the descriptor row itself has not been read/seeded yet.
        LanguagePackInstallationState.INSTALLED ->
            if (uninitialized) "已安装（内置核心包；数据库状态尚未初始化）" else "已安装"
        LanguagePackInstallationState.MISSING ->
            if (uninitialized) "未安装（尚未初始化或状态读取失败）" else "未安装（暂无词典资产）"
        null -> "未知状态：$value"
    }
