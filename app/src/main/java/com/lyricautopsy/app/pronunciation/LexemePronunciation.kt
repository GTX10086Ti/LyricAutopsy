package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationPackDao
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What one speaker tap produced; nothing here writes study data. */
sealed interface PronunciationPlayResult {
    data class Played(val recordingUuid: String, val label: String) : PronunciationPlayResult

    /** No playable recording exists for this entry right now. */
    data object None : PronunciationPlayResult

    data class Failed(val reason: String) : PronunciationPlayResult
}

/**
 * Ticket 17: the ordered playable recordings of one entry. Called again on
 * every tap so a removed file, a disabled pack or a new import is honoured
 * without reopening the screen.
 */
interface LexemePronunciationSource {
    suspend fun candidates(owner: LexemePronunciationOwner): List<LexemePronunciationCandidate>
}

/**
 * Ticket 17: local headword playback. The real adapter decodes a private file;
 * tests supply a recording double. Ticket 18 replaces the bare "play once" with
 * the playback coordinator hand-off, so this seam stays free of song state.
 */
interface LexemePronunciationPlayer {
    /** Starts one playback of [file] from its beginning, replacing any previous one. */
    fun play(file: File): Boolean

    fun stop()
}

/**
 * Ticket 17: the card's speaker control. Reading availability and playing are
 * separate calls, and both ask the source again, so a tap rechecks the file
 * instead of trusting what the card showed when it was composed.
 */
interface LexemePronunciation {
    suspend fun candidates(owner: LexemePronunciationOwner): List<LexemePronunciationCandidate>

    suspend fun play(owner: LexemePronunciationOwner): PronunciationPlayResult

    fun stop()
}

class DefaultLexemePronunciation(
    private val source: LexemePronunciationSource,
    private val player: LexemePronunciationPlayer,
) : LexemePronunciation {
    override suspend fun candidates(
        owner: LexemePronunciationOwner,
    ): List<LexemePronunciationCandidate> =
        runCatching { source.candidates(owner) }.getOrDefault(emptyList())

    override suspend fun play(owner: LexemePronunciationOwner): PronunciationPlayResult {
        val candidate = candidates(owner).firstOrNull() ?: return PronunciationPlayResult.None
        return if (player.play(candidate.file)) {
            PronunciationPlayResult.Played(candidate.recordingUuid, candidate.label)
        } else {
            PronunciationPlayResult.Failed("无法播放该录音：${candidate.label}")
        }
    }

    override fun stop() = player.stop()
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
) : LexemePronunciationSource {
    override suspend fun candidates(
        owner: LexemePronunciationOwner,
    ): List<LexemePronunciationCandidate> = withContext(Dispatchers.IO) {
        val root = environment.pronunciationRoot()
        resolveLexemePronunciationCandidates(
            reading = owner.reading,
            personal = dao.personalAttachments(owner.lexemeId),
            packRows = dao.candidateRows(owner.language, owner.normalizedForm),
            resolveFile = { relativePath -> File(root, relativePath) },
            playable = { file -> file.isFile && file.length() > 0L },
        )
    }
}
