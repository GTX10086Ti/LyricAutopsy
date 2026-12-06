package com.lyricautopsy.app.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlin.random.Random

/**
 * The two browsing modes of the detail screen. Lyrics is the default, so every
 * T04/T05/T06/T07 behaviour is unchanged until the learner asks for lexemes.
 */
private const val MODE_LYRICS = false
private const val MODE_LEXEMES = true

/** `0` is not a lexeme id, so it doubles as "no card is expanded". */
private const val NO_EXPANDED_LEXEME = 0L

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
 *
 * The screen has two modes over one data layer: the per-line lyric browser (the
 * default, unchanged since T04) and the single-song lexeme browser. Lexeme
 * browsing is strictly read-only — it never writes Review State/Event rows, so
 * the global SRS due dates are untouched by opening, expanding or previewing a
 * word. [sessionShuffleSeed] is the session's shuffle seed; it is injectable for
 * tests and otherwise random once per opened song.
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
    sessionShuffleSeed: Long = Random.Default.nextLong(),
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
    // Mode, shuffle seed and the expanded card are session state: the seed is
    // drawn once per opened song and saved, so a process recreation restores the
    // same order instead of re-shuffling under the learner.
    var lexemeMode by rememberSaveable(track.trackId) { mutableStateOf(MODE_LYRICS) }
    val sessionSeed by rememberSaveable(track.trackId) { mutableStateOf(sessionShuffleSeed) }
    var expandedLexemeId by rememberSaveable(track.trackId) {
        mutableStateOf(NO_EXPANDED_LEXEME)
    }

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

    // One flat, already ordered projection for the whole song. It is collected
    // only in lexeme mode: the per-line browser never opens this query, so
    // reading lyrics does not keep a full-song projection live. null = not
    // emitted yet, so "0 词条" is never flashed before the first load.
    var trackLexemes by remember(track.trackId) {
        mutableStateOf<List<LineLexeme>?>(null)
    }
    LaunchedEffect(track.trackId, lexemeDataSource, lexemeMode) {
        val source = lexemeDataSource
        if (!lexemeMode || source == null) return@LaunchedEffect
        source.observeTrackLexemes(track.trackId).collect { trackLexemes = it }
    }
    // Group + shuffle once per emitted projection (and per seed), not on every
    // recomposition or mode toggle.
    val orderedLexemes = remember(trackLexemes, sessionSeed) {
        trackLexemes?.let { stableShuffle(groupTrackLexemes(it), sessionSeed) }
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
            lexemeMode = lexemeMode,
            onSelectMode = { requested ->
                // A mode change never writes: it only swaps which projection of
                // the same song is on screen. Any in-flight preview belongs to
                // the mode being left, so it stops rather than playing on
                // unseen (spec Playback: leaving the card/mode stops the clip).
                if (requested != lexemeMode) {
                    playback?.stopPreview()
                    expandedLexemeId = NO_EXPANDED_LEXEME
                    lexemeMode = requested
                }
            },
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
        if (lexemeMode) {
            val rows = trackLexemes
            when {
                rows == null -> Text(
                    text = "正在加载词条…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("lexemes_loading"),
                )
                rows.isEmpty() -> Text(
                    text = "本曲暂无可浏览的词条：需要带 LRC 的歌词与对应语言包。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("lexemes_empty"),
                )
                else -> LexemeBrowserSection(
                    lexemes = orderedLexemes.orEmpty(),
                    expandedLexemeId = expandedLexemeId,
                    // One card at a time: tapping the open card closes it, tapping
                    // another card moves the expansion instead of stacking cards.
                    // Either way the previous card's clip stops (spec Playback:
                    // a collapsed/switched card no longer previews).
                    onToggleExpanded = { lexemeId ->
                        playback?.stopPreview()
                        expandedLexemeId = if (expandedLexemeId == lexemeId) {
                            NO_EXPANDED_LEXEME
                        } else {
                            lexemeId
                        }
                    },
                    canPlayLine = canPlayAudio,
                    previewingLineId = (playbackState as? PlaybackState.Previewing)?.lineId,
                    onPlayLine = { occurrence ->
                        val previewing =
                            (playbackState as? PlaybackState.Previewing)?.lineId ==
                                occurrence.lyricLineId
                        when {
                            previewing -> playback?.stopPreview()
                            playback != null && audioUri != null &&
                                occurrence.lineEndMs > occurrence.lineStartMs -> {
                                playback.previewLine(
                                    PreviewRequest(
                                        trackId = track.trackId,
                                        lineId = occurrence.lyricLineId,
                                        uri = audioUri,
                                        startMs = occurrence.lineStartMs,
                                        endMs = occurrence.lineEndMs,
                                        // AC3 only requires the clip to play this
                                        // one line; looping is a lyric-per-line
                                        // control, never a silent card default.
                                        loop = false,
                                    ),
                                )
                            }
                        }
                    },
                    onBackToLyrics = { occurrence ->
                        // Locate by line id: lineOrder is not guaranteed to be a
                        // 0-based index, and a shrinking list must not crash.
                        val list = contexts
                        val located = list?.indexOfFirst {
                            it.current.lyricLineId == occurrence.lyricLineId
                        } ?: -1
                        val fallback = (occurrence.lineOrder - 1).coerceAtLeast(0)
                        val lastIndex = (list?.lastIndex ?: 0).coerceAtLeast(0)
                        selectedIndex =
                            (if (located >= 0) located else fallback).coerceIn(0, lastIndex)
                        expandedLexemeId = NO_EXPANDED_LEXEME
                        lexemeMode = MODE_LYRICS
                    },
                )
            }
        } else if (lines == null) {
            Text(
                text = "正在加载歌词…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lyric_lines_loading"),
            )
        } else if (lines.isEmpty()) {
            Text(
                text = "该歌曲没有歌词行；重新导入带 LRC 的歌曲后可逐句浏览。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lyric_lines_empty"),
            )
        } else {
            LyricLineBrowser(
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
private fun TrackDetailModeSwitch(
    lexemeMode: Boolean,
    onSelectMode: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.testTag("track_detail_mode_switch"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = !lexemeMode,
            onClick = { onSelectMode(MODE_LYRICS) },
            label = { Text("逐句") },
            modifier = Modifier.testTag("mode_lyrics"),
        )
        FilterChip(
            selected = lexemeMode,
            onClick = { onSelectMode(MODE_LEXEMES) },
            label = { Text("词条") },
            modifier = Modifier.testTag("mode_lexemes"),
        )
    }
}

/**
 * Single-song lexeme mode: a stable shuffled list of this song's learning units.
 *
 * The list is read-only browsing. Nothing here (and nothing it calls) persists a
 * review verdict, so global SRS due dates cannot move because a learner looked
 * at a word; Review State/Event is owned by the review tickets.
 */
@Composable
private fun LexemeBrowserSection(
    lexemes: List<BrowsedLexeme>,
    expandedLexemeId: Long,
    onToggleExpanded: (Long) -> Unit,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
) {
    val expandedIndex = lexemes.indexOfFirst { it.lexemeId == expandedLexemeId }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            // Position is 1-based for readers; 0 when nothing is expanded.
            text = if (expandedIndex >= 0) {
                "乱序 · 第 ${expandedIndex + 1} / ${lexemes.size} 个词条"
            } else {
                "乱序 · 共 ${lexemes.size} 个词条"
            },
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("lexeme_browser_summary"),
        )
        Text(
            text = "本次会话顺序固定；单曲浏览只读，不会改动全局复习计划。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("lexeme_browser_readonly_hint"),
        )
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("lexeme_browser"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items = lexemes, key = { it.lexemeId }) { lexeme ->
                LexemeContextCard(
                    lexeme = lexeme,
                    expanded = lexeme.lexemeId == expandedLexemeId,
                    canPlayLine = canPlayLine,
                    previewingLineId = previewingLineId,
                    onToggle = { onToggleExpanded(lexeme.lexemeId) },
                    onPlayLine = onPlayLine,
                    onBackToLyrics = onBackToLyrics,
                )
            }
        }
    }
}

