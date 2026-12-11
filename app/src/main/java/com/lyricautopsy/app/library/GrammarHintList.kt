package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.grammar.GrammarPackState

/**
 * One stored hint as the list shows it (T15).
 *
 * [pointKey] is the pack's stable point identity, so a hide/restore action names
 * exactly the hint the learner tapped, and [lineKey] is the line's stable
 * identity, so the marker row can be written to `hidden_grammar_points` without
 * re-deriving either key from display text.
 *
 * [hidden] comes from the learner's override layer, never from the pack: the
 * pack row for this hint is identical whether it is hidden or not (T15 AC4).
 */
data class GrammarHintView(
    val lineKey: String,
    val lineOrder: Int,
    val type: String,
    val quote: String,
    val explanation: String,
    val pointKey: String,
    val hidden: Boolean,
)

/**
 * The song's grammar hints grouped by lyric line, plus the T15 state warning.
 *
 * Pure display: it reads nothing and writes nothing. The caller passes every
 * hint with its [GrammarHintView.hidden] flag already resolved, and this
 * composable splits them into "显示中" and "已隐藏" groups itself, so showing a
 * hidden hint again is one tap away on the same screen instead of a separate
 * mode. Hidden hints stay in the same list, which is why the flag is part of the
 * view model rather than a filter the caller applies.
 *
 * A [GrammarPackState.STALE] pack is shown with a warning **above an unchanged
 * list**: the hints are old, not wrong, so they stay readable and keep the normal
 * text colour (spec: stale hints remain viewable with a warning). The warning
 * uses the shared tertiary "warning" colour rather than the error colour for the
 * same reason.
 *
 * An empty list is only stated when the pack is known to exist ([state] is not
 * [GrammarPackState.NONE]); with no pack at all there is nothing to explain, so
 * the section renders nothing and the card's own "not generated" line stays the
 * single message. The detail screen additionally mounts this section only when
 * it has rows, because the card's state line already covers the empty case
 * there; the empty branch stays for any caller that mounts it unconditionally.
 *
 * Standalone callers can scroll the section on its own. The song-detail screen
 * mounts it without a nested scroll container inside the single lexeme list.
 */
@Composable
fun GrammarHintSection(
    hints: List<GrammarHintView>,
    state: GrammarPackState,
    onToggleHidden: (GrammarHintView) -> Unit,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
) {
    if (hints.isEmpty() && state == GrammarPackState.NONE) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .testTag("grammar_hints"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = "语法提示（按歌词行）",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("grammar_hints_title"),
        )
        if (state == GrammarPackState.STALE) {
            // Warning colour, not error: the hints below are still the ones the
            // learner imported, they just belong to an older revision of lyrics.
            Text(
                text = "语法提示已过期（歌词已变化），仍可查看",
                style = MaterialTheme.typography.bodySmall,
                color = grammarPackStateColor(GrammarPackState.STALE),
                modifier = Modifier.testTag("grammar_hints_stale_warning"),
            )
        }
        val visible = hints.filterNot { it.hidden }
        if (visible.isEmpty()) {
            if (hints.isEmpty()) {
                Text(
                    text = "暂无可用语法提示",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("grammar_hints_empty"),
                )
            } else {
                Text(
                    text = "全部语法提示已隐藏；可在下方“已隐藏”中恢复。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("grammar_hints_all_hidden"),
                )
            }
        }
        // Grouped by line and ordered by the line's position in the song, so the
        // list reads top-to-bottom like the lyrics it explains. The incoming
        // order is already line-then-point, but sorting by lineOrder keeps the
        // promise even if a caller assembles the list itself.
        val visibleByLine = visible.groupBy { it.lineKey }.values.sortedBy { it.first().lineOrder }
        visibleByLine.forEach { points ->
            val lineOrder = points.first().lineOrder
            Text(
                text = "第 $lineOrder 行",
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.testTag("grammar_hint_line_${points.first().lineKey}"),
            )
            points.forEach { hint ->
                HintRow(
                    label = "· 「${hint.quote}」（${hint.type}）：${hint.explanation}",
                    actionLabel = "隐藏",
                    actionTag = "grammar_hint_hide_${hint.pointKey}",
                    textTag = "grammar_hint_point_${hint.pointKey}",
                    onAction = { onToggleHidden(hint) },
                )
            }
        }
        val hidden = hints.filter { it.hidden }
        if (hidden.isNotEmpty()) {
            Text(
                text = "已隐藏（${hidden.size}）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("grammar_hints_hidden_header"),
            )
            hidden.forEach { hint ->
                HintRow(
                    label = "第 ${hint.lineOrder} 行 · 「${hint.quote}」（${hint.type}）：" +
                        hint.explanation,
                    actionLabel = "恢复",
                    actionTag = "grammar_hint_restore_${hint.pointKey}",
                    textTag = "grammar_hint_hidden_${hint.pointKey}",
                    onAction = { onToggleHidden(hint) },
                )
            }
        }
    }
}

/** One hint line with its hide/restore button; the button never covers the text. */
@Composable
private fun HintRow(
    label: String,
    actionLabel: String,
    actionTag: String,
    textTag: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            // Colour follows the pack state, not the hidden flag: a stale or
            // hidden hint is still information, so neither turns red.
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .testTag(textTag),
        )
        TextButton(
            onClick = onAction,
            modifier = Modifier.testTag(actionTag),
        ) {
            Text(actionLabel)
        }
    }
}
