package com.lyricautopsy.app.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

/**
 * What the detail header shows about the open track. Titles and artists come
 * from the library row, so the header never exposes an internal row id; the id
 * only feeds the data query and the (non-visible) test tag.
 */
data class TrackDetailIdentity(
    val trackId: Long,
    val title: String? = null,
    val artist: String? = null,
    val trackDurationMs: Long? = null,
) {
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: "未知歌曲"
    val displayArtist: String get() = artist?.takeIf { it.isNotBlank() } ?: "未知艺人"
}

/**
 * Track detail: full-song playback, current lyric line plus previous/next
 * context, per-line preview, the raw/normalized timing layers and the lexemes
 * found in the current line.
 *
 * Data arrives as a Flow from the data layer ([LyricLineDataSource] /
 * [TrackMediaSourceDataSource] / [LexemeDataSource]) and is collected with
 * `collectAsState`, so no composable queries the database during recomposition.
 * Playback always goes through [PlaybackController]; this screen never builds a
 * player.
 *
 * [lexemeExtraction] is run once per opened track: extraction is idempotent, so
 * re-opening an already-imported song is safe and also covers lines imported
 * before this feature existed.
 */
@Composable
fun TrackDetailScreen(
    track: TrackDetailIdentity,
    lyricLineDataSource: LyricLineDataSource,
    onBack: () -> Unit,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    playback: PlaybackController? = null,
    lexemeDataSource: LexemeDataSource? = null,
    lexemeExtraction: LexemeExtraction? = null,
    modifier: Modifier = Modifier,
) {
    val contextFlow = remember(track.trackId, lyricLineDataSource) {
        lyricLineDataSource.observeLyricLineContexts(track.trackId)
    }
    // null = not emitted yet, so an empty library is never reported before load.
    val contexts by contextFlow.collectAsState(initial = null)
    // Selection, timing-layer choice and the loop target survive process recreation.
    var selectedIndex by rememberSaveable(track.trackId) { mutableStateOf(0) }
    var showRawTiming by rememberSaveable(track.trackId) { mutableStateOf(false) }
    var loopLineOrder by rememberSaveable(track.trackId) { mutableStateOf(0) }

    val mediaSourceFlow = remember(track.trackId, mediaSourceDataSource) {
        mediaSourceDataSource?.observeMediaSource(track.trackId) ?: flowOf(null)
    }
    val mediaSource by mediaSourceFlow.collectAsState(initial = null)
    val idleStates = remember { MutableStateFlow<PlaybackState>(PlaybackState.Idle) }
    val playbackStates = remember(playback) { playback?.state ?: idleStates }
    val playbackState by playbackStates.collectAsState()
    val health = remember(mediaSource) {
        mediaSource?.healthState?.let(::mediaHealthStateOf)
    }
    val audioUri = mediaSource?.locator?.takeIf { it.isNotBlank() }
    val audioBlocked = health == MediaHealthState.STALE_PERMISSION ||
        health == MediaHealthState.ERROR
    val canPlayAudio = playback != null && audioUri != null && !audioBlocked

    // Extraction is idempotent, so opening the song is a sufficient trigger and
    // songs imported before this feature get lexemes on their next visit.
    var extractionResult by remember(track.trackId) {
        mutableStateOf<LexemeExtractionResult?>(null)
    }
    LaunchedEffect(track.trackId, lexemeExtraction) {
        extractionResult = lexemeExtraction?.extractTrack(track.trackId)
    }

    // Leaving the surface must never leave a preview playing in the background.
    DisposableEffect(playback) {
        onDispose {
            playback?.stopPreview()
            playback?.release()
        }
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TrackDetailHeader(
            identity = track,
            onBack = {
                playback?.stopPreview()
                playback?.release()
                onBack()
            },
        )
        TrackPlaybackBar(
            track = track,
            health = health,
            audioUri = audioUri,
            playback = playback,
            state = playbackState,
        )
        val packMissing = extractionResult as? LexemeExtractionResult.LanguagePackNotInstalled
        if (packMissing != null) {
            // A missing pack is stated, not hidden behind "0 词条".
            Text(
                text = "${packMissing.language.displayName}歌词暂不提取词条：" +
                    "${packMissing.language.displayName}语言包未安装。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("lexeme_pack_missing"),
            )
        }
        val lines = contexts
        when {
            lines == null -> Text(
                text = "正在加载歌词…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lyric_lines_loading"),
            )
            lines.isEmpty() -> Text(
                text = "该歌曲没有歌词行；重新导入带 LRC 的歌曲后可逐句浏览。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lyric_lines_empty"),
            )
            else -> LyricLineBrowser(
                contexts = lines,
                lexemeDataSource = lexemeDataSource,
                // A shrinking line list can leave the saved index past the end.
                selectedIndex = selectedIndex.coerceIn(0, lines.lastIndex),
                // Selecting another line is the collapse-equivalent for this
                // ticket: audio and the visible current line stay one object.
                // (The prototype's "collapse the context card" control does not
                // exist yet, so selection change and page exit stand in for it.)
                onSelectIndex = { index ->
                    if (index != selectedIndex) {
                        playback?.stopPreview()
                        selectedIndex = index
                    }
                },
                // Prototype rule: previewing a line must also show that line as
                // the current one. Setting the selection directly (instead of
                // going through onSelectIndex) keeps the "select = stop preview"
                // rule from cancelling the preview that was just started.
                onPreviewLine = { index ->
                    val line = lines[index].current
                    val previewing =
                        (playbackState as? PlaybackState.Previewing)?.lineId == line.lyricLineId
                    when {
                        previewing -> playback?.stopPreview()
                        playback != null && audioUri != null -> {
                            selectedIndex = index
                            playback.previewLine(
                                PreviewRequest(
                                    trackId = track.trackId,
                                    lineId = line.lyricLineId,
                                    uri = audioUri,
                                    startMs = line.startTimeMs,
                                    endMs = line.endTimeMs,
                                    loop = loopLineOrder == line.lineOrder,
                                ),
                            )
                        }
                    }
                },
                trackDurationMs = track.trackDurationMs,
                showRawTiming = showRawTiming,
                onToggleRawTiming = { showRawTiming = it },
                canPlayAudio = canPlayAudio,
                playbackState = playbackState,
                loopLineOrder = loopLineOrder,
                onToggleLoop = { line ->
                    val willLoop = loopLineOrder != line.lineOrder
                    loopLineOrder = if (willLoop) line.lineOrder else 0
                    // Restart an in-flight preview of the same line so the new
                    // mode applies now instead of after the next click.
                    val previewing = playbackState as? PlaybackState.Previewing
                    if (previewing != null && previewing.lineId == line.lyricLineId &&
                        audioUri != null
                    ) {
                        playback?.previewLine(
                            PreviewRequest(
                                trackId = track.trackId,
                                lineId = line.lyricLineId,
                                uri = audioUri,
                                startMs = line.startTimeMs,
                                endMs = line.endTimeMs,
                                loop = willLoop,
                            ),
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun TrackDetailHeader(identity: TrackDetailIdentity, onBack: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The id stays in a test tag only; it is never rendered as text.
            .testTag("track_detail_track_${identity.trackId}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.testTag("track_detail_back"),
            ) {
                Text("返回曲库")
            }
            Text(
                text = "逐句浏览",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("track_detail_title"),
            )
        }
        Text(
            text = identity.displayTitle,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("track_detail_song_title"),
        )
        Text(
            text = "歌手：${identity.displayArtist}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("track_detail_artist"),
        )
    }
}

/**
 * Main-player controls plus explicit text state. A missing or unusable audio
 * source disables playback and says which next step to take, instead of a
 * button that silently does nothing.
 */
@Composable
private fun TrackPlaybackBar(
    track: TrackDetailIdentity,
    health: MediaHealthState?,
    audioUri: String?,
    playback: PlaybackController?,
    state: PlaybackState,
) {
    val blocked = health == MediaHealthState.STALE_PERMISSION ||
        health == MediaHealthState.ERROR
    val parked = state as? PlaybackState.MainPausedForPreview
    val mainLabel = when {
        state is PlaybackState.PlayingMain -> "暂停整曲"
        parked != null && parked.wasPlaying -> "恢复全曲"
        else -> "播放整曲"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("track_playback_bar"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        when {
                            state is PlaybackState.PlayingMain -> playback?.pauseMain()
                            parked != null && parked.wasPlaying ->
                                playback?.restoreMainIfAppropriate()
                            audioUri != null ->
                                playback?.playTrack(track.trackId, audioUri)
                        }
                    },
                    enabled = playback != null && audioUri != null && !blocked,
                    modifier = Modifier.testTag("main_play_pause"),
                ) {
                    Text(mainLabel)
                }
                Text(
                    text = mainStateLabel(state),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("main_play_state"),
                )
            }
            Text(
                text = "音频状态：${health?.let(::mediaHealthLabel) ?: "未关联音频"}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("track_media_health"),
            )
            when {
                blocked || health == null -> Text(
                    text = "音频不可用，请重新关联音频后再播放（学习进度不会受影响）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("main_play_unavailable"),
                )
            }
            if (state is PlaybackState.Error) {
                Text(
                    text = "播放失败（${stageLabel(state.stage)}）：${state.message}。" +
                        "请重试或重新关联音频；歌词与学习进度未被修改。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("playback_error"),
                )
            }
            if (state is PlaybackState.Error && state.stage == PlaybackStage.MAIN) {
                // A failed player is idle: the retry must re-prepare the media,
                // not just seek and play, or the retry stays silent.
                TextButton(
                    onClick = { audioUri?.let { playback?.retryMain(it) } },
                    enabled = playback != null && audioUri != null && !blocked,
                    modifier = Modifier.testTag("main_retry"),
                ) {
                    Text("重试整曲")
                }
            }
            Text(
                text = previewStatusLabel(state),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("preview_status"),
            )
        }
    }
}