/**
 * The shared lyric-context card, one lexeme per card.
 *
 * Collapsed it shows only the learning unit (head form, pronunciation, part of
 * speech, occurrence count). Expanded in place it adds the original line with
 * that Surface highlighted, the Surface itself, the meaning with its source and
 * the grammar state — the same card shape the global review screen will reuse.
 *
 * Only the header is the expand/collapse target: the expanded card contains its
 * own buttons, and keeping the toggle off them means pressing "试听原句" can
 * never collapse the card it belongs to.
 *
 * Expansion is state-driven ([expanded]) rather than an animated container, so
 * the expanded content is present in the semantics tree immediately.
 */
@Composable
private fun LexemeContextCard(
    lexeme: BrowsedLexeme,
    expanded: Boolean,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    onToggle: () -> Unit,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
) {
    // Keyed by the stable lexeme id, not the surface form: homographs across
    // languages or scripts can share a normalized form, so the id is the only
    // unique card key.
    val tagSuffix = lexeme.lexemeId
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .testTag("lexeme_card_$tagSuffix"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = lexeme.displayForm,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = lexemePronunciation(lexeme),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = "${lexeme.partOfSpeech ?: "词性未标注"} · 出现 " +
                        "${lexeme.occurrenceCount} 次",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = if (expanded) "▴ 收起语境" else "▾ 展开语境",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                LexemeContextExpansion(
                    lexeme = lexeme,
                    canPlayLine = canPlayLine,
                    previewingLineId = previewingLineId,
                    onPlayLine = onPlayLine,
                    onBackToLyrics = onBackToLyrics,
                )
            }
        }
    }
}

