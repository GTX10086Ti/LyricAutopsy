package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.grammar.GrammarPackDiff

/**
 * The re-import preview: what a new Grammar Pack adds, rewords and drops before
 * anything is written (T14.12).
 *
 * The learner's three explicit options from the prototype — 合并 / 替换 / 取消 —
 * are split across the import flow: this panel owns **替换** and **取消**, while
 * merging several batches happens earlier, by
 * [com.lyricautopsy.app.grammar.mergeGrammarPacks], before any pack is previewed.
 * Nothing here decides anything: the diff is passed in already computed, and the
 * two callbacks are the only ways out. A caller that never invokes [onConfirm]
 * never writes — that is the whole cancel path.
 *
 * The three change lists are rendered as **one text node each**, tagged
 * `grammar_diff_added` / `grammar_diff_replaced` / `grammar_diff_removed`, so a
 * test (and a screen reader) can address a category as one unit instead of
 * guessing how many rows it holds. A category with nothing in it is omitted
 * entirely rather than shown as "0", which is how the empty case stays visibly
 * different from a replacement.
 *
 * A line that ends up with no importable point — the incoming pack never names
 * it, or names it but every point was refused by validation (see
 * [GrammarPackDiff.untouchedLineCount]) — keeps its hints; when there are such
 * lines the panel says so explicitly, because "4 removed" would otherwise read
 * as "you are losing 4 hints" when nothing of the sort will happen.
 *
 * **Pure presentation.** No DAO, no repository, no state: it cannot write, and it
 * holds no plan (the caller owns the plan that
 * [com.lyricautopsy.app.grammar.GrammarPackReplacementSession.confirm] writes).
 */
@Composable
fun GrammarPackDiffPanel(
    diff: GrammarPackDiff,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "语法提示替换预览",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("grammar_diff_title"),
        )
        if (diff.isEmpty) {
            Text(
                text = "本次导入与现有提示相同",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("grammar_diff_empty"),
            )
        } else {
            if (diff.added.isNotEmpty()) {
                DiffSection(
                    title = "新增 ${diff.added.size} 条",
                    body = diff.added.joinToString("\n") {
                        "· 「${it.quote}」（${it.type}）：${it.explanation}"
                    },
                    tag = "grammar_diff_added",
                )
            }
            if (diff.replaced.isNotEmpty()) {
                DiffSection(
                    title = "替换 ${diff.replaced.size} 条",
                    body = diff.replaced.joinToString("\n") { replacement ->
                        "· 「${replacement.after.quote}」：" +
                            "${replacement.before.explanation} → ${replacement.after.explanation}"
                    },
                    tag = "grammar_diff_replaced",
                )
            }
            if (diff.removed.isNotEmpty()) {
                DiffSection(
                    title = "移除 ${diff.removed.size} 条",
                    body = diff.removed.joinToString("\n") {
                        "· 「${it.quote}」（${it.type}）：${it.explanation}"
                    },
                    tag = "grammar_diff_removed",
                )
            }
        }
        if (diff.untouchedLineCount > 0) {
            Text(
                text = "另有 ${diff.untouchedLineCount} 行本次没有可导入提示，保留原有提示",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("grammar_diff_untouched"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onConfirm, modifier = Modifier.testTag("grammar_diff_confirm")) {
                Text("确认替换")
            }
            TextButton(onClick = onCancel, modifier = Modifier.testTag("grammar_diff_cancel")) {
                Text("取消")
            }
        }
    }
}

/**
 * One change category: a count in the heading and the points themselves in a
 * single tagged body node.
 *
 * Only reached for a non-empty list, so the body is never an empty string and a
 * category never appears with nothing to show.
 */
@Composable
private fun DiffSection(title: String, body: String, tag: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag(tag),
        )
    }
}