@Composable
private fun LyricLineBrowser(
    contexts: List<LyricLineContext>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    onPreviewLine: (Int) -> Unit,
    trackDurationMs: Long?,
    showRawTiming: Boolean,
    onToggleRawTiming: (Boolean) -> Unit,
    canPlayAudio: Boolean,
    playbackState: PlaybackState,
    loopLineOrder: Int,
    onToggleLoop: (LyricLineEntity) -> Unit,
    lexemeDataSource: LexemeDataSource? = null,
) {
    val selected = contexts[selectedIndex]
    val selectedLineId = selected.current.lyricLineId
    val lexemeFlow = remember(selectedLineId, lexemeDataSource) {
        lexemeDataSource?.observeLineLexemes(selectedLineId) ?: flowOf(emptyList())
    }
    val lineLexemes by lexemeFlow.collectAsState(initial = emptyList())
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Fixed above the list: selecting a deep line must never hide the
        // current/previous/next hierarchy.
        LyricContextCard(
            context = selected,
            trackDurationMs = trackDurationMs,
            showRawTiming = showRawTiming,
            onToggleRawTiming = onToggleRawTiming,
            lineLexemes = lineLexemes,
        )
        Text(
            text = "全部歌词（点击任意一句设为当前句）",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("lyric_line_list_title"),
        )
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("lyric_line_browser"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = contexts,
                // Room primary key: unique even if a lineOrder ever repeats.
                key = { _, context -> context.current.lyricLineId },
            ) { index, context ->
                val line = context.current
                val previewing = (playbackState as? PlaybackState.Previewing)
                    ?.lineId == line.lyricLineId
                LyricLineRow(
                    context = context,
                    selected = index == selectedIndex,
                    showRawTiming = showRawTiming,
                    onClick = { onSelectIndex(index) },
                    previewEnabled = canPlayAudio && isPreviewable(line),
                    previewing = previewing,
                    loopEnabled = loopLineOrder == line.lineOrder,
                    onPreview = { onPreviewLine(index) },
                    onToggleLoop = { onToggleLoop(line) },
                )
            }
        }
    }
}

