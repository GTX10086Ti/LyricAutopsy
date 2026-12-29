package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackInterruption
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** What one speaker tap produced; nothing here writes study data. */
sealed interface PronunciationPlayResult {
    /** The recording is audible now, after the song was parked for it. */
    data class Played(val recordingUuid: String, val label: String) : PronunciationPlayResult

    /** No playable recording exists for this entry right now. */
    data object None : PronunciationPlayResult

    data class Failed(val reason: String) : PronunciationPlayResult

    /**
     * Ticket 18: a newer tap, a deliberate playback, a hidden card, leaving the
     * screen or an interrupted output replaced this request before it sounded.
     * Nothing was played and the song keeps its normal rules.
     */
    data object Cancelled : PronunciationPlayResult
}

/**
 * Ticket 18: what the speaker currently does for the reader's cards. Only the
 * latest request is ever represented, so a card can show readiness without
 * implying a queue.
 */
sealed interface LexemePronunciationState {
    data object Idle : LexemePronunciationState

    /** Lookup or decoding is in progress; the song keeps playing meanwhile. */
    data class Preparing(val owner: LexemePronunciationOwner) : LexemePronunciationState

    data class Speaking(
        val owner: LexemePronunciationOwner,
        val recordingUuid: String,
        val label: String,
    ) : LexemePronunciationState
}

/**
 * Ticket 17: the ordered playable recordings of one entry. Called again on
 * every tap so a removed file, a disabled pack or a new import is honoured
 * without reopening the screen.
 */
interface LexemePronunciationSource {
    suspend fun candidates(owner: LexemePronunciationOwner): List<LexemePronunciationCandidate>

    /** Ticket 19: ordered playable rows with source and duration for **选择发音**. */
    suspend fun choices(owner: LexemePronunciationOwner): List<LexemePronunciationChoice> =
        candidates(owner).map { candidate ->
            LexemePronunciationChoice(
                recordingUuid = candidate.recordingUuid,
                label = candidate.label,
                sourceLabel = if (candidate.personal) "个人录音" else "发音包",
                durationMs = 0L,
                preferred = candidate.preferred,
                personal = candidate.personal,
                file = candidate.file,
            )
        }

    /** Ticket 23: eligible pack files that still need explicit confirmation. */
    suspend fun ambiguousPackRecordings(
        owner: LexemePronunciationOwner,
    ): List<AmbiguousPackRecording> = emptyList()
}

/**
 * Ticket 18: one local recording prepared on demand.
 *
 * [prepare] must not sound anything: readiness means the decoder accepted the
 * file, which is the moment the song may be parked. Exactly one listener call
 * follows a prepare, and [stop] detaches it so a late completion or error from
 * a replaced player is inert.
 */
interface LexemePronunciationPlayer {
    fun prepare(file: File, listener: LexemePronunciationPlayerListener)

    /**
     * Takes audio focus for the handoff without sounding anything, so a refused
     * or unavailable output fails before the song is parked. False means the
     * recording must not start.
     */
    fun arm(): Boolean

    /** Starts the prepared file once; false means it could not sound. */
    fun start(): Boolean

    /** Stops and releases the current player; no callback follows. */
    fun stop()
}

interface LexemePronunciationPlayerListener {
    /** The decoder accepted the file; nothing is audible yet. */
    fun onReady() = Unit

    /** Lookup or decoding failed before the recording could start. */
    fun onFailed(reason: String) = Unit

    /**
     * Audio focus or the output route was denied or lost, even transiently. The
     * player is already stopped, so the remaining utterance can never reach the
     * speaker or restart on reconnection.
     */
    fun onInterrupted(reason: String) = Unit

    /** The recording reached its own end. */
    fun onCompleted() = Unit
}

/**
 * Ticket 17/18: the card's speaker control. Reading availability and playing
 * are separate calls, and both ask the source again, so a tap rechecks the file
 * instead of trusting what the card showed when it was composed.
 */
