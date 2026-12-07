package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * S4 review home: one language at a time by default, mixed review only as an
 * explicit secondary action. Counts and candidate lexemes arrive as Flow from
 * [ReviewRepository]; this composable never touches Room during recomposition.
 */
@Composable
fun ReviewHomeScreen(
    repository: ReviewRepository?,
    modifier: Modifier = Modifier,
) {
    val summariesFlow: Flow<List<ReviewLanguageSummary>> = remember(repository) {
        repository?.observeLanguageSummaries() ?: flowOf(emptyList())
    }
    val entriesFlow: Flow<List<ReviewLexemeEntry>> = remember(repository) {
        repository?.observeLexemeEntries() ?: flowOf(emptyList())
    }
    val summaries by summariesFlow.collectAsState(initial = emptyList())
    val entries by entriesFlow.collectAsState(initial = emptyList())

    // Session queue: created by an explicit click, never rebuilt by a recomposition.
    var queue by rememberSaveable(stateSaver = ReviewQueueStateSaver) {
        mutableStateOf<ReviewQueueState?>(null)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (repository == null) {
            Text(
                text = "复习数据层不可用，词条数量暂无法显示。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("review_data_unavailable"),
            )
        }

        if (queue == null) {
            ReviewHomeCards(
                summaries = summaries,
                onStart = { tag ->
                    queue = ReviewQueueState.fromEntries(
                        entries = entries,
                        mode = ReviewQueueMode.SINGLE,
                        languageTag = tag,
                    )
                },
                onStartMixed = {
                    queue = ReviewQueueState.fromEntries(
                        entries = entries,
                        mode = ReviewQueueMode.MIXED,
                    )
                },
            )
        } else {
            ReviewQueueReady(
                queue = queue!!,
                entries = entries,
                onBack = { queue = null },
            )
        }
    }
}

@Composable
private fun ReviewHomeCards(
    summaries: List<ReviewLanguageSummary>,
    onStart: (String) -> Unit,
    onStartMixed: () -> Unit,
) {
    Text(
        text = "背词",
        style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier.testTag("review_home_title"),
    )
    Text(
        text = "今日复习",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("review_home_section_title"),
    )
    Text(
        text = "默认一次一种语言",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    summaries.forEach { summary ->
        val language = SupportedLanguage.fromTag(summary.tag)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("review_card_${summary.tag}"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${language?.displayName ?: summary.tag} ${summary.tag.uppercase()}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = summary.tag.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "到期 ${summary.due} · 新词 ${summary.newCount}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("review_count_${summary.tag}"),
                )
                Button(
                    onClick = { onStart(summary.tag) },
                    modifier = Modifier.testTag("review_start_${summary.tag}"),
                ) {
                    Text("开始")
                }
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("review_mixed_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "全部语言混合复习",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "主动选择；可能增加语言切换负担。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onStartMixed,
                modifier = Modifier.testTag("review_start_mixed"),
            ) {
                Text("开始混合复习")
            }
        }
    }

    Text(
        text = "全部词条由 T12 提供",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("review_all_lexemes_placeholder"),
    )
    Text(
        text = "到期调度随 T11.7 引入；当前到期数恒为 0。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("review_due_explanation"),
    )
}

@Composable
private fun ReviewQueueReady(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    onBack: () -> Unit,
) {
    val byId = entries.associateBy { it.lexemeId }
    val selected = queue.orderedLexemeIds.mapNotNull(byId::get)
    val label = when (queue.mode) {
        ReviewQueueMode.SINGLE ->
            SupportedLanguage.fromTag(queue.languageTag)?.displayName ?: queue.languageTag ?: "未知语言"
        ReviewQueueMode.MIXED -> "混合"
    }
    val breakdown = if (queue.mode == ReviewQueueMode.MIXED) {
        val counts = SupportedLanguage.entries.joinToString(" · ") { language ->
            "${language.displayName} ${selected.count { entry -> entry.languageTag == language.tag }}"
        }
        "（$counts）"
    } else {
        ""
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "背词",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("review_home_title"),
        )
        Text(
            text = "队列已生成：$label · ${queue.remaining.size} 个词条$breakdown",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("review_queue_ready"),
        )
        Text(
            text = "判断页与词条详情由 T11.2–T11.5 提供。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(
            onClick = onBack,
            modifier = Modifier.testTag("review_queue_back"),
        ) {
            Text("返回复习首页")
        }
    }
}

/** Persists the session queue through process recreation without a nav graph. */
private val ReviewQueueStateSaver = listSaver<ReviewQueueState?, Any>(
    save = { state ->
        if (state == null) {
            emptyList()
        } else {
            listOf(
                state.languageTag ?: "",
                state.mode.name,
                state.orderedLexemeIds,
                state.completedIds.toList(),
            )
        }
    },
    restore = { slots ->
        runCatching {
            if (slots.size < 4) return@runCatching null
            ReviewQueueState(
                languageTag = (slots[0] as? String)?.takeIf { it.isNotBlank() },
                mode = ReviewQueueMode.valueOf(slots[1] as? String ?: return@runCatching null),
                orderedLexemeIds = (slots[2] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toLong() }
                    .orEmpty(),
                completedIds = (slots[3] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toLong() }
                    ?.toSet()
                    .orEmpty(),
            )
        }.getOrNull()
    },
)
