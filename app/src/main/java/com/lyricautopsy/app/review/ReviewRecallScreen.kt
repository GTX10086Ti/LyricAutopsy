package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
) {
    /** Persisted tag resolved to the UI label; unknown tags stay as stored. */
    val languageLabel: String
        get() = SupportedLanguage.fromTag(languageTag)?.displayName ?: languageTag

    val badgeLabel: String
        get() = languageBadgeLabel(languageTag)

    val progressLabel: String
        get() = "第 $position / $total 词条"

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
    val entry = byId.getValue(present[position])
    return ReviewRecallCard(
        lexemeId = entry.lexemeId,
        languageTag = entry.languageTag,
        normalizedForm = entry.normalizedForm,
        position = position + 1,
        total = present.size,
    )
}

/**
 * S5 recall stage: judge first, expand later (T11.3).
 *
 * Rendering only reads [queue] and [entries]; it never rebuilds the queue, so a
 * recomposition or an unrelated repository emission cannot reshuffle the
 * session. [onExit] returns to the review home without recording any result.
 */
@Composable
fun ReviewRecallScreen(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val card = remember(queue, entries) { recallCardOf(queue = queue, entries = entries) }
    if (card == null) {
        ReviewRecallEmpty(onExit = onExit, modifier = modifier)
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = card.badgeLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("review_recall_language"),
            )
            Text(
                text = card.progressLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_recall_progress"),
            )
            TextButton(
                onClick = onExit,
                modifier = Modifier.testTag("review_recall_exit"),
            ) {
                Text("退出")
            }
        }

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
            Text(
                text = "先判断，再展开详情",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_recall_hint"),
            )
        }
    }
}

@Composable
private fun ReviewRecallEmpty(
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "本轮没有待复习词条",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("review_recall_empty"),
        )
        Button(
            onClick = onExit,
            modifier = Modifier.testTag("review_recall_empty_exit"),
        ) {
            Text("返回复习首页")
        }
    }
}
