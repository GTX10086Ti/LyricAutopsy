package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.library.PracticePreferencesStore
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * "暂定判断：模糊" for [rating].
 *
 * Provisional on purpose: per the spec the judgement made before reading the
 * detail is only final once the next lexeme is requested (T11.5).
 */
fun provisionalRatingLabel(rating: ReviewRating): String = "暂定判断：${rating.label}"

/**
 * Title of the detail-page re-rating row, mirroring the prototype's
 * "改判：[认识][模糊][忘记]".
 *
 * The row itself has no separate "当前判断：X" line: which option is current is
 * carried by the row's button styles (filled for the current one) and by the
 * `selected` semantics state, and the head already spells the provisional
 * judgement out as text.
 */
const val RERATE_TITLE = "改判"

/** Test tag of the detail-page re-rating button for [rating]. */
fun reratingTestTag(rating: ReviewRating): String =
    "review_detail_rate_" + rating.slug

/** Label of the primary detail action that confirms the judgement. */
const val NEXT_LEXEME_LABEL = "下一词"

/** Test tag of the detail-page "下一词" button. */
const val NEXT_LEXEME_TEST_TAG = "review_detail_next"

/**
 * S5 detail stage: the minimal form owned by T11.3, the re-rating row owned by
 * T11.4 and the "下一词" action owned by T11.5.
 *
 * A judgement moves the session to `detail` with a provisional rating attached
 * to the current lexeme; [ReviewDetailAnswer] then renders the answer body
 * (mapping, pronunciation, meanings, cross-song contexts, grammar state and
 * user content). Re-rating (T11.4) changes the *provisional* value alone, and
 * "下一词" (T11.5) is the single action that confirms it. Nothing on this
 * screen writes a Review Event or Review State row.
 *
 * [lexemeId] is the id the judgement was recorded against, not "the first
 * remaining lexeme": entries can be re-emitted or a lexeme deleted while this
 * stage is open, and re-deriving the card would show the wrong word. Resolving
 * the bound id keeps the screen on the lexeme the user judged, and shows the
 * empty state when that lexeme no longer exists.
 *
 * [onRerate] reports a changed judgement; the caller only re-writes the
 * provisional value, so the stage stays `detail`, the queue is untouched and
 * the user is never advanced by a re-rating.
 *
 * [onNext] is the only path that produces a final result; per the spec ("The
 * final rating is recorded only on next") the caller confirms the current
 * provisional value, completes this lexeme and moves on. The button is the
 * primary action of the stage, drawn full width below the re-rating row like
 * the prototype's `[下一词]`.
 *
 * Exiting (`onExit`) *semantics*: the button leaves detail and returns to the
 * review home. It records nothing — no Review Event, no Review State, no
 * completion — so the provisional judgement is discarded and the same queue is
 * shown again on re-entry. Exiting is not "next".
 */
