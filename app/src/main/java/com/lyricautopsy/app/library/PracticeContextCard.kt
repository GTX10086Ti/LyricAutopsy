package com.lyricautopsy.app.library

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_REVIEW
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import com.lyricautopsy.app.playback.BoundaryEdit
import com.lyricautopsy.app.playback.PracticeAuditionCoordinator
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Identity-preserving projection used by a context card. Only the fields the
 * editor reads are filled; the source lyric line and occurrence rows in Room
 * are never rewritten, and the original lyricLineId/trackId are kept.
 */
internal fun practiceLineOf(
    trackId: Long,
    lyricLineId: Long,
    lineOrder: Int,
    language: String?,
    lineText: String,
    startMs: Long,
    endMs: Long,
    /**
     * Ticket 29: the occurrence projection keeps the original lyric's raw
     * evidence. Enhanced-LRC recovery needs [rawText] with its inline tags and
     * the stored raw start to reconstruct the file/line offsets; word selection
     * in a lexeme or review card must see the same times as the lyric row.
     * Defaults keep previews and tests that have no raw LRC source editable.
     */
    rawText: String = lineText,
    rawStartTimeMs: Long = startMs,
    rawEndTimeMs: Long? = null,
    inlineTimingMs: String? = null,
    timingSource: String = com.lyricautopsy.app.data.LyricTimingSource.DERIVED.storageKey,
    /**
     * Ticket 14: owning lyric version of the live line projection. Clip saves
     * snapshot it as sourceVersionUuid and word timing only trusts clips
     * attached to this exact version and live line.
     */
    versionUuid: String = "",
    /** Ticket 14: exact live line key when known; blank falls back to derivation. */
    lineKey: String? = null,
): LyricLineEntity = LyricLineEntity(
    lyricLineId = lyricLineId,
    trackId = trackId,
    versionUuid = versionUuid,
    lineOrder = lineOrder,
    rawStartTimeMs = rawStartTimeMs,
    rawEndTimeMs = rawEndTimeMs,
    rawLineNumber = lineOrder,
    rawText = rawText,
    startTimeMs = startMs,
    endTimeMs = endMs,
    timingSource = timingSource,
    normalizedText = lineText,
    language = language,
    inlineTimingMs = inlineTimingMs,
    validityState = com.lyricautopsy.app.data.LyricLineValidityState.VALID.storageKey,
    lineKey = lineKey?.takeIf { it.isNotBlank() }
        ?: LineKey.of(language.orEmpty(), lineText, 1),
)

/**
 * Bundle-shaped saver: the two-tap anchor and the text selection survive
 * rotation and context switches without depending on a QR/Parcelable type.
 */
internal val practiceWordGestureSaver = Saver<PracticeWordGesture, List<Any?>>(
    save = { gesture ->
        listOf(
            gesture.anchorTokenIndex,
            gesture.selection?.utf16Start,
            gesture.selection?.utf16End,
            gesture.selection?.text,
            gesture.selection?.startMs,
            gesture.selection?.endMs,
            gesture.selection?.estimated,
            gesture.selection?.source,
            gesture.selection?.occurrenceId,
            gesture.selection?.rangeOverridden,
            gesture.selection?.candidateId,
        )
    },
    restore = { saved ->
        val selection = if (saved[3] == null) null else PracticeWordSelection(
            utf16Start = saved[1] as Int,
            utf16End = saved[2] as Int,
            text = saved[3] as String,
            startMs = saved[4] as Long?,
            endMs = saved[5] as Long?,
            estimated = saved[6] as Boolean,
            source = saved[7] as String,
            occurrenceId = saved[8] as Long?,
            rangeOverridden = saved[9] as Boolean,
            // Ticket 31: a state saved before candidate choice has no slot 10.
            candidateId = (saved.getOrNull(10) as? String).orEmpty(),
        )
        PracticeWordGesture(anchorTokenIndex = saved[0] as Int, selection = selection)
    },
)

