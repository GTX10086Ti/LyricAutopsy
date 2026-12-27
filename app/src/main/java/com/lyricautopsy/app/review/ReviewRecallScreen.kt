package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.model.SupportedLanguage
import java.util.Locale

/**
 * The recall card, the only data the recall stage is allowed to reveal.
 *
 * Per the spec ("The recall page shows only the lexeme and language") there is
 * no meaning, reading, IPA, lyric line, grammar hint or context here, and no
 * tag/note summary: this ticket deliberately deviates from the prototype's
 * "用户标注" footer line.
 *
 * [position] is 1-based and counted over the session queue, so a card keeps its
 * slot when an earlier lexeme is completed. [total] counts only the ids the
 * current database still has, so progress can always close.
 */
data class ReviewRecallCard(
    val lexemeId: Long,
    val languageTag: String,
    val normalizedForm: String,
    val position: Int,
    val total: Int,
    /** Ticket 07: learner-written cue of this exact lexeme; never derived from answer data. */
    val recallCue: String? = null,
) {
    /** Persisted tag resolved to the UI label; unknown tags stay as stored. */
    val languageLabel: String
        get() = SupportedLanguage.fromTag(languageTag)?.displayName ?: languageTag

    val badgeLabel: String
        get() = languageBadgeLabel(languageTag)

    val progressLabel: String
        get() = "第 $position / $total 词条"

    /** Explicitly written cue only; a blank cue shows nothing extra before reveal. */
    val cueLabel: String?
        get() = recallCue?.trim()?.takeIf { it.isNotEmpty() }?.let { "区分提示：$it" }

    /** Screen-reader text: the lexeme and its language, nothing else. */
    val contentDescription: String
        get() = "复习词条：$normalizedForm，语言：$languageLabel"
}

/**
 * "英语 EN": the resolved display name plus the uppercase tag.
 *
 * Shared by the home cards and the recall stage so both badges read the same.
 * `Locale.ROOT` keeps the uppercase stable regardless of device locale.
 */
fun languageBadgeLabel(tag: String): String {
    val label = SupportedLanguage.fromTag(tag)?.displayName ?: tag
    return "$label ${tag.uppercase(Locale.ROOT)}"
}

/**
 * Resolves the current recall card from the session queue.
 *
 * The queue is the single source of order and progress; entries only supply the
 * head form and language. Ids missing from [entries] (a saved queue restored
 * over a rebuilt database) are skipped instead of showing a blank card, and
 * they are also left out of the progress denominator: counting them would show
 * "第 2 / 3 词条" on the last card and then jump straight to the empty state.
 * Returns null when nothing is left to review.
 */
fun recallCardOf(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
): ReviewRecallCard? {
    val byId = entries.associateBy { it.lexemeId }
    val present = queue.orderedLexemeIds.filter(byId::containsKey)
    if (present.isEmpty()) return null
    val position = present.indexOfFirst { it !in queue.completedIds }
    if (position < 0) return null
    return cardAt(present, byId, present[position])
}

/**
 * Resolves the card for one *specific* lexeme id.
 *
 * The detail stage must not re-derive "the first not-yet-completed lexeme": a
 * repository emission can change that answer while the detail is open, and the
 * provisional judgement would then be shown — and later recorded by T11.5 —
 * against the wrong word. [present] keeps only ids the current database still
 * has, so progress matches the recall stage; an id that is no longer present
 * (deleted lexeme, stale saved queue) returns null and the stage shows its empty
 * state instead of a blank card.
 */
fun recallCardOf(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    lexemeId: Long,
): ReviewRecallCard? {
    val byId = entries.associateBy { it.lexemeId }
    val present = queue.orderedLexemeIds.filter(byId::containsKey)
    if (lexemeId !in present) return null
    return cardAt(present, byId, lexemeId)
}

