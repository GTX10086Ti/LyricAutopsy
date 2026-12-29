package com.lyricautopsy.app.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import com.lyricautopsy.app.DetachedPronunciationDetailDialog
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.LexemeSpeakerControls
import com.lyricautopsy.app.library.PronunciationFlagDialog
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.lexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.DetachedPronunciationResolutionRepository
import com.lyricautopsy.app.pronunciation.FlaggedPronunciationEntry
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.PronunciationFlagRepository
import com.lyricautopsy.app.pronunciation.filterFlaggedPronunciations
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.TRACK

/**
 * What the search field is showing right now.
 *
 * Each emission carries the query it belongs to, so the rendering can tell a
 * stale result from a fresh one. A failed search is its own state rather than an
 * empty hit list: "the library could not be read" and "nothing matched" are
 * different facts, and only the first one is worth retrying (T19).
 */
private sealed interface SearchScreenState {
    data object Loading : SearchScreenState
    data class Results(val query: String, val results: List<SearchResult>) : SearchScreenState
    data class Failure(val query: String, val message: String) : SearchScreenState
}

/**
 * Local search over the machine's own Room library.
 *
 * The subtitle lists only types that exist today: songs, lyric lines, lexemes,
 * notes and tags. Grammar hints are deferred to T13/T14, when a Grammar Pack
 * table will exist; showing them here would invent results the app cannot open.
 *
 * A persistence failure is a visible, retryable [SearchScreenState.Failure]
 * (T19) with its own retry action, so a broken query never looks like "no
 * matches" and never leaves the learner with a dead search field.
 */