/** The screen-owned pieces one practice card needs; one host per screen. */
internal data class PracticeHost(
    val uri: String?,
    val audioAvailable: Boolean,
    val playback: PlaybackController?,
    val preferenceStore: PracticePreferencesStore,
    /** Ticket 17 seam; null opens the platform SAF hand-off in the dialog. */
    val preferencesTransfer: PracticePreferencesTransfer? = null,
    val activeKey: String?,
    val onRequestOwnership: (String) -> Unit,
    val trackDurationMs: Long? = null,
    val showMarkers: Boolean = false,
    /** Ticket 09: null hides 保存 on this card (e.g. a preview without storage). */
    val clipDao: PracticeClipDao? = null,
    val clipSource: String = PRACTICE_CLIP_SOURCE_REVIEW,
    val clipOccurrenceId: Long? = null,
    val clipUtf16Start: Int? = null,
    val clipUtf16End: Int? = null,
    val clipSelectedText: String? = null,
    /** Ticket 11 seam: deterministic/failing waveform source for tests. */
    val waveformLoader: PracticeWaveformLoader? = null,
    /**
     * Ticket 22: the app-wide preparation seam. The revealed answer reuses the
     * recording song detail already prepared instead of decoding it again;
     * null keeps previews/tests on a card-scoped instance.
     */
    val waveformRepository: PracticeWaveformRepository? = null,
    /** Ticket 12: validated word timings; empty until a reliable mapping exists. */
    val wordTimingSource: PracticeWordTimingSource = EnhancedLrcWordTimingSource,
    val lineLexemes: List<LineLexeme> = emptyList(),
    /**
     * Ticket 37: the screen's shared audition coordinator. Every card on a
     * screen receives the same instance so one card's playback start cancels
     * another card's queued audition before it can sound.
     */
    val auditionCoordinator: PracticeAuditionCoordinator? = null,
)

@Composable
internal fun PracticeContextCard(
    host: PracticeHost,
    line: LyricLineEntity,
    contextKey: String,
    modifier: Modifier = Modifier,
    tagPrefix: String = "",
    audition: BoundaryAuditionScheduler? = null,
    previewingThisLine: Boolean = false,
    originalLinePlayTag: String? = null,
    waveformLoader: PracticeWaveformLoader? = null,
    waveformRepository: PracticeWaveformRepository? = null,
) {
    PracticeContextCard(
        line = line,
        contextKey = contextKey,
        uri = host.uri,
        audioAvailable = host.audioAvailable,
        playback = host.playback,
        preferenceStore = host.preferenceStore,
        preferencesTransfer = host.preferencesTransfer,
        activePracticeKey = host.activeKey,
        onRequestPracticeOwnership = host.onRequestOwnership,
        modifier = modifier,
        tagPrefix = tagPrefix,
        trackDurationMs = host.trackDurationMs,
        showPracticeMarkers = host.showMarkers,
        clipDao = host.clipDao,
        clipSource = host.clipSource,
        clipOccurrenceId = host.clipOccurrenceId,
        clipUtf16Start = host.clipUtf16Start,
        clipUtf16End = host.clipUtf16End,
        clipSelectedText = host.clipSelectedText,
        audition = audition,
        previewingThisLine = previewingThisLine,
        originalLinePlayTag = originalLinePlayTag,
        waveformLoader = waveformLoader ?: host.waveformLoader,
        waveformRepository = waveformRepository ?: host.waveformRepository,
        wordTimingSource = host.wordTimingSource,
        lineLexemes = host.lineLexemes,
        coordinator = host.auditionCoordinator,
    )
}

/**
 * The one practice card used below a song's lexeme context and below each
 * revealed review context. It owns the draft for that occurrence but never
 * owns learning state: ratings, familiarity, scheduling and the review queue
 * are untouched by every action here.
 *
 * [line] is an identity-preserving projection of the chosen occurrence's
 * original lyric line (same lyricLineId, trackId, lineOrder and normalized
 * text). [contextKey] distinguishes two occurrences that share a lyric line,
 * so both the draft and the prefixed test tags stay unique.
 */