/** 1-based slot of [lexemeId] inside the ids the database still has. */
private fun cardAt(
    present: List<Long>,
    byId: Map<Long, ReviewLexemeEntry>,
    lexemeId: Long,
): ReviewRecallCard {
    val entry = byId.getValue(lexemeId)
    return ReviewRecallCard(
        lexemeId = entry.lexemeId,
        languageTag = entry.languageTag,
        normalizedForm = entry.normalizedForm,
        position = present.indexOf(lexemeId) + 1,
        total = present.size,
        recallCue = entry.recallCue,
    )
}

/** Test tag of the recall-page button for [rating]; one stable name per option. */
fun ratingTestTag(rating: ReviewRating): String = "review_rating_" + rating.slug

/**
 * S5 recall stage: judge first, expand later (T11.3).
 *
 * Rendering only reads [queue] and [entries]; it never rebuilds the queue, so a
 * recomposition or an unrelated repository emission cannot reshuffle the
 * session. [onExit] returns to the review home without recording any result.
 * [onSelectRating] reports the judgement together with the [ReviewRecallCard]
 * it was made on, because only the screen knows which lexeme the user actually
 * read; the caller binds that id into the session so the detail stage cannot
 * drift onto another word. The final record happens in T11.5 and the re-rating
 * in T11.4.
 */
@Composable
fun ReviewRecallScreen(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    onExit: () -> Unit,
    onSelectRating: (ReviewRating, Long) -> Unit,
    modifier: Modifier = Modifier,
    notices: List<ReviewNotice> = emptyList(),
    /** Ticket 16: opens the scope editor without touching the frozen session. */
    onOpenScope: (() -> Unit)? = null,
) {
    val card = remember(queue, entries) { recallCardOf(queue = queue, entries = entries) }
    if (card == null) {
        ReviewEmptyState(
            message = "当前没有到期词条",
            messageTag = "review_recall_empty",
            exitTag = "review_recall_empty_exit",
            onExit = onExit,
            modifier = modifier,
            notices = notices,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReviewStageHeader(
            badgeLabel = card.badgeLabel,
            badgeTag = "review_recall_language",
            centerLabel = card.progressLabel,
            centerTag = "review_recall_progress",
            onExit = onExit,
            exitTag = "review_recall_exit",
            onOpenScope = onOpenScope,
            scopeTag = "review_recall_scope",
        )
        LinearProgressIndicator(
            progress = { card.position.toFloat() / card.total.coerceAtLeast(1) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("review_recall_progress_indicator")
                .semantics {
                    contentDescription = "复习进度：${card.position} / ${card.total}"
                },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = card.normalizedForm,
                style = MaterialTheme.typography.displaySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .testTag("review_recall_lexeme")
                    .semantics {
                        heading()
                        contentDescription = card.contentDescription
                    },
            )
            // Ticket 07: only the learner's own cue may appear before reveal.
            card.cueLabel?.let { cue ->
                Text(
                    text = cue,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("review_recall_cue"),
                )
            }
            ReviewStageNotices(notices)
            Text(
                text = "先判断，再展开详情",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_recall_hint"),
            )
            // The only three judgement entry points. Each carries its label as
            // text and a readable description for screen readers, so the option
            // is never a bare two-character button.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReviewRating.entries.forEach { rating ->
                    val ratingModifier = Modifier
                        .weight(1f)
                        .testTag(ratingTestTag(rating))
                        .semantics {
                            contentDescription = "${rating.label}：${rating.description}"
                        }
                    when (rating) {
                        ReviewRating.KNOW -> Button(
                            onClick = { onSelectRating(rating, card.lexemeId) },
                            modifier = ratingModifier,
                        ) { Text(rating.label) }
                        ReviewRating.FUZZY -> OutlinedButton(
                            onClick = { onSelectRating(rating, card.lexemeId) },
                            modifier = ratingModifier,
                        ) { Text(rating.label) }
                        ReviewRating.FORGET -> FilledTonalButton(
                            onClick = { onSelectRating(rating, card.lexemeId) },
                            modifier = ratingModifier,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) { Text(rating.label) }
                    }
                }
            }
        }
    }
}