@Composable
private fun LyricContextCard(
    context: LyricLineContext,
    trackDurationMs: Long?,
    showRawTiming: Boolean,
    onToggleRawTiming: (Boolean) -> Unit,
    lineLexemes: List<LineLexeme> = emptyList(),
) {
    val layers = remember(context.current) { LyricTimingLayers.from(context.current) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lyric_context_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !showRawTiming,
                    onClick = { onToggleRawTiming(false) },
                    label = { Text("规范化时间") },
                    modifier = Modifier.testTag("toggle_normalized_timing"),
                )
                FilterChip(
                    selected = showRawTiming,
                    onClick = { onToggleRawTiming(true) },
                    label = { Text("原始时间") },
                    modifier = Modifier.testTag("toggle_raw_timing"),
                )
            }
            LyricContextLine(
                label = "上一句",
                text = context.previous?.normalizedText ?: "（无上一句）",
                tagPrefix = "previous",
            )
            CurrentLineBlock(
                line = context.current,
                lexemes = lineLexemes,
                modifier = Modifier.testTag("current_lyric_line"),
            )
            LyricContextLine(
                label = "下一句",
                text = context.next?.normalizedText ?: "（无下一句）",
                tagPrefix = "next",
            )
            TimingLayerDetails(
                context = context,
                layers = layers,
                trackDurationMs = trackDurationMs,
                showRawTiming = showRawTiming,
            )
        }
    }
}