private data class FlagEditorTarget(
    val owner: LexemePronunciationOwner,
    val headword: String,
    val reading: String?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    repository: SearchRepository,
    onOpenResult: (SearchResult) -> Unit,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    library: Flow<List<LibraryTrack>>? = null,
    /** Explains why a global hit without a current Song context did not jump. */
    notice: String? = null,
    /** Called on every user edit of the query, including clearing it. */
    onQueryChanged: () -> Unit = {},
    lexemePronunciation: LexemePronunciation? = null,
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    /** Ticket 24: non-null enables the 全部词条 / 发音存疑 filter control. */
    pronunciationFlagRepository: PronunciationFlagRepository? = null,
    onOpenPersonalPronunciationImport: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
    /** Ticket 25: detached dictionary annotation recovery; null keeps legacy read-only behavior. */
    detachedPronunciationResolver: DetachedPronunciationResolutionRepository? = null,
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var flagOnly by rememberSaveable { mutableStateOf(false) }
    var flagEditRequest by remember { mutableStateOf<FlagEditorTarget?>(null) }
    var detachedDetailTargetId by remember { mutableStateOf<Long?>(null) }
    val flaggedEntries by remember(pronunciationFlagRepository) {
        pronunciationFlagRepository?.observeFlaggedTargets()
            ?: flowOf(emptyList<FlaggedPronunciationEntry>())
    }.collectAsState(initial = emptyList())
    val flaggedMatches = remember(flaggedEntries, query) {
        filterFlaggedPronunciations(flaggedEntries, query)
    }
    var retryToken by remember { mutableIntStateOf(0) }
    // Ticket 12: opening a result keeps this screen composed beneath the
    // detail overlay, so Back restores the same query and list position.
    val listState = rememberLazyListState()
    var state by remember { mutableStateOf<SearchScreenState>(SearchScreenState.Loading) }
    val libraryTracks = library?.collectAsState(initial = emptyList())?.value.orEmpty()
    val tracksById = remember(libraryTracks) { libraryTracks.associateBy { it.trackId } }
    // One search run per (repository, query, retry) triple: typing and
    // recomposition never re-open the library query. Each emission carries its
    // query, so a stale emission for an older query renders as Loading instead
    // of as the new query's result.
    LaunchedEffect(repository, query, retryToken) {
        if (query.isBlank()) {
            state = SearchScreenState.Results(query, emptyList())
            return@LaunchedEffect
        }
        state = SearchScreenState.Loading
        repository.search(query)
            .catch { failure ->
                state = SearchScreenState.Failure(
                    query = query,
                    message = failure.message?.takeIf(String::isNotBlank) ?: "本机搜索暂时不可用",
                )
            }
            .collect { results -> state = SearchScreenState.Results(query, results) }
    }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val stored = state
    val current = when (stored) {
        is SearchScreenState.Results ->
            stored.takeIf { it.query == query } ?: SearchScreenState.Loading
        is SearchScreenState.Failure ->
            stored.takeIf { it.query == query } ?: SearchScreenState.Loading
        SearchScreenState.Loading -> SearchScreenState.Loading
    }
    val hasResults = if (flagOnly) {
        flaggedMatches.isNotEmpty()
    } else {
        current is SearchScreenState.Results && current.results.isNotEmpty()
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(if (hasResults) Modifier else Modifier.verticalScroll(rememberScrollState()))
            .testTag("search_content")
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "搜索",
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier
                        .testTag("search_title")
                        .semantics { heading() },
                )
                TextButton(onClick = onBack, modifier = Modifier.testTag("search_back")) {
                    Text("返回")
                }
            }
        }
        Text(
            text = "歌曲 · 歌词 · 词条 · 笔记 · 标签",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("search_subtitle"),
        )
        if (notice != null) {
            Text(
                text = notice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .testTag("search_notice")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                onQueryChanged()
            },
            label = { Text("搜索本机曲库") },
            placeholder = { Text("搜索 linger / 残る / 标签") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            trailingIcon = if (query.isNotEmpty()) {
                {
                    IconButton(
                        onClick = {
                            query = ""
                            onQueryChanged()
                            focusRequester.requestFocus()
                        },
                        modifier = Modifier.testTag("search_clear"),
                    ) {
                        Text("×", modifier = Modifier.semantics {
                            contentDescription = "清空搜索"
                        })
                    }
                }
            } else {
                null
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .testTag("search_query"),
        )
        if (pronunciationFlagRepository != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_flag_filter_bar"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = !flagOnly,
                    onClick = { flagOnly = false },
                    label = { Text("全部词条") },
                    modifier = Modifier.testTag("search_filter_all"),
                )
                FilterChip(
                    selected = flagOnly,
                    onClick = { flagOnly = true },
                    label = { Text("发音存疑") },
                    modifier = Modifier.testTag("search_filter_flagged"),
                )
            }
        }

        when {
            flagOnly && flaggedMatches.isEmpty() -> Text(
                text = if (flaggedEntries.isEmpty()) "暂时没有存疑词条" else "没有匹配的词条",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .testTag("search_flagged_empty")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            !flagOnly && query.isBlank() -> Text(
                text = "输入关键词开始搜索。搜索范围包含用户笔记和标签。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("search_hint"),
            )
            !flagOnly && current is SearchScreenState.Loading -> Text(
                text = "正在搜索…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .testTag("search_loading")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            !flagOnly && current is SearchScreenState.Failure -> Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "搜索失败：${current.message}。本机数据未被修改。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("search_failure")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(
                    onClick = { retryToken++ },
                    modifier = Modifier.testTag("search_retry"),
                ) {
                    Text("重试搜索")
                }
            }
            else -> {
                val results = if (flagOnly) {
                    flaggedMatches.map { it.toFlaggedSearchResult() }
                } else {
                    (current as SearchScreenState.Results).results.map { result ->
                        val track = tracksById[result.trackId] ?: return@map result
                        val title = SongDisplayName.title(track.title)
                        when (result.kind) {
                            TRACK -> result.copy(title = title, detail = SongDisplayName.artist(track.artist))
                            LYRIC_LINE -> result.copy(detail = "$title · 歌词")
                            else -> result
                        }
                    }
                }
                if (results.isEmpty()) {
                    Text(
                        text = "没有匹配结果。试试更短的关键词，或搜索歌词中的原词。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .testTag("search_empty")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("search_results"),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(items = results, key = { it.kind.name to it.cardId }) { result ->
                            val matchingEntry = if (flagOnly) {
                                flaggedMatches.firstOrNull {
                                    if (result.lexemeId != null) it.lexemeId == result.lexemeId
                                    else it.lexemeId == null && it.language == result.language &&
                                        it.normalizedForm == result.normalizedForm
                                }
                            } else {
                                null
                            }
                            val openDetached = flagOnly && matchingEntry?.isDetached == true &&
                                detachedPronunciationResolver != null
                            SearchResultCard(
                                result = result,
                                query = query,
                                onOpen = if (openDetached) {
                                    { detachedDetailTargetId = matchingEntry!!.targetId }
                                } else {
                                    { onOpenResult(result) }
                                },
                                lexemePronunciation = lexemePronunciation,
                                lexemePronunciationPreferences = lexemePronunciationPreferences,
                                pronunciationFlagRepository = pronunciationFlagRepository,
                                showSongContext = !flagOnly,
                                onEditFlag = if (matchingEntry != null) {
                                    {
                                        flagEditRequest = FlagEditorTarget(
                                            owner = lexemePronunciationOwner(
                                                lexemeId = matchingEntry.lexemeId ?: 0L,
                                                language = matchingEntry.language,
                                                normalizedForm = matchingEntry.normalizedForm,
                                                reading = matchingEntry.reading,
                                            ),
                                            headword = matchingEntry.displayForm,
                                            reading = matchingEntry.reading,
                                        )
                                    }
                                } else {
                                    null
                                },
                                onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                                onOpenPronunciationManagement = onOpenPronunciationManagement,
                                onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                            )
                        }
                    }
                }
            }
        }
    }
    val detachedEntry = if (detachedPronunciationResolver != null) {
        flaggedEntries.firstOrNull { it.targetId == detachedDetailTargetId && it.isDetached }
    } else {
        null
    }
    if (detachedEntry != null && detachedPronunciationResolver != null) {
        DetachedPronunciationDetailDialog(
            entry = detachedEntry,
            resolutionRepository = detachedPronunciationResolver,
            lexemeLibraryRepository = lexemeLibraryRepository,
            onDismiss = { detachedDetailTargetId = null },
            onResolved = { detachedDetailTargetId = null },
        )
    }
    val editTarget = flagEditRequest
    if (editTarget != null && pronunciationFlagRepository != null) {
        PronunciationFlagDialog(
            owner = editTarget.owner,
            headword = editTarget.headword,
            reading = editTarget.reading,
            repository = pronunciationFlagRepository,
            onDismiss = { flagEditRequest = null },
        )
    }
}

