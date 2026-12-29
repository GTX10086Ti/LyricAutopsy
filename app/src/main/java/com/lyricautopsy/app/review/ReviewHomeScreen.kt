package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.PracticePreferencesStore
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.study.LearningScopeDialog
import com.lyricautopsy.app.study.LearningScopeRepository
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * S4 review home: one language at a time by default, mixed review only as an
 * explicit secondary action. Counts and candidate lexemes arrive as Flow from
 * [ReviewRepository]; this composable never touches Room during recomposition.
 */
@Composable
fun ReviewHomeScreen(
    repository: ReviewRepository?,
    modifier: Modifier = Modifier,
    // Test seam: production always starts from a null (no) session queue, but a
    // restored process may come back with a saved queue while entries reload.
    initialQueue: ReviewQueueState? = null,
    // T11.6 seam: every confirmed judgement is handed to the caller here, which
    // is where the app appends the Review Event. The default records nothing so
    // the screen stays usable without a database (tests, previews); wiring it
    // does not change the state machine below.
    onFinalResult: (ReviewFinalResult) -> Unit = {},
    // Called when a fresh round starts, so the caller can drop a stale
    // "not recorded" notice from the previous round.
    onRoundStart: () -> Unit = {},
    // T11.8 clock seam: when a recall page is shown and when a rating/next is
    // pressed, so the response time in the event is measured from real instants.
    // A parameter instead of a `System.currentTimeMillis()` call inside, so a
    // test can step the clock by an exact amount and assert the stored
    // difference.
    now: () -> Long = { System.currentTimeMillis() },
    // T12 seams, all optional so the T11 UI contracts still run with only a
    // FakeReviewRepository. They are read-only sources plus two navigation
    // callbacks; none of them can write a Review Event or Review State.
    userContentRepository: UserContentRepository? = null,
    /** Ticket 06: reactive imported-dictionary fallback for revealed answers. */
    importedFieldsLookup: ImportedFieldsLookup? = null,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    playback: PlaybackController? = null,
    /** Ticket 08: the same preference store song detail uses. */
    practicePreferencesStore: PracticePreferencesStore? = null,
    /** Ticket 09: the shared clip store; saving never submits a rating. */
    practiceClipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
    /** Ticket 12 seam: validated word timings for the revealed answer. */
    practiceWordTimingSource: com.lyricautopsy.app.library.PracticeWordTimingSource =
        com.lyricautopsy.app.library.EnhancedLrcWordTimingSource,
    /**
     * Ticket 22: the same preparation seam song detail uses, so a recording
     * prepared for 学歌 is reopened in review without a second decode.
     */
    practiceWaveformRepository: com.lyricautopsy.app.library.PracticeWaveformRepository? = null,
    /** Ticket 37 seam: the shared audition debouncer for the revealed answer. */
    boundaryAuditionScheduler: com.lyricautopsy.app.playback.BoundaryAuditionScheduler? = null,
    onOpenReviewLyricLine: (ReviewLexemeContext) -> Unit = {},
    onOpenReviewGrammarPack: (ReviewLexemeContext) -> Unit = {},
    onFocusedDestinationChanged: (Boolean) -> Unit = {},
    showTitle: Boolean = true,
    notices: List<ReviewNotice> = emptyList(),
    library: Flow<List<LibraryTrack>>? = null,
    /** Ticket 13: language cards open the shared learning-scope editor. */
    scopeRepository: LearningScopeRepository? = null,
    /** Ticket 04: reads the bound lexeme row for the revealed answer (created snapshots). */
    lexemeDao: com.lyricautopsy.app.data.LexemeDao? = null,
    /** Ticket 04: writes the learner-written recall cue of a created entry. */
    lexemeLibraryRepository: com.lyricautopsy.app.library.LexemeLibraryRepository? = null,
    lexemePronunciation: com.lyricautopsy.app.pronunciation.LexemePronunciation? = null,
    lexemePronunciationPreferences: com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences? = null,
    onOpenPersonalPronunciationImport: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
    onPersonalAudioAttached: () -> Unit = {},
) {
    var scopeLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    // The instant the "due" count is computed at. Held per home visit rather than
    // per process: a `dueAt` can pass while the home stays composed, and a Flow
    // created once would keep asking about the old instant for its whole life.
    // Plain `remember`, not `rememberSaveable`: a restored stale instant is
    // exactly the bug this exists to avoid.
    var dueReferenceTime by remember { mutableStateOf(System.currentTimeMillis()) }
    val summariesFlow: Flow<List<ReviewLanguageSummary>> = remember(
        repository,
        dueReferenceTime,
    ) {
        repository?.observeLanguageSummaries(dueReferenceTime) ?: flowOf(emptyList())
    }
    val entriesFlow: Flow<List<ReviewLexemeEntry>> = remember(repository, dueReferenceTime) {
        repository?.observeLexemeEntries(dueReferenceTime) ?: flowOf(emptyList())
    }
    val summaries: List<ReviewLanguageSummary>? by
        summariesFlow.collectAsState(initial = null as List<ReviewLanguageSummary>?)
    // Null until entries actually arrive. The session queue is restored
    // synchronously from saved state while this Flow comes back asynchronously,
    // so "not loaded yet" must never look like "nothing left to review".
    // The cast only pins the state type: a bare `null` would infer `Nothing?`.
    val entries: List<ReviewLexemeEntry>? by
        entriesFlow.collectAsState(initial = null as List<ReviewLexemeEntry>?)
    val startScope = androidx.compose.runtime.rememberCoroutineScope()

    // Session: created by an explicit click, never rebuilt by a recomposition.
    // T11.3 holds the stage and the provisional rating here instead of a bare
    // queue, so recall → detail survives process recreation without a nav graph.
    var session by rememberSaveable(stateSaver = ReviewSessionStateSaver) {
        // A restored queue starts with *no* display instant: the recall page it
        // leads to is shown by this composition (and only once the entries have
        // arrived), so the effect below stamps it. Reusing a saved instant
        // would charge the time spent off the device to the learner's response
        // time.
        mutableStateOf(initialQueue?.let { ReviewSessionState(it) })
    }
    // Ticket 16: the lexeme snapshot a started session renders from. Scope
    // edits re-emit the live entries Flow, so the session freezes its own
    // identities/forms and keeps the current card readable even after it
    // leaves the next queue. Empty means "no frozen snapshot yet" (a restored
    // initialQueue test seam or a session that never captured entries), in
    // which case the live entries are used as before.
    var sessionEntries by rememberSaveable(stateSaver = ReviewSessionEntriesSaver) {
        mutableStateOf(emptyList<ReviewLexemeEntry>())
    }
    // Set only when "下一词" left no renderable card (T11.5): the spec returns to
    // the review home on completion, so the finished state is a notice here
    // instead of a separate screen. Saving it keeps the notice across
    // recreation, and starting a new round clears it.
    var completionNotice by rememberSaveable { mutableStateOf(false) }
    var confirmPendingExit by rememberSaveable { mutableStateOf(false) }

    // Re-reads the wall clock when the user comes back to the home, so a lexeme
    // whose `dueAt` passed during the round counts as due again. Only on a
    // *return*: the first composition already took the clock above, and
    // rewriting it there would recreate the Flow (blanking the counts for a
    // frame) without changing any number.
    var wasInSession by remember { mutableStateOf(false) }
    LaunchedEffect(session == null) {
        if (session != null) {
            wasInSession = true
        } else if (wasInSession) {
            wasInSession = false
            dueReferenceTime = System.currentTimeMillis()
        }
    }

    // Ticket 16: while a session is active it renders from its frozen snapshot
    // (when one was captured) instead of the live scope-filtered entries Flow.
    val currentEntries: List<ReviewLexemeEntry>? =
        if (session != null && sessionEntries.isNotEmpty()) sessionEntries else entries

    // A recall page with no display instant — restored from a save, or reached
    // while the entries were still loading — starts its measurement here, when
    // the page is actually on screen (T11.8). Otherwise the learner would be
    // charged for the hours the app spent in the background or for the database
    // load. Keyed on the condition itself so it stamps exactly once: the write
    // makes the condition false, and holding the key (instead of running on
    // every recomposition) keeps the instant from moving per frame.
    val recallAwaitingShownAt = currentEntries != null && session.let {
        it != null && it.stage == ReviewStage.RECALL && it.recallShownAt == null
    }
    LaunchedEffect(recallAwaitingShownAt) {
        if (recallAwaitingShownAt) {
            session = session?.let { current ->
                if (current.stage == ReviewStage.RECALL && current.recallShownAt == null) {
                    current.copy(recallShownAt = now())
                } else {
                    current
                }
            }
        }
    }

    // Confirms the current judgement and moves on. The only path that produces a
    // final result: Next continues with the next lexeme's recall state,
    // Completed drops the session and shows the completion notice on the home.
    // A detail that is not renderable (or an already-advanced session) yields
    // null, which leaves the state untouched instead of faking an advance.
    // What "next" means for a loader that has not finished (and why completion
    // is "no renderable card", not "empty queue") is decided in
    // `nextStepAfterAdvance`.
    fun handleAdvance() {
        // The advance instant is both "when this card was confirmed" and when the
        // next recall page comes up, so the next response time starts here.
        when (val advanced = session?.advance(advanceAt = now())) {
            is ReviewAdvance.Next -> {
                onFinalResult(advanced.result)
                when (val step = nextStepAfterAdvance(advanced, currentEntries)) {
                    is ReviewNextStep.Show -> session = step.session
                    ReviewNextStep.Complete -> {
                        session = null
                        sessionEntries = emptyList()
                        completionNotice = true
                    }
                }
            }
            is ReviewAdvance.Completed -> {
                onFinalResult(advanced.result)
                session = null
                sessionEntries = emptyList()
                completionNotice = true
            }
            null -> Unit
        }
    }

    // A home count can go stale while the screen is open. At the actual tap,
    // take a new clock instant and read both the candidates and summary using
    // that same instant. Never turn a stale enabled button into an empty round.
    fun startFresh(mode: ReviewQueueMode, languageTag: String? = null) {
        val instant = now()
        dueReferenceTime = instant
        startScope.launch {
            val freshEntries = repository?.observeLexemeEntries(instant)?.first()
                ?: entries.orEmpty()
            val freshSummaries = repository?.observeLanguageSummaries(instant)?.first()
                ?: emptyList()
            val eligible = if (mode == ReviewQueueMode.SINGLE) {
                freshEntries.filter { it.languageTag == languageTag }
            } else {
                freshEntries
            }
            if (eligible.isEmpty()) return@launch
            if (mode == ReviewQueueMode.SINGLE &&
                freshSummaries.firstOrNull { it.tag == languageTag }
                    .let { it == null || it.due + it.newCount == 0 }
            ) return@launch
            completionNotice = false
            onRoundStart()
            sessionEntries = eligible
            session = ReviewSessionState(
                ReviewQueueState.fromEntries(eligible, mode, languageTag),
                recallShownAt = now(),
            )
        }
    }

    // Detail data is keyed on the *bound* lexeme and its language, not on the
    // queue's next id: a re-emitted entries list cannot swap the contexts under
    // a rating that was already given. Kept at the top level so the Flow is not
    // recreated inside a conditional branch.
    val current = session
    BackHandler(enabled = current != null) {
        if (current?.showsDetail == true) {
            confirmPendingExit = true
        } else {
            session = null
            sessionEntries = emptyList()
        }
    }
    if (confirmPendingExit && current?.showsDetail == true) {
        AlertDialog(
            onDismissRequest = { confirmPendingExit = false },
            title = { Text("退出本轮复习？") },
            text = { Text("当前评定尚未记录。已提交的评定会保留。") },
            confirmButton = {
                TextButton(
                    onClick = { confirmPendingExit = false },
                    modifier = Modifier.testTag("review_pending_exit_continue"),
                ) { Text("继续复习") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        confirmPendingExit = false
                        session = null
                        sessionEntries = emptyList()
                    },
                    modifier = Modifier.testTag("review_pending_exit_discard"),
                ) { Text("放弃这次评定并退出") }
            },
            modifier = Modifier.testTag("review_pending_exit_dialog"),
        )
    }
    LaunchedEffect(current != null) {
        onFocusedDestinationChanged(current != null)
    }
    val loadedEntries = currentEntries
    val detailLexemeId = current?.takeIf { it.showsDetail }?.currentLexemeId
    val detailLanguageTag = detailLexemeId?.let { id ->
        loadedEntries?.firstOrNull { it.lexemeId == id }?.languageTag
    } ?: current?.queue?.languageTag.orEmpty()
    // Ticket 16: open the shared scope editor for the card on screen (mixed
    // queues carry no single language tag), and return to the same stage.
    val sessionScopeLanguage = current?.let { state ->
        val card = if (state.showsDetail) {
            state.currentLexemeId?.let { id ->
                recallCardOf(state.queue, loadedEntries.orEmpty(), id)
            }
        } else {
            recallCardOf(state.queue, loadedEntries.orEmpty())
        }
        card?.languageTag ?: state.queue.languageTag
    }
    val openSessionScope: (() -> Unit)? = scopeRepository?.let {
        { scopeLanguage = sessionScopeLanguage ?: "en" }
    }
    val rawContextsFlow: Flow<List<ReviewLexemeContext>> = remember(
        repository,
        detailLexemeId,
        detailLanguageTag,
    ) {
        // A mixed queue has no tag of its own and its entries may still be
        // loading, so `detailLanguageTag` can be empty here. Querying with an
        // empty tag would ask Room for a language that cannot exist; no tag
        // means "no contexts yet", not "contexts for ''".
        if (detailLexemeId != null && detailLanguageTag.isNotBlank()) {
            repository?.observeLexemeContexts(detailLexemeId, detailLanguageTag)
                ?: flowOf(emptyList())
        } else {
            flowOf(emptyList())
        }
    }
    val contextsFlow: Flow<List<ReviewLexemeContext>> = remember(rawContextsFlow, library) {
        if (library == null) rawContextsFlow else combine(rawContextsFlow, library) { rows, tracks ->
            val byId = tracks.associateBy { it.trackId }
            rows.map { row ->
                val track = byId[row.trackId]
                row.copy(
                    trackTitle = SongDisplayName.title(track?.title ?: row.trackTitle),
                )
            }
        }
    }
    // Ticket 04: the bound lexeme row carries the creation snapshot and origin
    // of a learner-created entry, including when it has no lyric context yet.
    val lexemeRecordFlow: Flow<com.lyricautopsy.app.data.LexemeEntity?> = remember(
        lexemeDao,
        detailLexemeId,
    ) {
        if (lexemeDao != null && detailLexemeId != null) {
            lexemeDao.observeHeadword(detailLexemeId)
        } else {
            flowOf(null)
        }
    }
    // Ticket 32: the duration belongs to the context's own recording. The
    // library is the same source song detail uses, so a relink refresh here
    // changes bounds without ever rewriting a saved range.
    val trackDurations: Flow<Map<Long, Long>> = remember(library) {
        library?.map { tracks ->
            tracks.mapNotNull { track ->
                track.durationMs?.takeIf { it > 0L }?.let { track.trackId to it }
            }.toMap()
        } ?: flowOf(emptyMap())
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (repository == null) {
            Text(
                text = "复习数据层不可用，词条数量暂无法显示。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("review_data_unavailable"),
            )
        }

        if (current == null) {
            ReviewHomeCards(
                summaries = summaries,
                entriesReady = entries != null,
                completionNotice = completionNotice,
                showTitle = showTitle,
                onStart = start@{ tag ->
                    startFresh(ReviewQueueMode.SINGLE, tag)
                },
                onStartMixed = {
                    startFresh(ReviewQueueMode.MIXED)
                },
                onOpenScope = scopeRepository?.let { { tag -> scopeLanguage = tag } },
            )
        } else {
            if (loadedEntries == null) {
                Text(
                    text = "正在加载词条…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(16.dp)
                        .testTag("review_recall_loading"),
                )
                ReviewStageNotices(notices)
            } else if (current.showsDetail) {
                // showsDetail pins both the judgement and the lexeme it was made
                // on; the detail then resolves that exact id instead of asking
                // the queue again, so a re-emitted entry list cannot swap the
                // word under the rating.
                ReviewDetailScreen(
                    queue = current.queue,
                    entries = loadedEntries,
                    rating = current.provisionalRating!!,
                    lexemeId = current.currentLexemeId!!,
                    onExit = { confirmPendingExit = true },
                    // Read the session again instead of reusing `current`: a
                    // re-rating only re-writes the provisional value, so the
                    // stage, the bound lexeme and the queue stay as they are.
                    onRerate = { rating -> session = session?.rerate(rating) },
                    // The only path to a final result (T11.5); "退出" above is
                    // not it and records nothing.
                    onNext = ::handleAdvance,
                    contextsFlow = contextsFlow,
                    userContentRepository = userContentRepository,
                    importedFieldsLookup = importedFieldsLookup,
                    lexemeRecordFlow = lexemeRecordFlow,
                    lexemeLibraryRepository = lexemeLibraryRepository,
                    mediaSourceDataSource = mediaSourceDataSource,
                    trackDurations = trackDurations,
                    playback = playback,
                    practicePreferencesStore = practicePreferencesStore,
                    practiceClipDao = practiceClipDao,
                    practiceWordTimingSource = practiceWordTimingSource,
                    practiceWaveformRepository = practiceWaveformRepository,
                    boundaryAuditionScheduler = boundaryAuditionScheduler,
                    mixedReview = current.queue.mode == ReviewQueueMode.MIXED,
                    onBackToLyrics = onOpenReviewLyricLine,
                    onOpenGrammarPack = onOpenReviewGrammarPack,
                    notices = notices,
                    onOpenScope = openSessionScope,
                    lexemePronunciation = lexemePronunciation,
                    lexemePronunciationPreferences = lexemePronunciationPreferences,
                    onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                    onOpenPronunciationManagement = onOpenPronunciationManagement,
                    onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                    onPersonalAudioAttached = onPersonalAudioAttached,
                )
            } else {
                // A detail stage missing the rating or the bound lexeme is not
                // reachable through selectRating; falling back to recall keeps
                // such a restored state usable instead of blank.
                ReviewRecallScreen(
                    queue = current.queue,
                    entries = loadedEntries,
                    onExit = {
                        session = null
                        sessionEntries = emptyList()
                    },
                    // Read the session again instead of reusing `current`: the
                    // composition-time value may already be stale. The clock is
                    // read here too, because this click is the instant the
                    // response time ends (T11.8). Named arguments, because the
                    // rating id and the clock are both `Long`-adjacent values
                    // that must not swap places.
                    onSelectRating = { rating, lexemeId ->
                        session = session?.selectRating(
                            rating = rating,
                            lexemeId = lexemeId,
                            ratedAt = now(),
                        )
                    },
                    notices = notices,
                    onOpenScope = openSessionScope,
                )
            }
        }
    }

    val openScopeLanguage = scopeLanguage
    if (openScopeLanguage != null && scopeRepository != null) {
        LearningScopeDialog(
            repository = scopeRepository,
            initialLanguage = openScopeLanguage,
            onDismiss = { scopeLanguage = null },
        )
    }
}