/**
 * Current line: larger type, bold weight and a text marker, never color alone.
 *
 * Lexeme occurrences are drawn as [SpanStyle] highlights *and* listed as text
 * below the line, so "which words are learning units" never depends on color.
 * The list is keyed by lexeme, not by occurrence: a word repeated in the line is
 * one learning unit with several highlights, counted once.
 */
@Composable
private fun CurrentLineBlock(
    line: LyricLineEntity,
    modifier: Modifier = Modifier,
    lexemes: List<LineLexeme> = emptyList(),
) {
    val text = line.normalizedText.ifBlank { "（空行）" }
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val spans = remember(lexemes) {
        lexemes.map { LexemeHighlightSpan(utf16Start = it.utf16Start, utf16End = it.utf16End) }
    }
    val highlighted = remember(text, spans, highlightStyle) {
        buildHighlightedLine(text, spans, highlightStyle)
    }
    // One row per distinct head form; the first surface in offset order wins, so
    // the learner still sees the word as it is written in this line.
    val distinctLexemes = remember(lexemes) { lexemes.distinctBy { it.lexemeId } }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "▶ 当前句",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("current_line_marker"),
        )
        Text(
            text = highlighted,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("current_lyric_text"),
        )
        when {
            distinctLexemes.isNotEmpty() -> Text(
                text = "本行词条（${distinctLexemes.size} 个）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("line_lexeme_summary"),
            )
            // A line whose language has no compiled pack is stated explicitly
            // instead of being lumped into "no lexemes".
            !hasCompiledLexemePack(line.language) -> Text(
                text = "该行语言暂不支持词条提取（当前内置英语、日语核心包）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_language_unsupported"),
            )
            else -> Text(
                text = "本行词条：无（或该行语言暂不支持词条提取）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("line_lexeme_summary"),
            )
        }
        distinctLexemes.forEach { lexeme ->
            Text(
                text = lexemePronunciationLabel(lexeme),
                style = MaterialTheme.typography.bodyMedium,
                // Each lemma renders once, so the tag is unique inside the line.
                modifier = Modifier.testTag("line_lexeme_${lexeme.normalizedForm}"),
            )
        }
    }
}

/**
 * One line of the lexeme list.
 *
 * A lexeme with a kana reading is listed as head form（reading）, e.g. `残る（のこる）`:
 * the surface (`残って`) is already visible in the highlighted line, and what a
 * Japanese learner needs next is the dictionary form plus its reading. A lexeme
 * without a reading keeps the T06 layout (surface + IPA), and one with neither
 * shows an explicit dash instead of an empty row.
 */
