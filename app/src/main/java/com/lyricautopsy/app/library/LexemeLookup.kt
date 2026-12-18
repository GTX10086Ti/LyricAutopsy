package com.lyricautopsy.app.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.ResolvedLexemeField
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keep the originating reader/search composed beneath this destination. */
@Composable
internal fun LexemeLookup(
    id: Long,
    dao: LexemeDao,
    lyrics: LyricLineDataSource?,
    media: TrackMediaSourceDataSource?,
    playback: PlaybackController?,
    userContentRepository: UserContentRepository?,
    close: () -> Unit,
) {
    val record by remember(id, dao) { dao.observeHeadword(id) }.collectAsState(null)
    val content by remember(id, userContentRepository) {
        observeReviewUserContent(userContentRepository, id)
    }.collectAsState(null)
    val scope = rememberCoroutineScope()
    val actions = remember(userContentRepository, scope) {
        userContentRepository?.let { repository ->
            LexemeCardActions(
                setNote = { id, note -> scope.launch { repository.setNote(id, note) } },
                setFamiliarity = { id, familiarity ->
                    scope.launch { repository.setFamiliarity(id, familiarity) }
                },
                setHidden = { id, hidden -> scope.launch { repository.setHidden(id, hidden) } },
                addTag = { id, name -> scope.launch { repository.addTag(id, name) } },
                removeTag = { id, name -> scope.launch { repository.removeTag(id, name) } },
                setMeaningOverride = { id, value ->
                    scope.launch {
                        repository.setOverride(id, UserOverrideField.MEANING, value)
                    }
                },
                setOverride = { id, field, value ->
                    scope.launch { runCatching { repository.setOverride(id, field, value) } }
                },
                clearOverride = { id, field ->
                    scope.launch { runCatching { repository.clearOverride(id, field) } }
                },
            )
        }
    }
    var selected by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    var previewLine by remember { mutableStateOf<Long?>(null) }
    var showCorrectionEditor by rememberSaveable(id) { mutableStateOf(false) }
    DisposableEffect(playback) {
        onDispose {
            val state = playback?.state?.value
            if (state is com.lyricautopsy.app.playback.PlaybackState.Previewing &&
                state.lineId == previewLine
            ) playback?.stopPreview()
        }
    }
    val list = rememberLazyListState()
    val back = { if (selected != null) selected = null else close() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val word = record
            if (word == null) {
                TextButton(onClick = close) { Text("返回") }
                return@Surface
            }
            // Ticket 06: imported dictionary fallback observed separately from
            // built-in columns and learner corrections; import/removal updates
            // the effective fields without moving any study record.
            val importedFields by remember(id, dao, word.language, word.normalizedForm) {
                dao.observeImportedSenseRows(word.language, word.normalizedForm)
                    .map { rows -> importedLexemeFields(rows) }
            }.collectAsState(initial = null)
            val examples by remember(id, dao, word.language) {
                dao.observeLexemeContexts(id, word.language)
            }.collectAsState(null)
            val target = examples?.firstOrNull { it.occurrenceId == selected }
            LaunchedEffect(target, examples) {
                if (examples != null && target == null) selected = null
            }
            if (target != null && lyrics != null) {
                key(target.occurrenceId) {
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = target.trackId, title = target.trackTitle,
                            initialLineId = target.lyricLineId,
                        ),
                        lyricLineDataSource = lyrics,
                        lexemeDataSource = dao,
                        mediaSourceDataSource = media,
                        playback = playback,
                        focusedOccurrence = target.occurrenceId,
                        userContentRepository = userContentRepository,
                        importedFieldsLookup = remember(dao) { RoomImportedFieldsLookup(dao) },
                        onBack = back,
                    )
                }
                return@Surface
            }
            val resolved = resolveLexemeFields(
                language = word.language,
                builtInMeaning = word.baseMeaning,
                builtInIpa = word.ipa,
                builtInReading = word.reading,
                builtInPartOfSpeech = word.partOfSpeech,
                meaningOverride = content?.meaningOverride,
                ipaOverride = content?.ipaOverride,
                readingOverride = content?.readingOverride,
                imported = importedFields,
            )
            LazyColumn(
                state = list,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    TextButton(onClick = close) { Text("返回") }
                    Text("词条详情", style = MaterialTheme.typography.titleMedium)
                    Text(word.normalizedForm, style = MaterialTheme.typography.headlineLarge)
                    Text((if (word.language == "ja") "日语" else "英语") + " · 暂无分组")
                }
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = detailFieldText(resolved.pronunciation, "暂无读音"),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("lexeme_detail_pronunciation"),
                            )
                            resolved.partOfSpeech.value?.let { partOfSpeech ->
                                Text(
                                    text = "词性：$partOfSpeech" +
                                        resolved.partOfSpeech.origin.label
                                            ?.let { " · $it" }.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("lexeme_detail_part_of_speech"),
                                )
                            }
                            Text(
                                text = detailFieldText(resolved.meaning, "暂无释义"),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("lexeme_detail_meaning"),
                            )
                        }
                    }
                }
                if (actions != null) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IconButton(
                                onClick = { showCorrectionEditor = true },
                                modifier = Modifier
                                    .testTag("lexeme_detail_edit")
                                    .semantics { contentDescription = "编辑纠正释义与读音" },
                            ) {
                                Text("✎", style = MaterialTheme.typography.titleLarge)
                            }
                            TextButton(
                                onClick = { showCorrectionEditor = true },
                                modifier = Modifier.testTag("lexeme_detail_correct"),
                            ) {
                                Text("纠正释义与读音")
                            }
                        }
                    }
                }
                val rows = examples
                if (rows != null) {
                    item {
                        Text("歌词语境（${rows.size} 处）", style = MaterialTheme.typography.titleMedium)
                        if (rows.isEmpty()) Text("暂无歌词语境。当前歌词版本中没有这个词，学习记录已保留。")
                    }
                    items(rows, key = { it.occurrenceId }) { example ->
                        ExampleCard(example, media, playback, onPreview = { previewLine = example.lyricLineId }) {
                            if (lyrics != null) selected = example.occurrenceId
                        }
                    }
                }
            }
            if (showCorrectionEditor && actions != null) {
                Dialog(onDismissRequest = { showCorrectionEditor = false }) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 560.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "纠正释义与读音",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                TextButton(
                                    onClick = { showCorrectionEditor = false },
                                    modifier = Modifier.testTag("lexeme_correction_close"),
                                ) { Text("关闭") }
                            }
                            LexemeUserContentEditor(
                                lexemeId = id,
                                content = content,
                                actions = actions,
                                language = word.language,
                                onDismiss = { showCorrectionEditor = false },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Effective field with its source, or the explicit missing label. */
private fun detailFieldText(field: ResolvedLexemeField, missingLabel: String): String =
    when {
        field.origin == FieldOrigin.MISSING || field.value == null -> missingLabel
        else -> "${field.value} · ${field.origin.label}"
    }

@Composable
private fun ExampleCard(
    example: ReviewLexemeContext,
    media: TrackMediaSourceDataSource?,
    playback: PlaybackController?,
    onPreview: () -> Unit,
    open: () -> Unit,
) {
    val source = remember(example.trackId, media) {
        media?.observeMediaSource(example.trackId)
    }?.collectAsState(null)?.value
    val uri = source?.locator?.takeIf {
        it.isNotBlank() && !source.toMediaHealthDecision().isUnavailable
    }
    val playable = playback != null && uri != null &&
        example.lineStartMs >= 0 && example.lineEndMs > example.lineStartMs
    Card(Modifier.fillMaxWidth().clickable(onClick = open)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${example.trackTitle ?: "未命名歌曲"} · ${formatLyricTime(example.lineStartMs)} · 第 ${example.utf16Start + 1} 字")
            Text(buildHighlightedLine(
                example.lineText,
                listOf(LexemeHighlightSpan(example.utf16Start, example.utf16End)),
                SpanStyle(background = MaterialTheme.colorScheme.primaryContainer),
            ))
            if (example.provenance == LexemeProvenance.GENERATED.storageKey) {
                example.contextualMeaning?.let { Text("本句释义 · $it") }
            }
            TextButton(
                enabled = playable,
                onClick = {
                    onPreview()
                    if (uri != null) playback?.previewLine(
                        example.trackId, uri, example.lyricLineId,
                        example.lineStartMs, example.lineEndMs, false,
                    )
                },
            ) { Text(if (playable) "试听" else "音频或时间范围不可用") }
        }
    }
}