interface LexemePronunciation {
    /** The latest request only; idle when nothing is being prepared or spoken. */
    val state: StateFlow<LexemePronunciationState>

    suspend fun candidates(owner: LexemePronunciationOwner): List<LexemePronunciationCandidate>

    suspend fun play(owner: LexemePronunciationOwner): PronunciationPlayResult

    /** Ticket 19: preview one chosen recording without changing the star. */
    suspend fun play(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PronunciationPlayResult

    suspend fun choices(owner: LexemePronunciationOwner): List<LexemePronunciationChoice>

    /** Ticket 23: pack files pending explicit confirmation for this entry. */
    suspend fun ambiguousPackRecordings(
        owner: LexemePronunciationOwner,
    ): List<AmbiguousPackRecording> = emptyList()

    /**
     * Ticket 18: the card for [owner] left the screen (scrolled away, hidden or
     * disposed). Pending and sounding speech for that entry ends at once.
     */
    fun onCardHidden(owner: LexemePronunciationOwner) = Unit

    /** Ends pending and active speech without touching study data or playback. */
    fun cancel() = stop()

    fun stop()

    /** Ticket 18: drops the playback listener; the instance stops being usable. */
    fun release() = stop()
}

/**
 * Ticket 18: the latest visible request wins.
 *
 * A tap numbers a request instance, cancels whatever was pending or sounding
 * and starts a lookup. Readiness is the decoder's answer, not the file lookup,
 * so the song keeps playing through repeats, practice gaps and automatic
 * returns until the recording can actually sound. Only then is the song parked
 * and the recording started once.
 *
 * Every later event is checked against the instance that caused it: a ready
 * callback from a replaced request, a card that has left the screen, a
 * deliberate playback through the app, the notification or the headphones, a
 * lost output route or a transient focus loss cancels instead of playing.
 */
class DefaultLexemePronunciation(
    private val source: LexemePronunciationSource,
    private val player: LexemePronunciationPlayer,
    private val playback: PlaybackController? = null,
) : LexemePronunciation {
    private val _state = MutableStateFlow<LexemePronunciationState>(LexemePronunciationState.Idle)
    override val state: StateFlow<LexemePronunciationState> = _state.asStateFlow()

    private var requestInstance = 0L
    private var pending: PendingRequest? = null
    private var active: ActiveSpeech? = null

    private val interruptionListener: (PlaybackInterruption) -> Unit = { reason ->
        if (reason == PlaybackInterruption.USER_PLAYBACK) cancel()
    }

    init {
        playback?.addPlaybackInterruptionListener(interruptionListener)
    }

    override suspend fun candidates(
        owner: LexemePronunciationOwner,
    ): List<LexemePronunciationCandidate> =
        runCatching { source.candidates(owner) }.getOrDefault(emptyList())

    override suspend fun play(owner: LexemePronunciationOwner): PronunciationPlayResult {
        val instance = beginRequest(owner)
        val candidate = candidates(owner).firstOrNull()
        if (!isLatest(instance)) return PronunciationPlayResult.Cancelled
        if (candidate == null) {
            settle(instance)
            return PronunciationPlayResult.None
        }
        return awaitReadiness(instance, owner, candidate)
    }

    override suspend fun play(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PronunciationPlayResult {
        val instance = beginRequest(owner)
        val candidate = candidates(owner).find { it.recordingUuid == recordingUuid }
        if (!isLatest(instance)) return PronunciationPlayResult.Cancelled
        if (candidate == null) {
            settle(instance)
            return PronunciationPlayResult.None
        }
        return awaitReadiness(instance, owner, candidate)
    }

    override suspend fun choices(owner: LexemePronunciationOwner): List<LexemePronunciationChoice> =
        runCatching { source.choices(owner) }.getOrDefault(emptyList())

    override suspend fun ambiguousPackRecordings(
        owner: LexemePronunciationOwner,
    ): List<AmbiguousPackRecording> =
        runCatching { source.ambiguousPackRecordings(owner) }.getOrDefault(emptyList())

    override fun onCardHidden(owner: LexemePronunciationOwner) {
        val hidden = pending?.owner == owner || active?.owner == owner
        if (hidden) cancel()
    }

    override fun cancel() {
        val pendingNow = pending
        val hadRequest = pendingNow != null || active != null
        pending = null
        active = null
        // Every in-flight instance becomes stale, including one still looking up.
        requestInstance += 1
        player.stop()
        _state.value = LexemePronunciationState.Idle
        if (hadRequest) pendingNow?.continuation?.resumeIfActive(PronunciationPlayResult.Cancelled)
    }

    override fun stop() = cancel()

    override fun release() {
        cancel()
        playback?.removePlaybackInterruptionListener(interruptionListener)
    }

    private fun beginRequest(owner: LexemePronunciationOwner): Long {
        val pendingNow = pending
        pending = null
        active = null
        player.stop()
        requestInstance += 1
        _state.value = LexemePronunciationState.Preparing(owner)
        // A replaced request reports cancellation instead of a stale success.
        pendingNow?.continuation?.resumeIfActive(PronunciationPlayResult.Cancelled)
        return requestInstance
    }

    private suspend fun awaitReadiness(
        instance: Long,
        owner: LexemePronunciationOwner,
        candidate: LexemePronunciationCandidate,
    ): PronunciationPlayResult = suspendCancellableCoroutine { continuation ->
        pending = PendingRequest(instance, owner, candidate, continuation)
        continuation.invokeOnCancellation {
            if (pending?.instance == instance) {
                pending = null
                player.stop()
                _state.value = LexemePronunciationState.Idle
            }
        }
        // A synchronous ready callback is possible, so the pending request must
        // already be recorded before the decoder is asked.
        player.prepare(candidate.file, listenerFor(instance))
    }

    private fun listenerFor(instance: Long) = object : LexemePronunciationPlayerListener {
        override fun onReady() = onPlayerReady(instance)

        override fun onFailed(reason: String) = onPlayerFailed(instance, reason)

        override fun onInterrupted(reason: String) = onPlayerInterrupted(instance, reason)

        override fun onCompleted() = onPlayerCompleted(instance)
    }

    private fun onPlayerReady(instance: Long) {
        val request = pending?.takeIf { it.instance == instance } ?: return
        // Focus and the output are checked first: a refused handoff must fail
        // while the song keeps its normal playback rules.
        if (!player.arm()) {
            settleFailed(instance, "无法获取音频焦点")
            return
        }
        // Ticket 18: the song, any line, loop or audition only stops now that the
        // recording is really ready and allowed to sound.
        playback?.parkForPronunciation()
        if (!isLatest(instance)) return
        if (!player.start()) {
            settleFailed(instance, "无法播放该录音：${request.candidate.label}")
            return
        }
        pending = null
        active = ActiveSpeech(instance, request.owner)
        _state.value = LexemePronunciationState.Speaking(
            owner = request.owner,
            recordingUuid = request.candidate.recordingUuid,
            label = request.candidate.label,
        )
        request.continuation.resumeIfActive(
            PronunciationPlayResult.Played(
                recordingUuid = request.candidate.recordingUuid,
                label = request.candidate.label,
            ),
        )
    }

    private fun onPlayerFailed(instance: Long, reason: String) {
        if (pending?.instance == instance) {
            settleFailed(instance, reason)
            return
        }
        // A failure after handoff leaves the song parked and no stale request.
        if (active?.instance == instance) {
            active = null
            player.stop()
            _state.value = LexemePronunciationState.Idle
        }
    }

    private fun onPlayerInterrupted(instance: Long, reason: String) {
        if (pending?.instance != instance && active?.instance != instance) return
        val pendingNow = pending?.takeIf { it.instance == instance }
        pending = null
        active = null
        // The player already stopped itself: never resume, never retry.
        player.stop()
        _state.value = LexemePronunciationState.Idle
        pendingNow?.continuation?.resumeIfActive(PronunciationPlayResult.Cancelled)
    }

    private fun onPlayerCompleted(instance: Long) {
        if (active?.instance != instance) return
        active = null
        player.stop()
        _state.value = LexemePronunciationState.Idle
    }

    private fun settle(instance: Long) {
        if (!isLatest(instance)) return
        pending = null
        active = null
        _state.value = LexemePronunciationState.Idle
    }

    private fun settleFailed(instance: Long, reason: String) {
        if (pending?.instance != instance) return
        val pendingNow = pending
        pending = null
        active = null
        player.stop()
        if (isLatest(instance)) _state.value = LexemePronunciationState.Idle
        pendingNow?.continuation?.resumeIfActive(PronunciationPlayResult.Failed(reason))
    }

    private fun isLatest(instance: Long): Boolean = instance == requestInstance

    private data class PendingRequest(
        val instance: Long,
        val owner: LexemePronunciationOwner,
        val candidate: LexemePronunciationCandidate,
        val continuation: CancellableContinuation<PronunciationPlayResult>,
    )

    private data class ActiveSpeech(
        val instance: Long,
        val owner: LexemePronunciationOwner,
    )
}

private fun CancellableContinuation<PronunciationPlayResult>.resumeIfActive(
    result: PronunciationPlayResult,
) {
    if (isActive) resume(result)
}

/**
 * Ticket 17: the production source over the installed pronunciation library.
 * Managed audio lives under the private pronunciation root; availability is
 * rechecked here on every call, so a deleted file simply stops being a
 * candidate and no network request is ever involved.
 */
class RoomLexemePronunciationSource(
    private val dao: PronunciationPackDao,
    private val environment: PronunciationPackEnvironment,
    private val lexemeDao: LexemeDao? = null,
) : LexemePronunciationSource {
    override suspend fun candidates(
        owner: LexemePronunciationOwner,
    ): List<LexemePronunciationCandidate> = withContext(Dispatchers.IO) {
        val root = environment.pronunciationRoot()
        val context = resolveContext(owner)
        resolveLexemePronunciationCandidates(
            reading = context.effectiveOwner.reading,
            personal = personalRows(context.effectiveOwner),
            packRows = context.packRows,
            resolveFile = { relativePath -> File(root, relativePath) },
            playable = { file -> file.isFile && file.length() > 0L },
            confirmedPackRows = context.confirmedRows,
            knownReadings = context.knownReadings,
        )
    }

    override suspend fun choices(owner: LexemePronunciationOwner): List<LexemePronunciationChoice> =
        withContext(Dispatchers.IO) {
            val context = resolveContext(owner)
            val effectiveOwner = context.effectiveOwner
            val personalDetails = personalDetailRows(effectiveOwner).associateBy { it.recordingUuid }
            val packRows = context.packRows.associateBy { it.recordingUuid } +
                context.confirmedRows.associateBy { it.recordingUuid }
            val packNames = packRows.values
                .mapNotNull { it.packUuid }
                .distinct()
                .associateWith { packUuid -> dao.findPack(packUuid)?.displayName }
            candidates(effectiveOwner).map { candidate ->
                val sourceLabel = when {
                    candidate.personal -> "个人录音"
                    else -> {
                        val packUuid = packRows[candidate.recordingUuid]?.packUuid
                        packNames[packUuid] ?: "发音包"
                    }
                }
                val durationMs = personalDetails[candidate.recordingUuid]?.durationMs
                    ?: packRows[candidate.recordingUuid]?.durationMs
                    ?: 0L
                LexemePronunciationChoice(
                    recordingUuid = candidate.recordingUuid,
                    label = candidate.label,
                    sourceLabel = sourceLabel,
                    durationMs = durationMs,
                    preferred = candidate.preferred,
                    personal = candidate.personal,
                    file = candidate.file,
                )
            }
        }

    override suspend fun ambiguousPackRecordings(
        owner: LexemePronunciationOwner,
    ): List<AmbiguousPackRecording> = withContext(Dispatchers.IO) {
        val root = environment.pronunciationRoot()
        val context = resolveContext(owner)
        val confirmedIds = context.targetId
            ?.let { dao.confirmedRecordingUuidsForTarget(it) }
            .orEmpty()
            .toSet()
        val pendingRows = pendingConfirmationPackRows(
            reading = context.effectiveOwner.reading,
            packRows = context.packRows,
            knownReadings = context.knownReadings,
            confirmedRecordingUuids = confirmedIds,
            resolveFile = { relativePath -> File(root, relativePath) },
            playable = { file -> file.isFile && file.length() > 0L },
        )
        val packNames = pendingRows.mapNotNull { it.packUuid }.distinct()
            .associateWith { packUuid -> dao.findPack(packUuid)?.displayName }
        pendingRows.mapNotNull { row ->
            val relativePath = row.relativePath ?: return@mapNotNull null
            val packUuid = row.packUuid ?: return@mapNotNull null
            AmbiguousPackRecording(
                recordingUuid = row.recordingUuid,
                label = row.label,
                packUuid = packUuid,
                sourceLabel = packNames[packUuid] ?: "发音包",
                durationMs = row.durationMs,
                file = File(root, relativePath),
            )
        }
    }

    private suspend fun resolveContext(owner: LexemePronunciationOwner): OwnerQueryContext {
        val lexeme = if (owner.lexemeId != 0L) lexemeDao?.lexemeById(owner.lexemeId) else null
        val normalizedForm = lexeme?.normalizedForm ?: normalizeOwnerForm(owner)
        val freshReading = lexeme?.reading ?: owner.reading
        val effectiveOwner = owner.copy(
            normalizedForm = normalizedForm,
            reading = freshReading,
        )
        val targetId = dao.targetIdForOwner(effectiveOwner)
        val packRows = dao.candidateRowsForLexeme(
            effectiveOwner.language,
            normalizedForm,
            effectiveOwner.lexemeId,
            targetId,
        )
        val confirmedRows = targetId?.let { dao.confirmedPackRowsForTarget(it) }.orEmpty()
        val peerReadings = lexemeDao
            ?.lexemesForHeadword(effectiveOwner.language, normalizedForm)
            ?.map { it.reading }
            .orEmpty()
        return OwnerQueryContext(
            effectiveOwner = effectiveOwner,
            targetId = targetId,
            packRows = packRows,
            confirmedRows = confirmedRows,
            knownReadings = peerReadings + listOf(freshReading),
        )
    }

    private fun normalizeOwnerForm(owner: LexemePronunciationOwner): String {
        val language = SupportedLanguage.fromTag(owner.language) ?: return owner.normalizedForm
        return runCatching {
            VocabularyHeadwordNormalizer.normalize(language, owner.normalizedForm)
        }.getOrDefault(owner.normalizedForm)
    }

    private data class OwnerQueryContext(
        val effectiveOwner: LexemePronunciationOwner,
        val targetId: Long?,
        val packRows: List<PronunciationCandidateRow>,
        val confirmedRows: List<PronunciationCandidateRow>,
        val knownReadings: List<String?>,
    )

    private suspend fun personalRows(owner: LexemePronunciationOwner): List<PersonalPronunciationRow> =
        dao.personalRowsForOwner(owner)

    private suspend fun personalDetailRows(owner: LexemePronunciationOwner): List<PersonalPronunciationDetailRow> =
        if (owner.lexemeId != 0L) {
            dao.personalAttachmentDetails(owner.lexemeId)
        } else {
            val targetId = dao.targetIdForOwner(owner) ?: return emptyList()
            dao.personalAttachmentsForTarget(targetId).map { row ->
                PersonalPronunciationDetailRow(
                    recordingUuid = row.recordingUuid,
                    label = row.label,
                    customLabel = row.customLabel,
                    readingKey = row.readingKey,
                    relativePath = row.relativePath,
                    sortOrder = row.sortOrder,
                    preferred = row.preferred,
                    durationMs = dao.recordingByUuid(row.recordingUuid)?.durationMs ?: 0L,
                    packDisplayName = null,
                )
            }
        }
}
