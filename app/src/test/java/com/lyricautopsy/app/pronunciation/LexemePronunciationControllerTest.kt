package com.lyricautopsy.app.pronunciation

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 17: one tap on a song card's speaker plays the matching local
 * recording once and asks the library again every time, so a file removed
 * between two taps is never played from a stale answer.
 *
 * Ticket 18 moved readiness into the decoder ([LexemePronunciationPlayer]),
 * so these cases use a synchronously ready double; the delayed, out-of-order
 * and interrupted cases live in [LexemePronunciationHandoffTest].
 */
class LexemePronunciationControllerTest {
    private val owner = LexemePronunciationOwner(
        lexemeId = 42L,
        language = "ja",
        normalizedForm = "残る",
        reading = "のこる",
    )
    private val source = RecordingSource()
    private val player = RecordingPlayer()
    private val pronunciation = DefaultLexemePronunciation(source, player)

    @Test
    fun tapPlaysTheFirstCandidateOnce() = runBlocking {
        source.result = listOf(candidate("r-1"), candidate("r-2"))

        val result = pronunciation.play(owner)

        assertEquals(listOf("r-1.mp3"), player.played.map { it.name })
        assertEquals(PronunciationPlayResult.Played("r-1", "r-1 录音"), result)
        assertEquals(listOf(owner), source.owners)
        assertEquals(
            LexemePronunciationState.Speaking(owner, "r-1", "r-1 录音"),
            pronunciation.state.value,
        )
    }

    @Test
    fun everyTapAsksTheLibraryAgainAndPlaysAgain() = runBlocking {
        source.result = listOf(candidate("r-1"))

        pronunciation.play(owner)
        source.result = listOf(candidate("r-2"))
        val second = pronunciation.play(owner)

        assertEquals(2, source.owners.size)
        assertEquals(listOf("r-1.mp3", "r-2.mp3"), player.played.map { it.name })
        assertEquals(PronunciationPlayResult.Played("r-2", "r-2 录音"), second)
    }

    @Test
    fun withoutPlayableRecordingsNothingIsPlayed() = runBlocking {
        source.result = emptyList()

        val result = pronunciation.play(owner)

        assertEquals(PronunciationPlayResult.None, result)
        assertTrue(player.played.isEmpty())
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
    }

    @Test
    fun aRemovedFileBetweenTwoTapsStopsPlayback() = runBlocking {
        source.result = listOf(candidate("r-1"))
        pronunciation.play(owner)

        // The source now reports nothing playable: no second playback happens.
        source.result = emptyList()
        val result = pronunciation.play(owner)

        assertEquals(PronunciationPlayResult.None, result)
        assertEquals(1, player.played.size)
        assertTrue(player.stopped)
    }

    @Test
    fun playerFailureIsReported() = runBlocking {
        source.result = listOf(candidate("r-1"))
        player.starts = false

        val result = pronunciation.play(owner)

        assertTrue(result is PronunciationPlayResult.Failed)
        assertEquals(1, player.preparedCount)
        assertEquals(0, player.played.size)
    }

    @Test
    fun aFailingLibraryIsAnEmptyAnswerInsteadOfACrash() = runBlocking {
        source.failure = IllegalStateException("database closed")

        assertEquals(emptyList<LexemePronunciationCandidate>(), pronunciation.candidates(owner))
        assertEquals(PronunciationPlayResult.None, pronunciation.play(owner))
    }

    private fun candidate(uuid: String) = LexemePronunciationCandidate(
        recordingUuid = uuid,
        label = "$uuid 录音",
        file = File("/managed/$uuid.mp3"),
        personal = false,
        preferred = false,
    )

    private class RecordingSource : LexemePronunciationSource {
        var result: List<LexemePronunciationCandidate> = emptyList()
        var failure: RuntimeException? = null
        val owners = mutableListOf<LexemePronunciationOwner>()

        override suspend fun candidates(
            owner: LexemePronunciationOwner,
        ): List<LexemePronunciationCandidate> {
            owners += owner
            failure?.let { throw it }
            return result
        }
    }

    /** Ready immediately, exactly like a tiny local file on a warm decoder. */
    private class RecordingPlayer : LexemePronunciationPlayer {
        var starts = true
        var preparedCount = 0
        var stopped = false
        val played = mutableListOf<File>()
        private var listener: LexemePronunciationPlayerListener? = null
        private var preparedFile: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            preparedCount += 1
            this.listener = listener
            preparedFile = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            if (!starts) return false
            played += preparedFile ?: return false
            return true
        }

        override fun stop() {
            stopped = true
            listener = null
            preparedFile = null
        }
    }
}
