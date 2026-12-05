package com.lyricautopsy.app.trackbundle

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** Import-only preview of the standard Track Bundle. It never writes to storage. */
@Composable
fun TrackBundleSummarySection(
    summary: TrackBundleSummary?,
    modifier: Modifier = Modifier,
) {
    if (summary == null) return

    Card(modifier = modifier.fillMaxWidth().testTag("track_bundle_summary")) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Track Bundle 摘要",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = summary.title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_bundle_title"),
            )
            Text(
                text = summary.artist,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_bundle_artist"),
            )
            Text(
                text = summary.duration,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_bundle_duration"),
            )
            Text(
                text = summary.lyricLines,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_bundle_lyrics"),
            )
            Text(
                text = summary.missingFields,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("track_bundle_missing"),
            )
            Text(
                text = "草稿 ID：${summary.draftId}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("track_bundle_draft_id"),
            )
            if (summary.metadataError != null) {
                Text(
                    text = summary.metadataError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("track_bundle_metadata_error"),
                )
            }
            Text(
                text = "仅生成本地导入草稿，不会写入数据库",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
