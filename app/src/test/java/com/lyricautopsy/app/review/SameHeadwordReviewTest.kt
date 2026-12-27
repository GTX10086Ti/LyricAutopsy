package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 07 pure rules: two lexemes with the same language and normalized
 * headword stay separate in the queue, expose only the prompt and their own
 * learner-written cue before reveal, and keep provisional/submitted ratings
 * bound to the exact peer that was judged.
 */
class SameHeadwordReviewTest {
    private val peerA = ReviewLexemeEntry(10L, "ja", "生", recallCue = "食物相关")
    private val peerB = ReviewLexemeEntry(11L, "ja", "生", recallCue = null)
    private val peerBlank = ReviewLexemeEntry(12L, "ja", "生", recallCue = "   ")
    private val entries = listOf(peerA, peerB, peerBlank)

    @Test
    fun `recall card exposes only the prompt and its own learner-written cue`() {
        val queue = ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "ja")
        assertEquals(listOf(10L, 11L, 12L), queue.orderedLexemeIds)

        val cardA = requireNotNull(recallCardOf(queue, entries, 10L))
        val cardB = requireNotNull(recallCardOf(queue, entries, 11L))
        val cardBlank = requireNotNull(recallCardOf(queue, entries, 12L))

        assertEquals("区分提示：食物相关", cardA.cueLabel)
        assertNull(cardB.cueLabel)
        assertNull(cardBlank.cueLabel)
        assertEquals("复习词条：生，语言：日语", cardA.contentDescription)
        assertEquals("复习词条：生，语言：日语", cardB.contentDescription)
        assertEquals(10L, cardA.lexemeId)
        assertEquals(11L, cardB.lexemeId)
    }

    @Test
    fun `advancing one peer keeps the other peer queued with its own cue`() {
        val queue = ReviewQueueState.fromEntries(entries.take(2), ReviewQueueMode.SINGLE, "ja")
        val started = ReviewSessionState(queue = queue, recallShownAt = 1_000L)

        // Nothing is produced until a rating is chosen and then submitted.
        assertNull(started.advance(advanceAt = 2_000L))
        assertNull(started.provisionalRating)

        val ratedA = started.selectRating(ReviewRating.KNOW, lexemeId = 10L, ratedAt = 1_500L)
        assertEquals(ReviewStage.DETAIL, ratedA.stage)
        assertEquals(10L, ratedA.currentLexemeId)
        assertEquals(ReviewRating.KNOW, ratedA.provisionalRating)
        assertEquals(ReviewRating.KNOW, ratedA.initialRating)
        assertEquals(listOf(10L, 11L), ratedA.queue.remaining)

        val advanced = ratedA.advance(advanceAt = 2_000L)
            as? ReviewAdvance.Next ?: throw AssertionError("expected the other peer to remain")
        assertEquals(10L, advanced.result.lexemeId)
        assertEquals(ReviewRating.KNOW, advanced.result.finalRating)
        assertEquals(ReviewStage.RECALL, advanced.session.stage)
        assertNull(advanced.session.provisionalRating)
        assertNull(advanced.session.currentLexemeId)
        assertEquals(listOf(11L), advanced.session.queue.remaining)

        val nextCard = requireNotNull(recallCardOf(advanced.session.queue, entries))
        assertEquals(11L, nextCard.lexemeId)
        assertNull(nextCard.cueLabel)
        assertEquals("第 2 / 2 词条", nextCard.progressLabel)

        val ratedB = advanced.session.selectRating(ReviewRating.FORGET, 11L, ratedAt = 2_500L)
        val completed = ratedB.advance(advanceAt = 3_000L)
            as? ReviewAdvance.Completed ?: throw AssertionError("expected completion")
        assertEquals(11L, completed.result.lexemeId)
        assertEquals(ReviewRating.FORGET, completed.result.finalRating)
    }

    @Test
    fun `provisional rerating stays bound to the judged peer until next`() {
        val queue = ReviewQueueState.fromEntries(entries.take(2), ReviewQueueMode.SINGLE, "ja")
        val session = ReviewSessionState(queue = queue, recallShownAt = 100L)
        val detail = session.selectRating(ReviewRating.FORGET, 11L, ratedAt = 200L)
        val rerated = detail.rerate(ReviewRating.KNOW)

        assertEquals(11L, rerated.currentLexemeId)
        assertEquals(ReviewRating.FORGET, rerated.initialRating)
        assertEquals(ReviewRating.KNOW, rerated.provisionalRating)
        assertEquals(listOf(10L, 11L), rerated.queue.remaining)

        val next = rerated.advance(advanceAt = 300L) as? ReviewAdvance.Next
            ?: throw AssertionError("peer A must still be queued")
        assertEquals(11L, next.result.lexemeId)
        assertTrue(next.result.wasRerated)
        assertEquals(ReviewRating.KNOW, next.result.finalRating)
        assertEquals(100L, next.result.responseTimeMs)

        val cardA = requireNotNull(recallCardOf(next.session.queue, entries))
        assertEquals(10L, cardA.lexemeId)
        assertEquals("区分提示：食物相关", cardA.cueLabel)
        assertFalse(next.session.queue.completedIds.contains(10L))
    }

    @Test
    fun `recall card carries no answer fields beyond the learner cue`() {
        val card = ReviewRecallCard(
            lexemeId = 10L,
            languageTag = "ja",
            normalizedForm = "生",
            position = 1,
            total = 2,
            recallCue = "食物相关",
        )
        val exposed = listOfNotNull(
            card.normalizedForm,
            card.languageLabel,
            card.badgeLabel,
            card.progressLabel,
            card.contentDescription,
            card.cueLabel,
        ).joinToString(" ")
        listOf("なま", "せい", "生的", "生命", "名词", "发音", "读音").forEach { answer ->
            assertFalse("unexpected answer leak '$answer' in $exposed", exposed.contains(answer))
        }
        assertNotNull(card.cueLabel)
    }
}
