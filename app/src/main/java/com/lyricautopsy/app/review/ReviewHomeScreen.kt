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
import androidx.compose.runtime.LaunchedEffect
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
    // T11.6 seam: every confirmed judgement is handed to the caller here, which
    // is where the app appends the Review Event. The default records nothing so
    // the screen stays usable without a database (tests, previews); wiring it
    // does not change the state machine below.
    onFinalResult: (ReviewFinalResult) -> Unit = {},
    // Called when a fresh round starts, so the caller can drop a stale
    // "not recorded" notice from the previous round.
    onRoundStart: () -> Unit = {},
) {
    // The instant the "due" count is computed at. Held per home visit rather than
    // per process: a `dueAt` can pass while the home stays composed, and a Flow
    // created once would keep asking about the old instant for its whole life.
    // Plain `remember`, not `rememberSaveable`: a restored stale instant is
    // exactly the bug this exists to avoid.
    var dueReferenceTime by remember { mutableStateOf(System.currentTimeMillis()) }
    val summariesFlow: Flow<List<ReviewLanguageSummary>> = remember(
        repository,
        dueReferenceTime,
    ) {
        repository?.observeLanguageSummaries(dueReferenceTime) ?: flowOf(emptyList())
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
    // Set only when "下一词" left no renderable card (T11.5): the spec returns to
    // the review home on completion, so the finished state is a notice here
    // instead of a separate screen. Saving it keeps the notice across
    // recreation, and starting a new round clears it.
    var completionNotice by rememberSaveable { mutableStateOf(false) }

    // Re-reads the wall clock when the user comes back to the home, so a lexeme
    // whose `dueAt` passed during the round counts as due again. Only on a
    // *return*: the first composition already took the clock above, and
    // rewriting it there would recreate the Flow (blanking the counts for a
    // frame) without changing any number.
    var wasInSession by remember { mutableStateOf(false) }
    LaunchedEffect(session == null) {
        if (session != null) {
            wasInSession = true
        } else if (wasInSession) {
            wasInSession = false
            dueReferenceTime = System.currentTimeMillis()
        }
    }

    // Confirms the current judgement and moves on. The only path that produces a
    // final result: Next continues with the next lexeme's recall state,
    // Completed drops the session and shows the completion notice on the home.
    // A detail that is not renderable (or an already-advanced session) yields
    // null, which leaves the state untouched instead of faking an advance.
    //
    // Completion is decided by "is there a card to render", not by "is the
    // queue's id list empty": a queue restored over a rebuilt database keeps ids
    // the current entries no longer have, so `remaining` can stay non-empty
    // while nothing is renderable. Trusting `remaining` there would hand the
    // user an empty recall page instead of the completion notice.
    fun handleAdvance() {
        val loaded = entries
        when (val advanced = session?.advance()) {
            is ReviewAdvance.Next -> {
                onFinalResult(advanced.result)
                when {
                    // Entries are still in flight: the recall stage shows its
                    // loading state, so completion cannot be judged yet.
                    loaded == null -> session = advanced.session
                    recallCardOf(advanced.session.queue, loaded) == null -> {
                        session = null
                        completionNotice = true
                    }
                    else -> session = advanced.session
                }
            }
            is ReviewAdvance.Completed -> {
                onFinalResult(advanced.result)
                session = null
                completionNotice = true
            }
            null -> Unit
        }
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
                completionNotice = completionNotice,
                onStart = start@{ tag ->
                    // The buttons are disabled until entries arrive; the guard
                    // keeps a queue from being frozen over a half-loaded list.
                    val available = entries ?: return@start
                    completionNotice = false
                    onRoundStart()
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
                    completionNotice = false
                    onRoundStart()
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
                    // The only path to a final result (T11.5); "退出" above is
                    // not it and records nothing.
                    onNext = ::handleAdvance,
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

/** Shown on the review home after the last lexeme of a round was advanced. */
const val COMPLETION_NOTICE = "本轮复习完成"

/** Test tag of [COMPLETION_NOTICE] on the review home. */
const val COMPLETION_NOTICE_TEST_TAG = "review_completion_notice"

@Composable
private fun ReviewHomeCards(
    summaries: List<ReviewLanguageSummary>,
    entriesReady: Boolean,
    completionNotice: Boolean,
    onStart: (String) -> Unit,
    onStartMixed: () -> Unit,
) {
    Text(
        text = "背词",
        style = MaterialTheme.typography.headlineMedium,
        modifier = Modifier.testTag("review_home_title"),
    )
    // Completion (T11.5): the queue ran out on "下一词", so the user is back on
    // the home with an explicit statement that this round is done. It is a
    // notice, not a separate screen, and starting a round clears it.
    if (completionNotice) {
        Text(
            text = COMPLETION_NOTICE,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(COMPLETION_NOTICE_TEST_TAG),
        )
    }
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
        text = "到期数量按本机复习记录计算；调度策略见 T11.9。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("review_due_explanation"),
    )
}

/**
 * Persists the session (queue, stage, initial and provisional rating, bound
 * lexeme) through process recreation without a nav graph.
 *
 * Anything suspicious restores as `null` (back to the review home) rather than
 * half a session: an older 4/6/7-slot queue, an unknown mode/stage/rating name,
 * a queue whose ids are all already completed, or a detail stage whose initial
 * rating, provisional rating or bound lexeme id went missing. A detail stage
 * missing any of those three is downgraded to recall and all three detail-only
 * values are cleared, so a restored session can
 * never show a judgement that belongs to no word — or a word that was never
 * judged. [ReviewSessionState.initialRating] has its own slot because "next"
 * reports it alongside the final value; reconstructing it from the provisional
 * value would silently erase every re-rating.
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
                state.initialRating?.name ?: "",
            )
        }
    },
    restore = { slots ->
        runCatching {
            if (slots.size < 8) return@runCatching null
            val rating = (slots[5] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { ReviewRating.valueOf(it) }
            val lexemeId = (slots[6] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.toLongOrNull()
            val initial = (slots[7] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { ReviewRating.valueOf(it) }
            val stage = ReviewStage.valueOf(
                slots[4] as? String ?: return@runCatching null,
            )
            val detailReady = rating != null && lexemeId != null && initial != null
            val restoredStage = if (stage == ReviewStage.DETAIL && !detailReady) {
                ReviewStage.RECALL
            } else {
                stage
            }
            val keepsDetail = restoredStage == ReviewStage.DETAIL
            val queue = ReviewQueueState(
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
            // A saved queue whose every id is already completed has nothing left
            // to review: restoring it would show recall's "本轮没有待复习词条"
            // empty state as if a round were still in progress, so restore "no
            // session" (back to the review home) instead. Ids missing from the
            // entries cannot be judged here — the UI decides completion by the
            // renderable card on the next advance.
            if (queue.remaining.isEmpty()) return@runCatching null
            ReviewSessionState(
                queue = queue,
                stage = restoredStage,
                provisionalRating = if (keepsDetail) rating else null,
                currentLexemeId = if (keepsDetail) lexemeId else null,
                initialRating = if (keepsDetail) initial else null,
            )
        }.getOrNull()
    },
)