private fun lexemePronunciationLabel(lexeme: LineLexeme): String {
    val reading = lexeme.reading?.takeIf { it.isNotBlank() }
    return if (reading != null) {
        "${lexeme.normalizedForm}（$reading）"
    } else {
        "${lexeme.displayForm}　${lexeme.ipa ?: "—"}"
    }
}

/**
 * Languages whose pack is compiled into this build (see `LanguagePackRegistry`).
 * A line in any other language is never tokenized with English rules, so the UI
 * says so per line.
 */
private val COMPILED_LEXEME_LANGUAGE_TAGS = setOf("en", "ja")

private fun hasCompiledLexemePack(languageTag: String?): Boolean =
    languageTag.isNullOrBlank() || languageTag in COMPILED_LEXEME_LANGUAGE_TAGS

@Composable
private fun LyricContextLine(
    label: String,
    text: String,
    // Prefix for both the row tag and its `_lyric_text` child tag.
    tagPrefix: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_lyric_line"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("${tagPrefix}_lyric_text"),
        )
    }
}

@Composable
private fun TimingLayerDetails(
    context: LyricLineContext,
    layers: LyricTimingLayers,
    trackDurationMs: Long?,
    showRawTiming: Boolean,
) {
    val line = context.current
    val source = layers.normalized.source
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = if (showRawTiming) "时间层：原始时间" else "时间层：规范化时间",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("timing_layer_label"),
        )
        if (showRawTiming) {
            Text(
                text = "原始开始：${formatLyricTime(layers.raw.startTimeMs)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("raw_start_time"),
            )
            Text(
                text = layers.raw.endTimeMs
                    ?.let { "原始结束：${formatLyricTime(it)}" }
                    ?: "原始结束：无原始结束时间",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("raw_end_time"),
            )
        } else {
            Text(
                text = "规范化开始：${formatLyricTime(layers.normalized.startTimeMs)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("normalized_start_time"),
            )
            Text(
                text = "规范化结束：${formatLyricTime(layers.normalized.endTimeMs)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("normalized_end_time"),
            )
        }
        Text(
            text = "结束时间来源：${source.presentation().label}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag(source.presentation().testTag),
        )
        if (source == LyricTimingSource.DERIVED) {
            // A derived end can come from the next line, the track duration or
            // the line's own start; say which one.
            Text(
                text = "推导依据：" + endTimeBasis(
                    rawEndTimeMs = layers.raw.endTimeMs,
                    normalizedEndTimeMs = layers.normalized.endTimeMs,
                    nextStartTimeMs = context.next?.startTimeMs,
                    trackDurationMs = trackDurationMs,
                ),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("timing_derivation_basis"),
            )
        }
        Text(
            text = if (layers.hasWordTiming) {
                "逐词时间：${layers.wordTimingSegmentCount} 段（只读，未改写原始时间）"
            } else {
                "逐词时间：无"
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("word_timing_summary"),
        )
        if (line.validityState == LyricLineValidityState.INVALID_TIMING.storageKey) {
            Text(
                text = "时间轴无效：请检查该行的原始 LRC 时间戳",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("invalid_timing_warning"),
            )
        }
    }
}