@Composable
fun ReviewDetailScreen(
    queue: ReviewQueueState,
    entries: List<ReviewLexemeEntry>,
    rating: ReviewRating,
    lexemeId: Long,
    onExit: () -> Unit,
    onRerate: (ReviewRating) -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    // T12 seams. Defaults keep the T11 state-machine tests usable without a
    // database, a player or a user-content layer; production supplies all of
    // them through ReviewHomeScreen -> LyricAutopsyApp.
    contextsFlow: Flow<List<ReviewLexemeContext>> = flowOf(emptyList()),
    userContentRepository: UserContentRepository? = null,
    /** Ticket 06: reactive imported-dictionary fallback for the revealed answer. */
    importedFieldsLookup: ImportedFieldsLookup? = null,
    /** Ticket 04: the bound lexeme row, so a created entry shows its saved snapshot. */
    lexemeRecordFlow: Flow<com.lyricautopsy.app.data.LexemeEntity?> = flowOf(null),
    /** Ticket 04: writes the learner-written recall cue of a created entry. */
    lexemeLibraryRepository: com.lyricautopsy.app.library.LexemeLibraryRepository? = null,
    onPersonalAudioAttached: () -> Unit = {},
    /** Ticket 05 seam: tests observe selection copies; production uses the platform clipboard. */
    selectionClipboard: com.lyricautopsy.app.library.SelectionClipboard? = null,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    /** Ticket 32: recording durations for this answer's cross-song contexts. */
    trackDurations: Flow<Map<Long, Long>> = flowOf(emptyMap()),
    playback: PlaybackController? = null,
    mixedReview: Boolean = false,
    practicePreferencesStore: PracticePreferencesStore? = null,
    /** Ticket 17 seam: settings document hand-off for the shared dialog. */
    practicePreferencesTransfer: com.lyricautopsy.app.library.PracticePreferencesTransfer? = null,
    practiceClipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
    /** Ticket 12 seam: validated word timings for the revealed answer. */
    practiceWordTimingSource: com.lyricautopsy.app.library.PracticeWordTimingSource =
        com.lyricautopsy.app.library.EnhancedLrcWordTimingSource,
    /** Ticket 22: the app-wide preparation seam handed to the revealed answer. */
    practiceWaveformRepository: com.lyricautopsy.app.library.PracticeWaveformRepository? = null,
    /** Ticket 37 seam: the shared audition debouncer for the answer's cards. */
    boundaryAuditionScheduler: com.lyricautopsy.app.playback.BoundaryAuditionScheduler? = null,
    onBackToLyrics: (ReviewLexemeContext) -> Unit = {},
    onOpenGrammarPack: (ReviewLexemeContext) -> Unit = {},
    notices: List<ReviewNotice> = emptyList(),
    /** Ticket 16: opens the scope editor without touching the frozen session. */
    onOpenScope: (() -> Unit)? = null,
    lexemePronunciation: LexemePronunciation? = null,
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    onOpenPersonalPronunciationImport: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
) {
    val card = remember(queue, entries, lexemeId) {
        recallCardOf(queue = queue, entries = entries, lexemeId = lexemeId)
    }
    if (card == null) {
        ReviewEmptyState(
            message = "当前没有到期词条",
            messageTag = "review_detail_empty",
            exitTag = "review_detail_empty_exit",
            onExit = onExit,
            modifier = modifier.testTag("review_detail"),
            notices = notices,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("review_detail"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReviewStageHeader(
            badgeLabel = card.badgeLabel,
            badgeTag = "review_detail_language",
            centerLabel = provisionalRatingLabel(rating),
            centerTag = "review_detail_provisional",
            onExit = { playback?.stopPreview(); onExit() },
            exitTag = "review_detail_exit",
            onOpenScope = onOpenScope,
            scopeTag = "review_detail_scope",
        )

        Text(
            text = card.normalizedForm,
            style = MaterialTheme.typography.displaySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 24.dp)
                .testTag("review_detail_lexeme")
                .semantics {
                    heading()
                    contentDescription = card.contentDescription
                },
        )
        ReviewStageNotices(notices)

        // Re-rating (T11.4): the same three options as recall, but here they
        // rewrite the provisional value only. The current option is drawn as a
        // filled tonal button and the others as outlined ones, so the selection
        // is carried by shape/fill and not by colour alone; the `selected`
        // semantics state is exposed for assistive technology.
        Text(
            text = RERATE_TITLE,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier
                .padding(top = 16.dp)
                .testTag("review_detail_rerate_title"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ReviewRating.entries.forEach { option ->
                val isCurrent = option == rating
                val buttonModifier = Modifier
                    .weight(1f)
                    .testTag(reratingTestTag(option))
                    .semantics {
                        contentDescription = "${option.label}：${option.description}"
                        selected = isCurrent
                    }
                if (isCurrent) {
                    FilledTonalButton(onClick = { onRerate(option) }, modifier = buttonModifier) {
                        Text(option.label)
                    }
                } else {
                    OutlinedButton(onClick = { onRerate(option) }, modifier = buttonModifier) {
                        Text(option.label)
                    }
                }
            }
        }

        // "下一词": the primary action of the detail. Only this click confirms
        // the provisional judgement, so it is a full-width filled button below
        // the re-rating row — not a variant of "退出", which records nothing.
        Button(
            // Advancing is the only review write. Old practice audio must be
            // gone before the final rating is handed to the caller.
            onClick = { playback?.stopPreview(); onNext() },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(NEXT_LEXEME_TEST_TAG),
        ) {
            Text(NEXT_LEXEME_LABEL)
        }

        // T12 answer body: only reachable after a judgement put this screen in
        // the detail stage. The recall stage never renders this composable.
        ReviewDetailAnswer(
            lexemeId = lexemeId,
            languageTag = card.languageTag,
            contextsFlow = contextsFlow,
            userContentRepository = userContentRepository,
            normalizedForm = card.normalizedForm,
            importedFieldsLookup = importedFieldsLookup,
            lexemeRecordFlow = lexemeRecordFlow,
            lexemeLibraryRepository = lexemeLibraryRepository,
            selectionClipboard = selectionClipboard,
            mediaSourceDataSource = mediaSourceDataSource,
            trackDurations = trackDurations,
            playback = playback,
            mixedReview = mixedReview,
            practicePreferencesStore = practicePreferencesStore,
            practicePreferencesTransfer = practicePreferencesTransfer,
            practiceClipDao = practiceClipDao,
            practiceWordTimingSource = practiceWordTimingSource,
            practiceWaveformRepository = practiceWaveformRepository,
            boundaryAuditionScheduler = boundaryAuditionScheduler,
            onBackToLyrics = onBackToLyrics,
            onOpenGrammarPack = onOpenGrammarPack,
            lexemePronunciation = lexemePronunciation,
            lexemePronunciationPreferences = lexemePronunciationPreferences,
            onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
            onOpenPronunciationManagement = onOpenPronunciationManagement,
            onOpenPronunciationLibrary = onOpenPronunciationLibrary,
            onPersonalAudioAttached = onPersonalAudioAttached,
        )

        // Still true after the answer is shown: opening detail or re-rating
        // records nothing, only "下一词" confirms the provisional judgement.
        Text(
            text = "点「下一词」后才记录最终评定。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_detail_pending_note"),
        )
    }
}
