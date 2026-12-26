package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.StatusNotice

data class ReviewNotice(
    val message: String,
    val testTag: String,
    val onDismiss: (() -> Unit)? = null,
)

@Composable
fun ReviewStageNotices(
    notices: List<ReviewNotice>,
) {
    notices.forEach { notice ->
        StatusNotice(
            message = notice.message,
            testTag = notice.testTag,
            onDismiss = notice.onDismiss,
            horizontalInset = 0.dp,
            verticalInset = 0.dp,
        )
    }
}

/**
 * The header shared by the recall and detail stages: language badge, one middle
 * label and the exit action.
 *
 * Both stages drew this Row line by line identically, so the layout lives in one
 * place. The test tags stay owned by the caller ([badgeTag], [centerTag],
 * [exitTag]) because each stage pins its own stable names for the UI tests;
 * [centerLabel] is nullable so a stage can keep a two-slot header later.
 */
@Composable
fun ReviewStageHeader(
    badgeLabel: String,
    badgeTag: String,
    centerLabel: String?,
    centerTag: String?,
    onExit: () -> Unit,
    exitTag: String,
    onOpenScope: (() -> Unit)? = null,
    scopeTag: String? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = badgeLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag(badgeTag),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onOpenScope != null && scopeTag != null) {
                    TextButton(
                        onClick = onOpenScope,
                        modifier = Modifier
                            .testTag(scopeTag)
                            .semantics { contentDescription = "调整学习范围" },
                    ) {
                        Text("范围")
                    }
                }
                TextButton(
                    onClick = onExit,
                    modifier = Modifier.testTag(exitTag),
                ) {
                    Text("退出")
                }
            }
        }
        if (centerLabel != null && centerTag != null) {
            Text(
                text = centerLabel,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(centerTag),
            )
        }
    }
}

/**
 * The empty state shared by both stages: one message and one way back.
 *
 * [modifier] is applied to the container so a stage that tags its root (detail
 * does, with `review_detail`) keeps that tag on the empty branch too.
 */
@Composable
fun ReviewEmptyState(
    message: String,
    messageTag: String,
    exitTag: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    notices: List<ReviewNotice> = emptyList(),
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .testTag(messageTag)
                .semantics { heading() },
        )
        ReviewStageNotices(notices)
        TextButton(
            onClick = onExit,
            modifier = Modifier.testTag(exitTag),
        ) {
            Text("返回复习首页")
        }
    }
}
