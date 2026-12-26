package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.study.TrackScopeSummary
import com.lyricautopsy.app.study.markedSpans
import com.lyricautopsy.app.study.studyScopeSummaryText
import com.lyricautopsy.app.study.studyScopeZeroReason

/**
 * Custom semantics key with the surfaces of the Occurrences currently drawn
 * with a study underline. It lets accessibility/instrumented tests observe the
 * marker decision without depending on pixels or color.
 */
val StudyMarkedTextsKey = SemanticsPropertyKey<List<String>>("StudyMarkedTexts") { _, newer -> newer }
var SemanticsPropertyReceiver.studyMarkedTexts by StudyMarkedTextsKey

/**
 * Builds an original lyric line's [AnnotatedString] with the study underline
 * only on eligible Occurrences (including repeats). Returns the annotated text
 * and the marked surfaces for [StudyMarkedTextsKey]; non-marked words stay
 * ordinary text and translations never pass through this helper.
 */
internal fun studyMarkedAnnotatedLine(
    text: String,
    lexemes: List<LineLexeme>,
    markedLexemeIds: Set<Long>,
    showMarkers: Boolean,
    style: SpanStyle,
): Pair<AnnotatedString, List<String>> {
    if (!showMarkers) return AnnotatedString(text) to emptyList()
    val spans = markedSpans(lexemes, markedLexemeIds, text)
    val annotated = buildAnnotatedString {
        append(text)
        for (span in spans) {
            addStyle(style, span.utf16Start, span.utf16End)
        }
    }
    val surfaces = spans.map { text.substring(it.utf16Start, it.utf16End) }
    return annotated to surfaces
}

/**
 * Ticket 15 · Reader controls beneath the 逐句 / 词条 tabs.
 *
 * Shows the active version's in-Song scope summary (which opens the shared
 * scope editor), the persisted 学习标记 switch, and a reason plus adjustment
 * action when zero Occurrences are eligible. It never hides lyrics, lookup or
 * line selection, and it does not touch playback or selection state.
 */
@Composable
internal fun StudyReaderControls(
    summary: TrackScopeSummary?,
    markersEnabled: Boolean,
    onMarkersEnabledChange: (Boolean) -> Unit,
    onOpenScope: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("study_reader_controls"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val summaryText = summary?.let(::studyScopeSummaryText) ?: "学习范围加载中…"
        if (onOpenScope != null) {
            TextButton(
                onClick = onOpenScope,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("study_scope_summary")
                    .semantics { contentDescription = "学习范围摘要，点击调整学习范围" },
            ) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("study_scope_summary")
                    .padding(horizontal = 4.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "学习标记",
                style = MaterialTheme.typography.bodyMedium,
            )
            Switch(
                checked = markersEnabled,
                onCheckedChange = onMarkersEnabledChange,
                modifier = Modifier
                    .testTag("study_marker_toggle")
                    .semantics { contentDescription = "学习标记" },
            )
        }
        summary?.let { current ->
            val reason = studyScopeZeroReason(current)
            if (reason != null) {
                Text(
                    text = reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = 4.dp)
                        .testTag("study_scope_zero_reason"),
                )
                if (onOpenScope != null) {
                    OutlinedButton(
                        onClick = onOpenScope,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("study_scope_adjust"),
                    ) {
                        Text("调整学习范围")
                    }
                }
            }
        }
    }
}