/**
 * What the review home should show after "下一词" (T11.5/T11.8).
 *
 * A pure function so both non-obvious branches are testable without a database
 * or a composition:
 *
 * - Completion is decided by "is there a card to render", not by "is the queue's
 *   id list empty": a queue restored over a rebuilt database keeps ids the
 *   current entries no longer have, so `remaining` can stay non-empty while
 *   nothing is renderable. Trusting `remaining` there would hand the user an
 *   empty recall page instead of the completion notice.
 * - While the entries are still loading ([loaded] is `null`) only the loading
 *   placeholder is on screen, so completion cannot be judged *and* the next
 *   card's response time must not start yet: the session is carried over with
 *   an unknown display instant and the screen stamps it when the card actually
 *   appears.
 */
internal fun nextStepAfterAdvance(
    advanced: ReviewAdvance.Next,
    loaded: List<ReviewLexemeEntry>?,
): ReviewNextStep = when {
    loaded == null -> ReviewNextStep.Show(advanced.session.copy(recallShownAt = null))
    recallCardOf(advanced.session.queue, loaded) == null -> ReviewNextStep.Complete
    else -> ReviewNextStep.Show(advanced.session)
}

/** Outcome of [nextStepAfterAdvance]: show a recall card, or end the round. */
internal sealed interface ReviewNextStep {
    data class Show(val session: ReviewSessionState) : ReviewNextStep

