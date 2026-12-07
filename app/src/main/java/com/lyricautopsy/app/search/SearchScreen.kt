package com.lyricautopsy.app.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.flow.map

/**
 * Local search over the machine's own Room library.
 *
 * The subtitle lists only types that exist today: songs, lyric lines, lexemes,
 * notes and tags. Grammar hints are deferred to T13/T14, when a Grammar Pack
 * table will exist; showing them here would invent results the app cannot open.
 */
@Composable
fun SearchScreen(
    repository: SearchRepository,
    onOpenResult: (SearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // Pair each emission with its query: while a newer query is still loading,
    // a stale emission must not be shown as that query's empty result.
    val resultsFlow = remember(repository, query) {
        repository.search(query).map { query to it }
    }
    val collected by resultsFlow.collectAsState(initial = null)
    val currentResults = collected?.takeIf { it.first == query }?.second
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "搜索",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.testTag("search_title"),
        )
        Text(
            text = "歌曲 · 歌词 · 词条 · 笔记 · 标签",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("search_subtitle"),
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("搜索本机曲库") },
            placeholder = { Text("搜索 linger / 残る / 标签") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .testTag("search_query"),
        )

        when {
            query.isBlank() -> Text(
                text = "输入关键词开始搜索。搜索范围包含用户笔记和标签。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("search_hint"),
            )
            currentResults == null -> Text(
                text = "正在搜索…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("search_loading"),
            )
            currentResults.isEmpty() -> Text(
                text = "没有匹配结果。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("search_empty"),
            )
            else -> LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("search_results"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items = currentResults, key = { it.kind.name to it.uniqueId }) { result ->
                    SearchResultCard(
                        result = result,
                        query = query,
                        onOpen = { onOpenResult(result) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    result: SearchResult,
    query: String,
    onOpen: () -> Unit,
) {
    val kindTag = result.kind.name.lowercase(Locale.ROOT)
    val highlightColor = MaterialTheme.colorScheme.primary
    val highlighted = remember(result.title, query, highlightColor) {
        highlightTitle(result.title, query, highlightColor)
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .testTag("search_result_${kindTag}_${result.uniqueId}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text(
                    text = result.kind.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .testTag("search_result_kind_${result.uniqueId}"),
                )
                TextButton(
                    onClick = onOpen,
                    modifier = Modifier.testTag("search_open_${kindTag}_${result.uniqueId}"),
                ) {
                    Text("打开")
                }
            }
            Text(
                text = highlighted,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("search_result_title_${result.uniqueId}"),
            )
            Text(
                text = result.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("search_result_detail_${result.uniqueId}"),
            )
        }
    }
}

/** Bold the matched substring so the hit reason is visible without guessing. */
private fun highlightTitle(
    title: String,
    query: String,
    color: androidx.compose.ui.graphics.Color,
): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return AnnotatedString(title)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < title.length) {
            val start = title.indexOf(needle, cursor, ignoreCase = true)
            if (start < 0) {
                append(title.substring(cursor))
                break
            }
            append(title.substring(cursor, start))
            withStyle(
                SpanStyle(color = color, fontWeight = FontWeight.Bold),
            ) {
                append(title.substring(start, start + needle.length))
            }
            cursor = start + needle.length
        }
    }
}