@Composable
private fun LyricLineRow(
    context: LyricLineContext,
    selected: Boolean,
    showRawTiming: Boolean,
    onClick: () -> Unit,
    previewEnabled: Boolean,
    previewing: Boolean,
    loopEnabled: Boolean,
    onPreview: () -> Unit,
    onToggleLoop: () -> Unit,
) {
    val line = context.current
    val layers = remember(line) { LyricTimingLayers.from(line) }
    val timeText = if (showRawTiming) {
        val end = layers.raw.endTimeMs?.let { formatLyricTime(it) } ?: "无原始结束时间"
        "${formatLyricTime(layers.raw.startTimeMs)} → $end"
    } else {
        "${formatLyricTime(layers.normalized.startTimeMs)} → " +
            formatLyricTime(layers.normalized.endTimeMs)
    }
    val invalidTiming = line.validityState == LyricLineValidityState.INVALID_TIMING.storageKey
    Column(modifier = Modifier.fillMaxWidth()) {
        // Selection stays on this node so the row keeps reporting selected
        // semantics, while the playback buttons below are not merged into it.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectable(
                    selected = selected,
                    role = Role.Button,
                    onClick = onClick,
                )
                .background(
                    if (selected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                )
                .padding(8.dp)
                .testTag("lyric_line_${line.lineOrder}"),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = line.normalizedText.ifBlank { "（空行）" },
                style = if (selected) {
                    MaterialTheme.typography.titleMedium
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.testTag("lyric_line_text_${line.lineOrder}"),
            )
            Text(
                text = timeText,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("lyric_line_time_${line.lineOrder}"),
            )
            Text(
                text = "来源：${layers.normalized.source.presentation().label}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("line_timing_source_${line.lineOrder}"),
            )
            if (invalidTiming) {
                Text(
                    text = "时间轴无效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("line_invalid_timing_${line.lineOrder}"),
                )
            }
        }
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onPreview,
                enabled = previewEnabled || previewing,
                modifier = Modifier.testTag("play_line_${line.lineOrder}"),
            ) {
                Text(if (previewing) "停止预览" else "播放原句")
            }
            TextButton(
                onClick = onToggleLoop,
                enabled = previewEnabled || previewing,
                modifier = Modifier.testTag("loop_line_${line.lineOrder}"),
            ) {
                Text(if (loopEnabled) "单句循环：开" else "单句循环：关")
            }
        }
        if (!previewEnabled && invalidTiming) {
            Text(
                text = "时间轴无效，无法播放该句切片：请先修正该行的 LRC 时间戳。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .testTag("line_play_unavailable_${line.lineOrder}"),
            )
        }
    }
}

/** A line can be clipped only with a usable, non-empty normalized range. */
private fun isPreviewable(line: LyricLineEntity): Boolean =
    line.validityState != LyricLineValidityState.INVALID_TIMING.storageKey &&
        line.endTimeMs > line.startTimeMs

private fun mediaHealthStateOf(storageKey: String): MediaHealthState? =
    MediaHealthState.entries.firstOrNull { it.storageKey == storageKey }

private fun mediaHealthLabel(health: MediaHealthState): String = when (health) {
    MediaHealthState.HEALTHY -> "可用"
    MediaHealthState.NOT_PERSISTABLE -> "可播放，但重启后可能需要重新关联"
    MediaHealthState.STALE_PERMISSION -> "权限失效"
    MediaHealthState.ERROR -> "文件错误"
    MediaHealthState.PENDING -> "待检查"
}

/**
 * Position is only meaningful where playback is stopped: while the full song is
 * playing the state carries the position it started from, not the live one, so
 * showing it would freeze the label at the resume point.
 */
private fun mainStateLabel(state: PlaybackState): String = when (state) {
    PlaybackState.Idle -> "全曲：未播放"
    is PlaybackState.PlayingMain -> "全曲：播放中"
    is PlaybackState.MainPaused ->
        "全曲：已暂停（${formatLyricTime(state.positionMs)}）"
    is PlaybackState.MainPausedForPreview ->
        "全曲：已暂停（${formatLyricTime(state.resumePositionMs)}）"
    is PlaybackState.Previewing -> "全曲：已暂停（预览中）"
    is PlaybackState.Error -> "全曲：播放出错"
}

private fun previewStatusLabel(state: PlaybackState): String {
    val previewing = state as? PlaybackState.Previewing ?: return "未在预览"
    val range = "${formatLyricTime(previewing.startMs)} → ${formatLyricTime(previewing.endMs)}"
    return if (previewing.loop) "预览中：循环（$range）" else "预览中：单句（$range）"
}

private fun stageLabel(stage: PlaybackStage): String = when (stage) {
    PlaybackStage.MAIN -> "整曲"
    PlaybackStage.PREVIEW -> "原句切片"
}