    data object Complete : ReviewNextStep
}

/** Shown on the review home after the last lexeme of a round was advanced. */
const val COMPLETION_NOTICE = "本轮复习完成"

/** Test tag of [COMPLETION_NOTICE] on the review home. */
const val COMPLETION_NOTICE_TEST_TAG = "review_completion_notice"

@Composable
private fun ReviewHomeCards(
    summaries: List<ReviewLanguageSummary>?,
    entriesReady: Boolean,
    completionNotice: Boolean,
    showTitle: Boolean,
    onStart: (String) -> Unit,
    onStartMixed: () -> Unit,
    onOpenScope: ((String) -> Unit)?,
) {
    if (showTitle) {
        Text(
            text = "背词",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier
                .testTag("review_home_title")
                .semantics { heading() },
        )
    }
    // Completion (T11.5): the queue ran out on "下一词", so the user is back on
    // the home with an explicit statement that this round is done. It is a
    // notice, not a separate screen, and starting a round clears it.
    if (completionNotice) {
        Text(
            text = COMPLETION_NOTICE,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(COMPLETION_NOTICE_TEST_TAG),
        )
    }
    Text(
        text = "今日复习",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.testTag("review_home_section_title"),
    )
    Text(
        text = "默认一次一种语言",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (summaries == null) {
        Text(
            text = "正在加载复习安排…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_home_loading"),
        )
        return
    }
    if (summaries.isEmpty() || summaries.none { it.due > 0 || it.newCount > 0 }) {
        Text(
            text = "今天没有待复习词条。新词或到期词条出现后会显示在这里。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_home_empty"),
        )
    }
    if (!entriesReady) {
        Text(
            text = "正在加载词条…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("review_entries_loading"),
        )
    }

    summaries.forEach { summary ->
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("review_card_${summary.tag}"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = languageBadgeLabel(summary.tag),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = summary.tag.uppercase(Locale.ROOT),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (onOpenScope != null) {
                            TextButton(
                                onClick = { onOpenScope(summary.tag) },
                                modifier = Modifier
                                    .testTag("review_scope_${summary.tag}")
                                    .semantics { contentDescription = "调整${languageBadgeLabel(summary.tag)}学习范围" },
                            ) { Text("范围") }
                        }
                    }
                }
                Text(
                    text = "到期 ${summary.due} · 新词 ${summary.newCount} · 范围内 ${summary.inScope}",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("review_count_${summary.tag}"),
                )
                val eligible = summary.due + summary.newCount
                Button(
                    onClick = { onStart(summary.tag) },
                    enabled = entriesReady && eligible > 0,
                    modifier = Modifier.testTag("review_start_${summary.tag}"),
                ) {
                    Text(if (eligible > 0) "开始复习 · $eligible 词" else "暂无待复习词条")
                }
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("review_mixed_card"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "全部语言混合复习",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "主动选择；可能增加语言切换负担。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val mixedEligible = summaries.sumOf { it.due + it.newCount }
            Text(
                text = "可复习 $mixedEligible 词",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("review_mixed_count"),
            )
            Button(
                onClick = onStartMixed,
                enabled = entriesReady && mixedEligible > 0,
                modifier = Modifier.testTag("review_start_mixed"),
            ) {
                Text(if (mixedEligible > 0) "开始混合复习 · $mixedEligible 词" else "暂无待复习词条")
            }
        }
    }

    Text(
        text = "到期数量按本机复习记录计算，并受当前学习范围与学习偏好影响。",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("review_due_explanation"),
    )
}

