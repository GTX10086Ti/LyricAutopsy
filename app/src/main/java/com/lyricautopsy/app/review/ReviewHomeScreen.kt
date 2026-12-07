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
import java.util.Locale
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
    // Test seam: production always starts from a null (no) session queue, but a
    // restored process may come back with a saved queue while entries reload.
    initialQueue: ReviewQueueState? = null,
) {
    val summariesFlow: Flow<List<ReviewLanguageSummary>> = remember(repository) {
        repository?.observeLanguageSummaries() ?: flowOf(emptyList())
    }
    val entriesFlow: Flow<List<ReviewLexemeEntry>> = remember(repository) {
        repository?.observeLexemeEntries() ?: flowOf(emptyList())
    }
    val summaries by summariesFlow.collectAsState(initial = emptyList())
    // Null until entries actually arrive. The session queue is restored
    // synchronously from saved state while this Flow comes back asynchronously,
    // so "not loaded yet" must never look like "nothing left to review".
    // The cast only pins the state type: a bare `null` would infer `Nothing?`.
    val entries: List<ReviewLexemeEntry>? by
        entriesFlow.collectAsState(initial = null as List<ReviewLexemeEntry>?)

    // Session: created by an explicit click, never rebuilt by a recomposition.
    // T11.3 holds the stage and the provisional rating here instead of a bare
    // queue, so recall → detail survives process recreation without a nav graph.
    var session by rememberSaveable(stateSaver = ReviewSessionStateSaver) {
        mutableStateOf(initialQueue?.let { ReviewSessionState(it) })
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

        val current = session
        if (current == null) {
            ReviewHomeCards(
                summaries = summaries,
                entriesReady = entries != null,
                onStart = start@{ tag ->
                    // The buttons are disabled until entries arrive; the guard
                    // keeps a queue from being frozen over a half-loaded list.
                    val available = entries ?: return@start
                    session = ReviewSessionState(
                        ReviewQueueState.fromEntries(
                            entries = available,
                            mode = ReviewQueueMode.SINGLE,
                            languageTag = tag,
                        ),
                    )
                },
                onStartMixed = mixed@{
                    val available = entries ?: return@mixed
                    session = ReviewSessionState(
                        ReviewQueueState.fromEntries(
                            entries = available,
                            mode = ReviewQueueMode.MIXED,
                        ),
                    )
                },
            )
        } else {
            val loadedEntries = entries
            if (loadedEntries == null) {
                Text(
                    text = "正在加载词条…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag("review_recall_loading"),
                )
            } else if (current.showsDetail) {
                // showsDetail pins both the judgement and the lexeme it was made
                // on; the detail then resolves that exact id instead of asking
                // the queue again, so a re-emitted entry list cannot swap the
                // word under the rating.
                ReviewDetailScreen(
                    queue = current.queue,
                    entries = loadedEntries,
                    rating = current.provisionalRating!!,
                    lexemeId = current.currentLexemeId!!,
                    onExit = { session = null },
                    // Read the session again instead of reusing `current`: a
                    // re-rating only re-writes the provisional value, so the
                    // stage, the bound lexeme and the queue stay as they are.
                    onRerate = { rating -> session = session?.rerate(rating) },
                )
            } else {
                // A detail stage missing the rating or the bound lexeme is not
                // reachable through selectRating; falling back to recall keeps
                // such a restored state usable instead of blank.
                ReviewRecallScreen(
                    queue = current.queue,
                    entries = loadedEntries,
                    onExit = { session = null },
                    // Read the session again instead of reusing `current`: the
                    // composition-time value may already be stale.
                    onSelectRating = { rating, lexemeId ->
                        session = session?.selectRating(rating, lexemeId)
                    },
                )
            }
        }
    }
}

@Composable
private fun ReviewHomeCards(
    summaries: List<ReviewLanguageSummary>,
    entriesReady: Boolean,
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
    if (!entriesReady) {
        Text(
            text = "正在加载词条…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_entries_loading"),
        )
    }

    summaries.forEach { summary ->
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
                        text = languageBadgeLabel(summary.tag),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = summary.tag.uppercase(Locale.ROOT),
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
                    enabled = entriesReady,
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
                enabled = entriesReady,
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

/**
 * Persists the session (queue, stage, provisional rating, bound lexeme) through
 * process recreation without a nav graph.
 *
 * Anything suspicious restores as `null` (back to the review home) rather than
 * half a session: an older 4/6-slot queue, an unknown mode/stage/rating name, or
 * a detail stage whose provisional rating or bound lexeme id went missing. A
 * detail stage missing either half is downgraded to recall (the restored value
 * of both stays null), so a restored session can never show a judgement that
 * belongs to no word — or a word that was never judged.
 */
private val ReviewSessionStateSaver = listSaver<ReviewSessionState?, Any>(
    save = { state ->
        if (state == null) {
            emptyList()
        } else {
            listOf(
                state.queue.languageTag ?: "",
                state.queue.mode.name,
                state.queue.orderedLexemeIds,
                state.queue.completedIds.toList(),
                state.stage.name,
                state.provisionalRating?.name ?: "",
                state.currentLexemeId?.toString() ?: "",
            )
        }
    },
    restore = { slots ->
        runCatching {
            if (slots.size < 7) return@runCatching null
            val rating = (slots[5] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { ReviewRating.valueOf(it) }
            val lexemeId = (slots[6] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.toLongOrNull()
            val stage = ReviewStage.valueOf(
                slots[4] as? String ?: return@runCatching null,
            )
            val detailReady = rating != null && lexemeId != null
            val restoredStage = if (stage == ReviewStage.DETAIL && !detailReady) {
                ReviewStage.RECALL
            } else {
                stage
            }
            val keepsDetail = restoredStage == ReviewStage.DETAIL
            ReviewSessionState(
                queue = ReviewQueueState(
                    languageTag = (slots[0] as? String)?.takeIf { it.isNotBlank() },
                    mode = ReviewQueueMode.valueOf(slots[1] as? String ?: return@runCatching null),
                    orderedLexemeIds = (slots[2] as? List<*>)
                        ?.mapNotNull { (it as? Number)?.toLong() }
                        .orEmpty(),
                    completedIds = (slots[3] as? List<*>)
                        ?.mapNotNull { (it as? Number)?.toLong() }
                        ?.toSet()
                        .orEmpty(),
                ),
                stage = restoredStage,
                provisionalRating = if (keepsDetail) rating else null,
                currentLexemeId = if (keepsDetail) lexemeId else null,
            )
        }.getOrNull()
    },
)
