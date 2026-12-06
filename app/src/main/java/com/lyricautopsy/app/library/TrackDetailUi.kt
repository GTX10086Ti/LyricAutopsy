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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource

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
 * Track detail: current lyric line plus previous/next context, line selection
 * and the raw/normalized timing layers.
 *
 * Data arrives as a Flow from the data layer ([LyricLineDataSource]) and is
 * collected with `collectAsState`, so no composable queries the database during
 * recomposition. Playback is out of scope (T05).
 */
@Composable
fun TrackDetailScreen(
    track: TrackDetailIdentity,
    lyricLineDataSource: LyricLineDataSource,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contextFlow = remember(track.trackId, lyricLineDataSource) {
        lyricLineDataSource.observeLyricLineContexts(track.trackId)
    }
    // null = not emitted yet, so an empty library is never reported before load.
    val contexts by contextFlow.collectAsState(initial = null)
    // Selection and the timing-layer choice survive process recreation.
    var selectedIndex by rememberSaveable(track.trackId) { mutableStateOf(0) }
    var showRawTiming by rememberSaveable(track.trackId) { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TrackDetailHeader(identity = track, onBack = onBack)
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
                // A shrinking line list can leave the saved index past the end.
                selectedIndex = selectedIndex.coerceIn(0, lines.lastIndex),
                onSelectIndex = { selectedIndex = it },
                trackDurationMs = track.trackDurationMs,
                showRawTiming = showRawTiming,
                onToggleRawTiming = { showRawTiming = it },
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

@Composable
private fun LyricLineBrowser(
    contexts: List<LyricLineContext>,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
    trackDurationMs: Long?,
    showRawTiming: Boolean,
    onToggleRawTiming: (Boolean) -> Unit,
) {
    val selected = contexts[selectedIndex]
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
                LyricLineRow(
                    context = context,
                    selected = index == selectedIndex,
                    showRawTiming = showRawTiming,
                    onClick = { onSelectIndex(index) },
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

/** Current line: larger type, bold weight and a text marker, never color alone. */
@Composable
private fun CurrentLineBlock(line: LyricLineEntity, modifier: Modifier = Modifier) {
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
            text = line.normalizedText.ifBlank { "（空行）" },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.testTag("current_lyric_text"),
        )
    }
}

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
        if (line.validityState == LyricLineValidityState.INVALID_TIMING.storageKey) {
            Text(
                text = "时间轴无效",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("line_invalid_timing_${line.lineOrder}"),
            )
        }
    }
}