/**
 * Persists the session (queue, stage, initial and provisional rating, bound
 * lexeme, and T11.8's two timing instants) through process recreation without a
 * nav graph.
 *
 * Anything suspicious restores as `null` (back to the review home) rather than
 * half a session: an older 4/6/7/8-slot save (so a session saved before the
 * timing slots existed is dropped instead of resurrected with invented
 * instants), an unknown mode/stage/rating name, a queue whose ids are all
 * already completed, or a detail stage whose initial rating, provisional
 * rating or bound lexeme id went missing. A detail stage missing any of those
 * three is downgraded to recall and all three detail-only values — including
 * the first-rating instant — are cleared, so a restored session can
 * never show a judgement that belongs to no word — or a word that was never
 * judged — and a recall page never inherits a finished card's measurement.
 * [ReviewSessionState.initialRating] has its own slot because "next"
 * reports it alongside the final value; reconstructing it from the provisional
 * value would silently erase every re-rating. The two timing instants are stored
 * as strings (empty = unknown) like the other nullable slots, so an unmeasured
 * response time survives as unknown rather than becoming an epoch instant.
 *
 * Only a **detail** restores with `recallShownAt`: there it is a closed
 * measurement (it already ended at `firstRatingAt`). A restored **recall** page
 * is shown fresh by the new composition, so it restores with no display instant
 * at all and the screen stamps `now()` when the card actually appears. Keeping
 * the saved instant there would charge the entire time the app spent in the
 * background to the learner's response time.
 */
