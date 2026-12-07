package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * "暂定判断：模糊" for [rating].
 *
 * Provisional on purpose: per the spec the judgement made before reading the
 * detail is only final once the next lexeme is requested (T11.5).
 */
fun provisionalRatingLabel(rating: ReviewRating): String = "暂定判断：${rating.label}"

/**
 * S5 detail stage, the minimal form owned by T11.3.
 *
 * This screen only proves that a judgement moves the session to `detail` with a
 * provisional rating attached to the current lexeme. The answer-side body of
 * the prototype (part of speech, reading, base meaning, lyric contexts,
 * contextual meanings, grammar hints, other song contexts, notes/tags) belongs
 * to T12 and is not implemented here; re-rating is T11.4 and "下一词" is T11.5.
 * Nothing on this screen writes a Review Event or Review State row.
 *
 * [lexemeId] is the id the judgement was recorded against, not "the first
 * remaining lexeme": entries can be re-emitted or a lexeme deleted while this
 * stage is open, and re-deriving the card would show the wrong word. Resolving
 * the bound id keeps the screen on the lexeme the user judged, and shows the
 * empty state when that lexeme no longer exists.
 *
 * Exiting (`onExit`) *semantics*, which T11.5 must honour: the button leaves
 * detail and returns to the review home. It records nothing — no Review Event,
 * no Review State, no completion — so the provisional judgement is discarded
 * and the same queue is shown again on re-entry. Exiting is not "next".
 */
@Composable
fun ReviewDetailScreen(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    rating: ReviewRating,
    lexemeId: Long,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = remember(queue, entries, lexemeId) {
        recallCardOf(queue = queue, entries = entries, lexemeId = lexemeId)
    }
    if (card == null) {
        ReviewEmptyState(
            message = "本轮没有待复习词条",
            messageTag = "review_detail_empty",
            exitTag = "review_detail_empty_exit",
            onExit = onExit,
            modifier = modifier.testTag("review_detail"),
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("review_detail"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReviewStageHeader(
            badgeLabel = card.badgeLabel,
            badgeTag = "review_detail_language",
            centerLabel = provisionalRatingLabel(rating),
            centerTag = "review_detail_provisional",
            onExit = onExit,
            exitTag = "review_detail_exit",
        )

        Text(
            text = card.normalizedForm,
            style = MaterialTheme.typography.displaySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp)
                .testTag("review_detail_lexeme")
                .semantics {
                    heading()
                    contentDescription = card.contentDescription
                },
        )

        // Honest scope statement: this stage is a state transition, not the
        // answer body, and the provisional rating is not stored yet.
        Text(
            text = "详情内容由 T12 提供；改判与下一词由 T11.4–T11.5 提供；暂定判断尚未记录。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_detail_pending_note"),
        )
    }
}