@Composable
private fun SearchResultCard(
    result: SearchResult,
    query: String,
    onOpen: () -> Unit,
    lexemePronunciation: LexemePronunciation? = null,
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    pronunciationFlagRepository: PronunciationFlagRepository? = null,
    showSongContext: Boolean = true,
    onEditFlag: (() -> Unit)? = null,
    onOpenPersonalPronunciationImport: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
) {
    val kindTag = result.kind.name.lowercase(Locale.ROOT)
    val cardId = result.cardId
    val isVocabulary = result.kind == SearchResultKind.LEXEME
    val songCount = result.activeSongCount
    // Ticket 12: a context-free vocabulary hit stays readable but quieter.
    val quietVocabulary = isVocabulary && songCount == 0
    val emphasisColor = if (quietVocabulary) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        MaterialTheme.colorScheme.primary
    }
    val highlightColor = MaterialTheme.colorScheme.primary
    val highlighted = remember(result.title, query, highlightColor) {
        highlightTitle(result.title, query, highlightColor)
    }
    Card(
        colors = if (quietVocabulary) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("search_result_${kindTag}_$cardId"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = result.kind.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = emphasisColor,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .testTag("search_result_kind_$cardId"),
                    )
                    if (result.sourceRemoved) {
                        androidx.compose.material3.Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = "原词典已移除",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                    .testTag("search_result_source_removed_$cardId"),
                            )
                        }
                    }
                }
                TextButton(
                    onClick = onOpen,
                    modifier = Modifier.testTag("search_open_${kindTag}_$cardId"),
                ) {
                    Text("打开")
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = "打开搜索结果", onClick = onOpen),
            ) {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (quietVocabulary) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.testTag("search_result_title_$cardId"),
                )
                Text(
                    text = result.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("search_result_detail_$cardId"),
                )
                if (isVocabulary && showSongContext) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.testTag("search_result_context_$cardId"),
                    ) {
                        Text(
                            text = "♫",
                            style = MaterialTheme.typography.labelMedium,
                            color = emphasisColor,
                            modifier = Modifier.semantics { contentDescription = "歌曲" },
                        )
                        Text(
                            text = if (songCount > 0) "$songCount 首歌曲" else "无歌曲",
                            style = MaterialTheme.typography.labelMedium,
                            color = emphasisColor,
                            modifier = Modifier.testTag("search_result_song_count_$cardId"),
                        )
                    }
                }
            }
            if (onEditFlag != null) {
                TextButton(
                    onClick = onEditFlag,
                    modifier = Modifier.testTag("search_result_flag_edit_$cardId"),
                ) { Text("查看或编辑备注") }
            }
            if (isVocabulary && lexemePronunciation != null) {
                val language = requireNotNull(result.language)
                val normalized = requireNotNull(result.normalizedForm)
                val headword = result.displayForm?.takeIf { it.isNotBlank() } ?: normalized
                val owner = lexemePronunciationOwner(
                    lexemeId = result.lexemeId ?: 0L,
                    language = language,
                    normalizedForm = normalized,
                    reading = result.reading,
                )
                LexemeSpeakerControls(
                    headword = headword,
                    owner = owner,
                    tagSuffix = result.pronunciationTagSuffix,
                    pronunciation = lexemePronunciation,
                    pronunciationPreferences = if (result.lexemeId != null) {
                        lexemePronunciationPreferences
                    } else {
                        null
                    },
                    pronunciationFlagRepository = pronunciationFlagRepository,
                    showStatusLine = false,
                    onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                    onOpenPronunciationManagement = onOpenPronunciationManagement,
                    onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                    modifier = Modifier.testTag("search_result_speaker_$cardId"),
                )
            }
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