@Composable
internal fun PracticeContextCard(
    line: LyricLineEntity,
    contextKey: String,
    uri: String?,
    audioAvailable: Boolean,
    playback: PlaybackController?,
    preferenceStore: PracticePreferencesStore,
    preferencesTransfer: PracticePreferencesTransfer? = null,
    activePracticeKey: String?,
    onRequestPracticeOwnership: (String) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "",
    trackDurationMs: Long? = null,
    showPracticeMarkers: Boolean = false,
    clipDao: PracticeClipDao? = null,
    clipSource: String = PRACTICE_CLIP_SOURCE_REVIEW,
    clipOccurrenceId: Long? = null,
    clipUtf16Start: Int? = null,
    clipUtf16End: Int? = null,
    clipSelectedText: String? = null,
    audition: BoundaryAuditionScheduler? = null,
    previewingThisLine: Boolean = false,
    originalLinePlayTag: String? = null,
    waveformLoader: PracticeWaveformLoader? = null,
    /** Ticket 22: the shared preparation seam; null keeps a card-scoped one. */
    waveformRepository: PracticeWaveformRepository? = null,
    wordTimingSource: PracticeWordTimingSource = EnhancedLrcWordTimingSource,
    lineLexemes: List<LineLexeme> = emptyList(),
    /** Ticket 37: screen-shared coordination; null keeps a card-scoped one. */
    coordinator: PracticeAuditionCoordinator? = null,
) {
    val preferences by preferenceStore.preferences.collectAsState()
    val originalTag = originalLinePlayTag ?: "${tagPrefix}_practice_original"
    val stateFlow = remember(playback) {
        playback?.state ?: MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    }
    val playbackState by stateFlow.collectAsState()
    val preview = playbackState as? PlaybackState.Previewing
    val practicePlaying = preview?.lineId == line.lyricLineId &&
        preview.purpose in setOf(PlaybackPurpose.PRACTICE, PlaybackPurpose.AUDITION)

    var expanded by rememberSaveable(contextKey) { mutableStateOf(false) }
    var startMs by rememberSaveable(contextKey) { mutableStateOf(line.startTimeMs) }
    var endMs by rememberSaveable(contextKey) { mutableStateOf(line.endTimeMs) }
    var focusEnd by rememberSaveable(contextKey) { mutableStateOf(false) }
    var fullRange by rememberSaveable(contextKey) { mutableStateOf(false) }
    var markError by rememberSaveable(contextKey) { mutableStateOf("") }
    var draftSyncVersion by rememberSaveable(contextKey) { mutableStateOf(0L) }
    var draftSyncEndpoint by rememberSaveable(contextKey) { mutableStateOf<Boolean?>(null) }
    var showSettings by remember(contextKey) { mutableStateOf(false) }
    var showClipSave by remember(contextKey) { mutableStateOf(false) }
    var clipSaveName by remember(contextKey) { mutableStateOf("") }
    val clipScope = rememberCoroutineScope()
    val clipFlow = remember(contextKey, clipDao) {
        clipDao?.observeTrackClips(line.trackId) ?: flowOf(emptyList())
    }
    val clips by clipFlow.collectAsState(initial = emptyList())
    // Ticket 37: one coordinator is shared by every card on the screen. When
    // a host supplies one, all cards cancel the same debouncer and invalidate
    // each other's pending auditions before a new playback request starts.
    val effectiveCoordinator = remember(contextKey, audition, coordinator) {
        coordinator ?: PracticeAuditionCoordinator(audition ?: BoundaryAuditionScheduler())
    }
    val scheduler = effectiveCoordinator.scheduler
    var pending by remember(contextKey) { mutableStateOf<PendingContextAudition?>(null) }
    // The epoch of this card's most recent playback, used to keep a new
    // request safe from this card's own late dispose/ON_STOP cleanup.
    var playbackClaim by remember(contextKey) {
        mutableStateOf(PracticeAuditionCoordinator.NO_CLAIM)
    }
    val currentOwner by rememberUpdatedState(activePracticeKey)
    val currentPlaybackClaim by rememberUpdatedState(playbackClaim)
    val ownsPractice = activePracticeKey == contextKey

    // Ticket 12: the text selection travels with the draft, not with a layout.
    var wordGesture by rememberSaveable(contextKey, stateSaver = practiceWordGestureSaver) {
        mutableStateOf(PracticeWordGesture())
    }
    var wordHint by rememberSaveable(contextKey) {
        mutableStateOf(PRACTICE_WORD_HINT_START)
    }
    val wordOccurrences = remember(contextKey, line, lineLexemes, clipOccurrenceId, clipUtf16Start, clipUtf16End) {
        val fromLexemes = lineLexemes.filter { it.lyricLineId == line.lyricLineId }
            .map { PracticeWordOccurrence(it.occurrenceId, it.utf16Start, it.utf16End, it.surface) }
        val fromHost = if (clipUtf16Start != null && clipUtf16End != null) {
            listOf(PracticeWordOccurrence(clipOccurrenceId, clipUtf16Start, clipUtf16End, clipSelectedText.orEmpty()))
        } else emptyList()
        (fromLexemes + fromHost).distinctBy { listOf(it.occurrenceId, it.utf16Start, it.utf16End) }
    }
    // Ticket 29: the same validated source as the lyric row — recovered LRC
    // plus annotation clips scoped by this context's song and line. clips are
    // observed by line.trackId above, so a revealed answer with two songs uses
    // each recording's own confirmed timings. Unresolved line-level clips carry
    // no occurrence span and are excluded by annotationClipWordTimingSource.
    // Ticket 14: the card's live line already belongs to the active displayed
    // version, so its own versionUuid is the explicit active version; a blank
    // projection fails closed instead of trusting any clip.
    val activeVersionUuid = line.versionUuid
    val effectiveWordTimingSource = remember(clips, wordTimingSource, activeVersionUuid) {
        annotationClipWordTimingSource(clips, wordTimingSource, activeVersionUuid)
    }
    val tokenization = remember(line.normalizedText, wordOccurrences, effectiveWordTimingSource) {
        tokenizePracticeWords(
            line.normalizedText,
            wordOccurrences,
            effectiveWordTimingSource.timingsFor(line),
        )
    }
    val wordTokens = tokenization.tokens
    val wordCandidates = remember(wordTokens, wordGesture) {
        wordTokens.firstOrNull {
            it.utf16Start == wordGesture.selection?.utf16Start &&
                it.utf16End == wordGesture.selection?.utf16End
        }?.candidates.orEmpty()
    }

    val canPlayAudio = playback != null && uri != null && audioAvailable
    val duration = trackDurationMs?.takeIf { it > 0L }
    fun cancelAudition() {
        effectiveCoordinator.invalidateAuditions()
        pending = null
    }
    /** Marks this card's playback as the newest on the screen. */
    fun claimPlayback() {
        playbackClaim = effectiveCoordinator.beginPlayback()
    }
    fun stopAudio() {
        cancelAudition()
        effectiveCoordinator.releasePlayback()
        playbackClaim = PracticeAuditionCoordinator.NO_CLAIM
        playback?.stopPreview()
    }
    /** Layout changes stop audio and wait but keep every draft field intact. */
    fun prepareLayoutApply(layout: PracticeLayout) {
        stopAudio()
        // Only the unfinished second tap is discarded; the text selection and
        // the exact millisecond range stay with the shared draft.
        wordGesture = wordGesture.clearAnchor()
    }

    fun selectPracticeLayout(layout: PracticeLayout) {
        prepareLayoutApply(layout)
        if (layout != preferences.layout) preferenceStore.setLayout(layout)
    }

    fun resetPracticePreferences() {
        if (preferences.layout != PracticePreferences.DEFAULT_LAYOUT) {
            prepareLayoutApply(PracticePreferences.DEFAULT_LAYOUT)
        }
        preferenceStore.reset()
    }

    fun auditionWordRange(requestedStart: Long, requestedEnd: Long, loop: Boolean, readyHint: String) {
        cancelAudition()
        // Ticket 36: check the stored timing against this card's recording
        // before any clamp. An out-of-range word is never trimmed into a
        // playable edge; A/B stay put, the problem is explained and no request
        // reaches the player. The time itself is left untouched so restoring
        // the longer recording makes it usable again.
        val availability = checkPracticeWordRangeAgainstDuration(
            requestedStart, requestedEnd, duration,
        )
        if (!availability.available) {
            availability.reason?.let { wordHint = it }
            return
        }
        // P11: a successful audition restores the tap's normal hint, clearing
        // any stale "out of range" explanation a rejected earlier tap left.
        wordHint = readyHint
        if (!canPlayAudio) return
        val max = duration ?: Long.MAX_VALUE
        if (max < 50L) return
        val safeStart = requestedStart.coerceIn(0L, max - 50L)
        val safeEnd = requestedEnd.coerceIn(safeStart + 50L, max)
        startMs = safeStart
        endMs = safeEnd
        // Keep the shown endpoint times in step with the tapped unit.
        draftSyncEndpoint = null
        draftSyncVersion += 1L
        claimPlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = line.trackId,
                lineId = line.lyricLineId,
                uri = uri,
                startMs = safeStart,
                endMs = safeEnd,
                loop = loop,
                purpose = PlaybackPurpose.PRACTICE,
                speed = preferences.speed,
                repeatCount = preferences.repeatCount,
                gapMs = preferences.gapMs,
            ),
        )
    }

    fun onWordTapped(index: Int) {
        val result = applyPracticeWordTap(wordGesture, index, wordTokens, line.normalizedText)
        wordGesture = result.gesture
        if (result.startMs != null && result.endMs != null) {
            val looping = practicePlaying && preview?.loop == true
            auditionWordRange(result.startMs, result.endMs, looping, result.hint)
        } else {
            // No time to audition; the guard never runs, so set the tap's hint
            // here (the stale out-of-range explanation must not survive).
            wordHint = result.hint
        }
    }

    fun auditionWordCandidate(candidate: PracticeWordCandidate) {
        cancelAudition()
        // Ticket 36: an alternative outside this recording cannot be auditioned.
        val availability = checkPracticeWordRangeAgainstDuration(
            candidate.startMs, candidate.endMs, duration,
        )
        if (!availability.available) {
            availability.reason?.let { wordHint = it }
            return
        }
        // P11: this candidate is playable again; drop a stale "out of range"
        // explanation left when the linked recording was shorter.
        wordHint = PRACTICE_WORD_HINT_START
        if (!canPlayAudio) return
        // Auditioning an alternative never overwrites the learner's own range.
        claimPlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = line.trackId,
                lineId = line.lyricLineId,
                uri = uri,
                startMs = candidate.startMs,
                endMs = candidate.endMs,
                loop = false,
                purpose = PlaybackPurpose.AUDITION,
                speed = preferences.speed,
                repeatCount = preferences.repeatCount,
                gapMs = preferences.gapMs,
            ),
        )
    }

    /**
     * Ticket 31: choose a competing timing for the already selected text. The
     * pure transition changes only the selection's timing fields; mirroring
     * them into A/B is what makes 试听, 循环 and 保存 use the chosen range. No
     * clip is written, no candidate is edited and the lyric row stays intact.
     */
    fun chooseWordCandidate(candidate: PracticeWordCandidate) {
        cancelAudition()
        // Ticket 36: an alternative outside this recording cannot be applied;
        // the selection, A/B and every stored timing stay untouched.
        val availability = checkPracticeWordRangeAgainstDuration(
            candidate.startMs, candidate.endMs, duration,
        )
        if (!availability.available) {
            availability.reason?.let { wordHint = it }
            return
        }
        val chosen = applyPracticeWordCandidate(wordGesture, candidate)
        wordGesture = chosen
        val selection = chosen.selection ?: return
        val chosenStart = selection.startMs ?: return
        val chosenEnd = selection.endMs ?: return
        val max = duration ?: Long.MAX_VALUE
        if (max >= 50L) {
            startMs = chosenStart.coerceIn(0L, max - 50L)
            endMs = chosenEnd.coerceIn(startMs + 50L, max)
        } else {
            startMs = chosenStart
            endMs = chosenEnd
        }
        draftSyncEndpoint = null
        draftSyncVersion += 1L
        wordHint = if (selection.estimated) {
            PRACTICE_WORD_HINT_ESTIMATE
        } else {
            PRACTICE_WORD_HINT_NEXT
        }
    }

    var waveformPlayheadMs by remember(contextKey) { mutableStateOf<Long?>(null) }
    LaunchedEffect(practicePlaying) {
        if (!practicePlaying) {
            waveformPlayheadMs = null
            return@LaunchedEffect
        }
        while (currentCoroutineContext().isActive) {
            val current = stateFlow.value as? PlaybackState.Previewing
            val offset = playback?.previewPositionMs()
            waveformPlayheadMs = current?.startMs?.let { start ->
                offset?.let { start + it } ?: start
            }
            delay(80L)
        }
    }

    LaunchedEffect(activePracticeKey) {
        if (activePracticeKey != contextKey) {
            // One card owns practice audio: switching to another context drops
            // this card's queue and its open editor without a late restart.
            if (expanded) {
                stopAudio()
                expanded = false
            }
        }
    }
    LaunchedEffect(preferences.autoAudition) {
        if (!preferences.autoAudition) cancelAudition()
    }
    LaunchedEffect(pending?.token) {
        val queued = pending ?: return@LaunchedEffect
        val waitMs = queued.dueAtMs - SystemClock.elapsedRealtime()
        if (waitMs > 0L) delay(waitMs)
        val range = effectiveCoordinator.consume(queued.token, SystemClock.elapsedRealtime())
            ?: return@LaunchedEffect
        if (!expanded || !preferences.autoAudition || !canPlayAudio) return@LaunchedEffect
        if (currentOwner != contextKey || queued.lineId != line.lyricLineId) return@LaunchedEffect
        claimPlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = line.trackId,
                lineId = line.lyricLineId,
                uri = uri,
                startMs = range.startMs,
                endMs = range.endMs,
                loop = false,
                purpose = PlaybackPurpose.AUDITION,
            ),
        )
    }
    DisposableEffect(playback, contextKey) {
        onDispose {
            // Ticket 37: a card leaving the screen drops its own queued sound,
            // but never stops playback another card started after this one.
            effectiveCoordinator.invalidateAuditions()
            if (currentOwner == contextKey &&
                effectiveCoordinator.isCurrentPlayback(currentPlaybackClaim)
            ) {
                playback?.stopPreview()
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, playback, contextKey) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                effectiveCoordinator.invalidateAuditions()
                // Ticket 37: only stop if this card still owns the newest
                // playback; otherwise another card's newer request stays intact.
                val ownsNewest = currentOwner == contextKey &&
                    effectiveCoordinator.isCurrentPlayback(currentPlaybackClaim)
                // Ticket 05: leaving the foreground stops every short audition
                // on screen, including one started by a collapsed card that
                // never requested practice ownership. The reader's current line
                // is not a card audition and is never stopped here.
                val playing = stateFlow.value as? PlaybackState.Previewing
                val shortAudition = playing != null &&
                    playing.purpose in setOf(PlaybackPurpose.PRACTICE, PlaybackPurpose.AUDITION) &&
                    (ownsNewest || playing.lineId == line.lyricLineId)
                if (shortAudition) {
                    playback?.stopPreview()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun openPractice() {
        cancelAudition()
        // Expanding over an existing preview would hide its only stop action.
        if (playbackState is PlaybackState.Previewing) stopAudio()
        onRequestPracticeOwnership(contextKey)
        val timing = LyricTimingLayers.from(line).normalized
        val max = duration
        startMs = if (max != null && max >= 50L) {
            timing.startTimeMs.coerceIn(0L, max - 50L)
        } else {
            timing.startTimeMs
        }
        endMs = if (max != null && max >= 50L) {
            timing.endTimeMs.coerceIn(startMs + 50L, max)
        } else {
            timing.endTimeMs
        }
        focusEnd = false
        fullRange = false
        markError = ""
        draftSyncEndpoint = null
        draftSyncVersion += 1L
        wordGesture = PracticeWordGesture()
        wordHint = PRACTICE_WORD_HINT_START
        expanded = true
    }
    fun closePractice() {
        stopAudio()
        expanded = false
    }

    fun prepareClipSave() {
        val selected = wordGesture.selection
        clipSaveName = suggestPracticeClipName(
            line = line,
            startMs = startMs,
            endMs = endMs,
            selectedText = selected?.text?.takeIf { it.isNotBlank() } ?: clipSelectedText,
            sequence = clips.count { it.lyricLineId == line.lyricLineId } + 1,
        )
        showClipSave = true
    }

    fun confirmClipSave(name: String) {
        val dao = clipDao ?: return
        showClipSave = false
        val selected = wordGesture.selection
        // This writes only the clip table: no rating, familiarity, scheduling
        // or playback state is touched, so a revealed answer stays pending.
        clipScope.launch {
            dao.insert(
                buildPracticeClip(
                    line = line,
                    name = name,
                    startMs = startMs,
                    endMs = endMs,
                    source = clipSource,
                    estimated = selected?.estimated ?: false,
                    // A text selection is authoritative: an untimed or unlisted
                    // token has no occurrence and must not silently inherit the
                    // card's first one. Only a free range uses the host's context.
                    occurrenceId = if (selected != null) selected.occurrenceId else clipOccurrenceId,
                    utf16Start = selected?.utf16Start ?: clipUtf16Start,
                    utf16End = selected?.utf16End ?: clipUtf16End,
                    selectedText = selected?.text?.takeIf { it.isNotBlank() } ?: clipSelectedText,
                ),
            )
        }
    }

    fun playLine(loop: Boolean) {
        cancelAudition()
        if (!canPlayAudio) return
        claimPlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = line.trackId,
                lineId = line.lyricLineId,
                uri = uri,
                startMs = line.startTimeMs,
                endMs = line.endTimeMs,
                loop = loop,
                purpose = PlaybackPurpose.PRACTICE,
                // 原句 stays a normal-speed one-shot; the full-line loop
                // follows the shared speed, count and gap preferences.
                speed = if (loop) preferences.speed else 1f,
                repeatCount = if (loop) preferences.repeatCount else 1,
                gapMs = if (loop) preferences.gapMs else 0L,
            ),
        )
    }
    fun playSelection(loop: Boolean) {
        cancelAudition()
        if (!canPlayAudio) return
        val max = duration ?: Long.MAX_VALUE
        if (max < 50L) return
        val requestedStart = startMs.coerceIn(0L, max - 50L)
        val requestedEnd = endMs.coerceIn(requestedStart + 50L, max)
        startMs = requestedStart
        endMs = requestedEnd
        claimPlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = line.trackId,
                lineId = line.lyricLineId,
                uri = uri,
                startMs = requestedStart,
                endMs = requestedEnd,
                loop = loop,
                purpose = PlaybackPurpose.PRACTICE,
                speed = preferences.speed,
                repeatCount = preferences.repeatCount,
                gapMs = preferences.gapMs,
            ),
        )
    }

    fun markEndpoint(isEnd: Boolean) {
        val main = playbackState as? PlaybackState.PlayingMain
        if (main?.trackId != line.trackId) return
        val position = playback?.mainPositionMs() ?: return
        // Ticket 32: a context card belongs to its chosen recording. The main
        // player's duration may be a different, parked song and must never
        // bound this card's marks.
        val known = duration
        val boundedStart = known?.takeIf { it >= 50L }
            ?.let { startMs.coerceIn(0L, it - 50L) } ?: startMs
        val boundedEnd = known?.takeIf { it >= 50L }
            ?.let { endMs.coerceIn(boundedStart + 50L, it) } ?: endMs
        val nextStart = if (isEnd) boundedStart else position
        val nextEnd = if (isEnd) position else boundedEnd
        markError = when {
            position < 0L -> "无法读取当前歌曲的播放位置。"
            known != null && known < 50L -> "音频时间短于 0.050 秒，无法创建片段。"
            known != null && position > known -> "标记超出音频时长 ${formatEditorTime(known)}。"
            nextEnd - nextStart < 50L -> if (isEnd) {
                "终点需比起点至少晚 0.050 秒。"
            } else {
                "起点需比终点至少早 0.050 秒。"
            }
            else -> ""
        }
        if (markError.isEmpty()) {
            startMs = nextStart
            endMs = nextEnd
            focusEnd = isEnd
            draftSyncEndpoint = isEnd
            draftSyncVersion += 1L
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextButton(
                onClick = { if (previewingThisLine) stopAudio() else playLine(false) },
                enabled = previewingThisLine || (canPlayAudio && isPreviewable(line) && isLyricRangeAvailable(line, duration)),
                modifier = Modifier.testTag(originalTag),
            ) {
                Text(if (previewingThisLine) "停止试听" else "原句")
            }
            TextButton(
                onClick = { playLine(true) },
                enabled = canPlayAudio && isPreviewable(line) && isLyricRangeAvailable(line, duration),
                modifier = Modifier.testTag("${tagPrefix}_practice_loop_line"),
            ) {
                Text("单句循环")
            }
            FilledTonalButton(
                onClick = { if (expanded) closePractice() else openPractice() },
                modifier = Modifier
                    .testTag("${tagPrefix}_practice_expand")
                    .semantics {
                        contentDescription = if (expanded) "精听，已展开" else "精听，已收起"
                    },
            ) {
                Text("精听")
            }
        }
        lyricRangeUnavailableReason(line, duration)?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("${tagPrefix}_line_out_of_range"),
            )
        }
        if (expanded && ownsPractice) {
            // Ticket 32: the same two labels as the song's lyric editor, but
            // driven by this card's recording. With no known duration the
            // local scale is the only scale; editing stays available.
            if (duration?.let { it >= 50L } == true) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = { fullRange = !fullRange },
                        modifier = Modifier
                            // Ticket 34: the same 48 dp target as the lyric row's control.
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp)
                            .testTag("${tagPrefix}_practice_full_range"),
                    ) {
                        Text(if (fullRange) "回到本句" else "全曲范围")
                    }
                }
            }
            if (showPracticeMarkers) {
                // Marking uses the full song's own clock, never a preview.
                // The dialog-level wiring lives with the caller: the shared
                // editor reports a mark through the same callback shape.
                val canMarkHere = canPlayAudio &&
                    (playbackState as? PlaybackState.PlayingMain)?.trackId == line.trackId
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PracticeLineAction(
                        label = "标记起点 A",
                        glyph = "reset",
                        enabled = canMarkHere,
                        onClick = { markEndpoint(false) },
                        modifier = Modifier.testTag("${tagPrefix}_practice_mark_a"),
                    )
                    PracticeLineAction(
                        label = "标记终点 B",
                        glyph = "reset",
                        enabled = canMarkHere,
                        onClick = { markEndpoint(true) },
                        modifier = Modifier.testTag("${tagPrefix}_practice_mark_b"),
                    )
                }
                if (markError.isNotEmpty()) {
                    androidx.compose.material3.Text(
                        markError,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("${tagPrefix}_practice_mark_error"),
                    )
                }
            }
            PracticeCompactEditor(
                line = line,
                startMs = startMs,
                endMs = endMs,
                focusEnd = focusEnd,
                fullRange = fullRange,
                draftSyncVersion = draftSyncVersion,
                draftSyncEndpoint = draftSyncEndpoint,
                dragStepMs = preferences.dragStepMs,
                nudgeStepMs = preferences.nudgeStepMs,
                layout = preferences.layout,
                audioUri = uri,
                playheadMs = waveformPlayheadMs,
                waveformLoader = waveformLoader,
                waveformRepository = waveformRepository,
                onSelectLayout = ::selectPracticeLayout,
                layoutTagPrefix = "${tagPrefix}_practice_layout",
                speed = preferences.speed,
                repeatCount = preferences.repeatCount,
                gapMs = preferences.gapMs,
                onChangeSpeed = preferenceStore::setSpeed,
                onChangeRepeatCount = preferenceStore::setRepeatCount,
                onChangeGapMs = preferenceStore::setGapMs,
                autoAudition = preferences.autoAudition,
                onChangeAutoAudition = preferenceStore::setAutoAudition,
                pass = preview?.takeIf { it.purpose == PlaybackPurpose.PRACTICE }?.pass ?: 1,
                totalPasses = preview?.takeIf { it.purpose == PlaybackPurpose.PRACTICE }
                    ?.totalPasses ?: preferences.repeatCount,
                waitingGapMs = preview?.takeIf { it.purpose == PlaybackPurpose.PRACTICE }
                    ?.gapWaitMs ?: 0L,
                onOpenSettings = { showSettings = true },
                enabled = canPlayAudio,
                onFocusEndChange = { focusEnd = it },
                onRangeChange = { nextStart, nextEnd ->
                    startMs = nextStart
                    endMs = nextEnd
                    markError = ""
                },
                wordTokens = wordTokens,
                wordHint = wordHint,
                wordPartialEvidence = tokenization.partialEvidence,
                wordAnchor = wordGesture.anchorTokenIndex,
                wordSelected = wordGesture.selection,
                wordCandidates = wordCandidates,
                onWordTap = ::onWordTapped,
                onWordCandidateAudition = ::auditionWordCandidate,
                onWordCandidateChoose = ::chooseWordCandidate,
                onManualEdit = { wordGesture = wordGesture.afterManualEdit() },
                onBoundaryEdit = { isEnd, nextStart, nextEnd ->
                    val selectionLoop = preview != null &&
                        preview.purpose == PlaybackPurpose.PRACTICE &&
                        preview.loop && preview.lineId == line.lyricLineId
                    if (selectionLoop && canPlayAudio) {
                        cancelAudition()
                        claimPlayback()
                        playback?.previewLine(
                            PreviewRequest(
                                trackId = line.trackId,
                                lineId = line.lyricLineId,
                                uri = uri,
                                startMs = nextStart,
                                endMs = nextEnd,
                                loop = true,
                                purpose = PlaybackPurpose.PRACTICE,
                                speed = preferences.speed,
                                repeatCount = preferences.repeatCount,
                                gapMs = preferences.gapMs,
                            ),
                        )
                    } else if (preferences.autoAudition && canPlayAudio) {
                        val wait = effectiveCoordinator.queueEdit(
                            BoundaryEdit(isEnd, nextStart, nextEnd),
                            SystemClock.elapsedRealtime(),
                        )
                        pending = PendingContextAudition(wait.token, wait.dueAtMs, line.lyricLineId)
                    }
                },
                onPlay = { playSelection(false) },
                onLoop = { playSelection(true) },
                playing = practicePlaying,
                onStop = ::stopAudio,
                onSave = if (clipDao != null) ::prepareClipSave else null,
                onReset = { resetStart, resetEnd ->
                    stopAudio()
                    startMs = resetStart
                    endMs = resetEnd
                    focusEnd = false
                    wordGesture = PracticeWordGesture()
                    wordHint = PRACTICE_WORD_HINT_START
                    if (fullRange) fullRange = false
                },
                trackDurationMs = duration,
                timingUnavailable = !isPracticeRange(line),
                tagPrefix = tagPrefix,
            )
        }
    }
    if (showClipSave && clipDao != null) {
        PracticeClipSaveDialog(
            rangeLabel = "片段范围 ${formatEditorTime(startMs)} – " +
                "${formatEditorTime(endMs)} · " +
                formatPracticeClipDuration(endMs - startMs),
            initialName = clipSaveName,
            tagPrefix = tagPrefix,
            onDismiss = { showClipSave = false },
            onConfirm = ::confirmClipSave,
        )
    }
    if (showSettings) {
        PracticeSettingsDialog(
            preferences = preferences,
            onChangeLayout = ::selectPracticeLayout,
            onChangeDragStep = preferenceStore::setDragStepMs,
            onChangeNudgeStep = preferenceStore::setNudgeStepMs,
            onChangeAutoAudition = preferenceStore::setAutoAudition,
            onChangeSpeed = preferenceStore::setSpeed,
            onChangeRepeatCount = preferenceStore::setRepeatCount,
            onChangeGapMs = preferenceStore::setGapMs,
            onReset = ::resetPracticePreferences,
            onApplyPreferences = preferenceStore::applyAll,
            onBeforeLayoutApply = ::prepareLayoutApply,
            onDismiss = { showSettings = false },
            preferencesTransfer = preferencesTransfer,
        )
    }
}

private data class PendingContextAudition(
    val token: Long,
    val dueAtMs: Long,
    val lineId: Long,
)