internal val ReviewSessionStateSaver = listSaver<ReviewSessionState?, Any>(
    save = { state ->
        if (state == null) {
            emptyList()
        } else {
            listOf(
                state.queue.languageTag ?: "",
                state.queue.mode.name,
                state.queue.orderedLexemeIds,
                state.queue.completedIds.toList(),
                state.stage.name,
                state.provisionalRating?.name ?: "",
                state.currentLexemeId?.toString() ?: "",
                state.initialRating?.name ?: "",
                state.recallShownAt?.toString() ?: "",
                state.firstRatingAt?.toString() ?: "",
            )
        }
    },
    restore = { slots ->
        runCatching {
            if (slots.size < 10) return@runCatching null
            val rating = (slots[5] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { ReviewRating.valueOf(it) }
            val lexemeId = (slots[6] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.toLongOrNull()
            val initial = (slots[7] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.let { ReviewRating.valueOf(it) }
            val recallShownAt = (slots[8] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.toLongOrNull()
            val firstRatingAt = (slots[9] as? String)
                ?.takeIf { it.isNotBlank() }
                ?.toLongOrNull()
            val stage = ReviewStage.valueOf(
                slots[4] as? String ?: return@runCatching null,
            )
            val detailReady = rating != null && lexemeId != null && initial != null
            val restoredStage = if (stage == ReviewStage.DETAIL && !detailReady) {
                ReviewStage.RECALL
            } else {
                stage
            }
            val keepsDetail = restoredStage == ReviewStage.DETAIL
            val queue = ReviewQueueState(
                languageTag = (slots[0] as? String)?.takeIf { it.isNotBlank() },
                mode = ReviewQueueMode.valueOf(slots[1] as? String ?: return@runCatching null),
                orderedLexemeIds = (slots[2] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toLong() }
                    .orEmpty(),
                completedIds = (slots[3] as? List<*>)
                    ?.mapNotNull { (it as? Number)?.toLong() }
                    ?.toSet()
                    .orEmpty(),
            )
            // A saved queue whose every id is already completed has nothing left
            // to review: restoring it would show recall's "本轮没有待复习词条"
            // empty state as if a round were still in progress, so restore "no
            // session" (back to the review home) instead. Ids missing from the
            // entries cannot be judged here — the UI decides completion by the
            // renderable card on the next advance.
            if (queue.remaining.isEmpty()) return@runCatching null
            ReviewSessionState(
                queue = queue,
                stage = restoredStage,
                provisionalRating = if (keepsDetail) rating else null,
                currentLexemeId = if (keepsDetail) lexemeId else null,
                initialRating = if (keepsDetail) initial else null,
                // The display instant is only restored for a detail: that
                // measurement is already closed (it ended at `firstRatingAt`),
                // so the value is history, not a running clock. A recall page is
                // about to be shown *now*, so it gets no instant here — the
                // screen stamps it when the page appears, and the time spent off
                // the device is not charged to the learner's response time.
                recallShownAt = if (keepsDetail) recallShownAt else null,
                firstRatingAt = if (keepsDetail) firstRatingAt else null,
            )
        }.getOrNull()
    },
)

/**
 * Ticket 16: saves the started session's frozen lexeme snapshot as a flat list
 * of `(id, languageTag, normalizedForm, recallCue)` entries.
 *
 * The live entries Flow follows the current learning scope, so a scope edit can
 * drop the card on screen or reorder the round. The snapshot is what keeps the
 * ordered identities, current card and completed set stable across scope
 * changes and recreation; a malformed entry is skipped instead of restoring a
 * half-valid one. An older save without this slot simply restores an empty
 * snapshot and falls back to the live entries as before. Ticket 07 adds the
 * learner-written cue so a recreated recall page still shows the same cue.
 */
internal val ReviewSessionEntriesSaver = listSaver<List<ReviewLexemeEntry>, Any>(
    save = { entries ->
        entries.flatMap {
            listOf(it.lexemeId, it.languageTag, it.normalizedForm, it.recallCue.orEmpty())
        }
    },
    restore = { slots ->
        slots.chunked(4).mapNotNull { chunk ->
            if (chunk.size != 4) return@mapNotNull null
            val id = (chunk[0] as? Number)?.toLong() ?: return@mapNotNull null
            val language = chunk[1] as? String ?: return@mapNotNull null
            val form = chunk[2] as? String ?: return@mapNotNull null
            val cue = (chunk[3] as? String)?.takeIf { it.isNotEmpty() }
            ReviewLexemeEntry(
                lexemeId = id,
                languageTag = language,
                normalizedForm = form,
                recallCue = cue,
            )
        }
    },
)