@Composable
private fun LexemeContextExpansion(
    lexeme: BrowsedLexeme,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
) {
    // The first occurrence is the representative context; a repeated word keeps
    // its other occurrences' ranges available for the review screen.
    val occurrence = lexeme.occurrences.first()
    val previewing = previewingLineId == occurrence.lyricLineId
    // The clip range is the one playback uses; a line with no usable range is
    // reported as unplayable instead of starting a silent zero-length preview.
    val playable = canPlayLine && occurrence.lineEndMs > occurrence.lineStartMs
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val highlightedLine = remember(
        occurrence.lineText,
        occurrence.utf16Start,
        occurrence.utf16End,
        highlightStyle,
    ) {
        buildHighlightedLine(
            text = occurrence.lineText.ifBlank { "（空行）" },
            spans = listOf(
                LexemeHighlightSpan(
                    utf16Start = occurrence.utf16Start,
                    utf16End = occurrence.utf16End,
                ),
            ),
            style = highlightStyle,
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_expanded"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "原句 · 第 ${occurrence.lineOrder} 句",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = highlightedLine,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("lexeme_context_line"),
        )
        Text(
            text = "Surface：${lexeme.surface}",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("lexeme_surface"),
        )
        // The base gloss and a genuine per-line sense are separate lines: the
        // dictionary meaning is what T06 wrote, while "此处（语境义）" only appears
        // when a GENERATED sense actually exists. A dictionary-sourced
        // occurrence meaning never renders as a contextual one.
        lexeme.dictionaryMeaning?.let { base ->
            Text(
                text = "基础释义：$base",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lexeme_base_meaning"),
            )
        }
        lexeme.contextualMeaning?.let { context ->
            Text(
                text = "此处（语境义）：$context",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lexeme_context_meaning"),
            )
        }
        Text(
            text = "释义来源：${lexeme.meaningSource.label}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("lexeme_meaning_source"),
        )
        // No Grammar Pack is installed, and that absence is a normal state: the
        // card says so in neutral (not error) text instead of flagging a failure.
        Text(
            text = GrammarHintState.NOT_GENERATED.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("grammar_state_none"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = { onPlayLine(occurrence) },
                enabled = playable || previewing,
                modifier = Modifier.testTag("lexeme_play_line"),
            ) {
                Text(if (previewing) "停止试听" else "试听原句")
            }
            TextButton(
                onClick = { onBackToLyrics(occurrence) },
                modifier = Modifier.testTag("lexeme_back_to_lyrics"),
            ) {
                Text("回到歌词")
            }
        }
        if (!playable && !previewing) {
            Text(
                text = "未关联音频或该句时间轴不可用，无法试听原句" +
                    "（歌词与学习进度不受影响）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("lexeme_play_unavailable"),
            )
        }
    }
}

/** Head form（reading）, else surface + IPA, else an explicit dash. */
private fun lexemePronunciation(lexeme: BrowsedLexeme): String {
    val reading = lexeme.reading?.takeIf { it.isNotBlank() }
    if (reading != null) return "（$reading）"
    val ipa = lexeme.ipa?.takeIf { it.isNotBlank() }
    return ipa ?: "—"
}

/**
 * Header row: back, the screen title and the mode switch.
 *
 * Both modes live in one row so switching never costs vertical space — the
 * lyric browser below is height-sensitive and must keep its T04 layout.
 */
@Composable
private fun TrackDetailHeader(
    identity: TrackDetailIdentity,
    lexemeMode: Boolean,
    onSelectMode: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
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
                text = "歌曲学习",
                style = MaterialTheme.typography.titleLarge,
                // The title is the only flexible child: it yields width to the
                // fixed back button and mode chips so both chips stay reachable
                // on a narrow screen or at a large font scale.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("track_detail_title"),
            )
            TrackDetailModeSwitch(
                lexemeMode = lexemeMode,
                onSelectMode = onSelectMode,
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
