package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.GrammarHintState
import com.lyricautopsy.app.library.LexemeCardActions
import com.lyricautopsy.app.library.LexemeHighlightSpan
import com.lyricautopsy.app.library.LexemeMeaningSource
import com.lyricautopsy.app.library.LexemeUserContentEditor
import com.lyricautopsy.app.library.buildHighlightedLine
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.usercontent.MeaningOrigin
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.effectiveMeaning
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The answer body of T12. It is rendered only by [ReviewDetailScreen] after a
 * judgement has been selected, never by the recall stage.
 *
 * Everything here is read through Flows supplied by the data layer: this
 * composable never queries Room or builds a player during recomposition.
 */
@Composable
internal fun ReviewDetailAnswer(
    lexemeId: Long,
    languageTag: String,
    // The judged lexeme's display form. Required because the mapping line is
    // part of the answer even when the selected language has no occurrence
    // left: only the contexts can be empty, never the word itself.
    headForm: String,
    contextsFlow: Flow<List<ReviewLexemeContext>>,
    modifier: Modifier = Modifier,
    userContentRepository: UserContentRepository? = null,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    playback: PlaybackController? = null,
    mixedReview: Boolean = false,
    onBackToLyrics: (ReviewLexemeContext) -> Unit = {},
    onOpenGrammarPack: (ReviewLexemeContext) -> Unit = {},
) {
    val contexts by remember(contextsFlow, languageTag) {
        contextsFlow.map { rows -> orderReviewContexts(rows, languageTag) }
    }.collectAsState(initial = emptyList())
    val audio by remember(contextsFlow, mediaSourceDataSource) {
        observeReviewTrackAudio(contextsFlow, mediaSourceDataSource)
    }.collectAsState(initial = emptyMap())
    val userContent by remember(userContentRepository, lexemeId) {
        observeReviewUserContent(userContentRepository, lexemeId)
    }.collectAsState(initial = null)
    val playbackStates = remember(playback) {
        playback?.state ?: MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    }
    val playbackState by playbackStates.collectAsState()
    val previewingLineId = (playbackState as? PlaybackState.Previewing)?.lineId
    // A failed line preview is the answer's own recoverable state: the verdict
    // already recorded, the lyrics and the review schedule are untouched, so it
    // only needs a retry here (T19).
    val previewError = (playbackState as? PlaybackState.Error)
        ?.takeIf { it.stage == PlaybackStage.PREVIEW }
    val scope = rememberCoroutineScope()

    val head = contexts.firstOrNull()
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
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth().testTag("review_detail_answer"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "词条详情",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("review_answer_title"),
        )
        if (previewError != null) {
            Text(
                text = "试听失败：${previewError.message}。歌词与复习进度未被修改。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("review_playback_error")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = { playback?.retryPreview() },
                enabled = playback != null,
                modifier = Modifier.testTag("review_playback_retry"),
            ) {
                Text("重试试听")
            }
        }
        if (mixedReview) {
            // Mixed review is an explicit mode: the language badge above plus
            // this line say exactly which partition the contexts came from.
            Text(
                text = "混合复习：本词只展示所选语言（$languageTag）的语境。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_mixed_notice"),
            )
        }
        // The mapping is part of the answer even when the selected language has
        // no occurrence left: an empty context list hides the word's contexts,
        // never its Surface → Lexeme mapping, so the fallback keeps the same
        // line shape with the surface side explicitly unknown.
        val mappingLabel = if (head != null) {
            surfaceToLexemeLabel(head)
        } else {
            surfaceFallbackLabel(headForm)
        }
        Text(
            text = mappingLabel,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("review_surface_lexeme"),
        )
        if (head == null) {
            Text(
                text = "当前语言暂无歌词语境。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_contexts_empty"),
            )
        } else {
            Text(
                text = "词性：${head.partOfSpeech ?: "词性未标注"}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("review_detail_part_of_speech"),
            )
            Text(
                text = reviewPronunciationLabel(head),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("review_detail_pronunciation"),
            )
            val (shownBase, origin) = effectiveMeaning(
                baseMeaning = head.dictionaryGloss(),
                override = userContent?.meaningOverride,
            )
            Text(
                text = when (origin) {
                    MeaningOrigin.USER_OVERRIDE -> "基础释义：$shownBase（用户纠正）"
                    MeaningOrigin.DICTIONARY -> "基础释义：$shownBase"
                    MeaningOrigin.NONE -> "基础释义：暂无释义"
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("review_detail_base_meaning"),
            )
            Text(
                // Same precedence as the library card: a per-line sense still
                // labels its own line; otherwise a correction outranks the
                // source label it replaces, and a total absence says so.
                text = "释义来源：" + when {
                    head.contextualSense() != null -> LexemeMeaningSource.CONTEXTUAL.label
                    origin == MeaningOrigin.USER_OVERRIDE -> MeaningOrigin.USER_OVERRIDE.label
                    else -> when {
                        head.dictionaryGloss() != null -> LexemeMeaningSource.DICTIONARY.label
                        else -> LexemeMeaningSource.NONE.label
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_meaning_source"),
            )
        }

        contexts.forEach { context ->
            ReviewDetailContextCard(
                context = context,
                audio = audio[context.trackId],
                playback = playback,
                previewing = previewingLineId == context.lyricLineId,
                onBackToLyrics = onBackToLyrics,
                onOpenGrammarPack = onOpenGrammarPack,
            )
        }

        if (actions != null) {
            LexemeUserContentEditor(
                lexemeId = lexemeId,
                content = userContent,
                actions = actions,
            )
        }
    }
}

/** One cross-song occurrence: original line, meaning source and three actions. */
@Composable
private fun ReviewDetailContextCard(
    context: ReviewLexemeContext,
    audio: ReviewTrackAudio?,
    playback: PlaybackController?,
    previewing: Boolean,
    onBackToLyrics: (ReviewLexemeContext) -> Unit,
    onOpenGrammarPack: (ReviewLexemeContext) -> Unit,
) {
    val playable = playback != null && audio is ReviewTrackAudio.Available &&
        context.lineEndMs > context.lineStartMs
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val highlightedLine: AnnotatedString = remember(
        context.lineText,
        context.utf16Start,
        context.utf16End,
        highlightStyle,
    ) {
        buildHighlightedLine(
            text = context.lineText.ifBlank { "（空行）" },
            spans = listOf(
                LexemeHighlightSpan(
                    utf16Start = context.utf16Start,
                    utf16End = context.utf16End,
                ),
            ),
            style = highlightStyle,
        )
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("review_detail_context_${context.occurrenceId}"),
    ) {
        // Read once: both the sense line and the source label depend on it.
        val sense = context.contextualSense()
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "歌曲：${SongDisplayName.title(context.trackTitle)} · 第 ${context.lineOrder} 句",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_context_track"),
            )
            Text(
                text = highlightedLine,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("review_context_line"),
            )
            sense?.let {
                Text(
                    text = "此处（语境义）：$it",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("review_context_meaning"),
                )
            }
            Text(
                text = "释义来源：" + when {
                    sense != null -> LexemeMeaningSource.CONTEXTUAL.label
                    else -> LexemeMeaningSource.DICTIONARY.label
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_context_meaning_source"),
            )
            Text(
                text = GrammarHintState.NOT_GENERATED.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_context_grammar_state"),
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = {
                        when {
                            previewing -> playback?.stopPreview()
                            playable -> {
                                playback?.previewLine(
                                    PreviewRequest(
                                        trackId = context.trackId,
                                        lineId = context.lyricLineId,
                                        uri = audio.uri,
                                        startMs = context.lineStartMs,
                                        endMs = context.lineEndMs,
                                        loop = false,
                                    ),
                                )
                            }
                        }
                    },
                    enabled = playable || previewing,
                    modifier = Modifier.testTag("review_context_play"),
                ) {
                    Text(if (previewing) "停止试听" else "试听原句")
                }
                TextButton(
                    onClick = { onBackToLyrics(context) },
                    modifier = Modifier.testTag("review_context_back_to_lyrics"),
                ) {
                    Text("回到歌词")
                }
                TextButton(
                    onClick = { onOpenGrammarPack(context) },
                    modifier = Modifier.testTag("review_context_grammar"),
                ) {
                    Text("语法提示")
                }
            }
            if (!playable && !previewing) {
                Text(
                    text = "未关联音频或该句时间轴不可用，无法试听原句" +
                        "（歌词与学习进度不受影响）。${audio?.let { (it as? ReviewTrackAudio.Unavailable)?.reason ?: "" } ?: ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("review_context_play_unavailable"),
                )
            }
        }
    }
}
