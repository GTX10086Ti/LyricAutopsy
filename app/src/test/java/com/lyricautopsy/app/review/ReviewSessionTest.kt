package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure session semantics of T11.3: any judgement moves recall → detail, carries
 * the provisional rating *and* the lexeme id it was made on, and nothing here
 * writes to persistence.
 */
class ReviewSessionTest {
    @Test
    fun `every rating moves recall to detail with its own provisional rating`() {
        ReviewRating.entries.forEach { rating ->
            val session = ReviewSessionState(QUEUE)

            val detail = session.selectRating(rating, 3L)

            assertEquals(ReviewStage.DETAIL, detail.stage)
            assertEquals(rating, detail.provisionalRating)
            assertEquals(3L, detail.currentLexemeId)
            assertEquals(QUEUE, session.queue)
        }
    }

    @Test
    fun `selecting a rating never touches the queue`() {
        val session = ReviewSessionState(QUEUE.markCompleted(3L))

        val detail = session.selectRating(ReviewRating.FORGET, 2L)

        assertEquals(session.queue.orderedLexemeIds, detail.queue.orderedLexemeIds)
        assertEquals(session.queue.completedIds, detail.queue.completedIds)
        assertEquals(session.queue.next, detail.queue.next)
        assertEquals(ReviewQueueMode.SINGLE, detail.queue.mode)
        assertEquals("en", detail.queue.languageTag)
        // The judgement is bound to the card the user read, not to the queue's
        // first remaining id, which a re-emission may change.
        assertEquals(2L, detail.currentLexemeId)
        assertEquals(ReviewRating.FORGET, detail.provisionalRating)
    }

    @Test
    fun `a fresh session starts at recall without a provisional rating`() {
        val session = ReviewSessionState(QUEUE)

        assertEquals(ReviewStage.RECALL, session.stage)
        assertNull(session.provisionalRating)
        assertNull(session.currentLexemeId)
        assertFalse(session.showsDetail)
    }

    @Test
    fun `re-rating while in detail is a no-op until T11_4`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L)

        val reRated = detail.selectRating(ReviewRating.FORGET, 4L)

        // T11.4 owns re-rating; T11.3 must neither change the rating nor
        // rebind the detail to another lexeme behind its back.
        assertEquals(detail, reRated)
        assertEquals(ReviewRating.KNOW, reRated.provisionalRating)
        assertEquals(3L, reRated.currentLexemeId)
        assertEquals(ReviewStage.DETAIL, reRated.stage)
    }

    @Test
    fun `provisional label is explicit about not being final`() {
        assertEquals("暂定判断：认识", provisionalRatingLabel(ReviewRating.KNOW))
        assertEquals("暂定判断：模糊", provisionalRatingLabel(ReviewRating.FUZZY))
        assertEquals("暂定判断：忘记", provisionalRatingLabel(ReviewRating.FORGET))
    }

    @Test
    fun `all three options carry a Chinese label and a readable meaning`() {
        assertEquals(listOf("认识", "模糊", "忘记"), ReviewRating.entries.map { it.label })
        ReviewRating.entries.forEach { rating ->
            assertTrue(
                "${rating.name} needs a readable description",
                rating.description.isNotBlank() && rating.description != rating.label,
            )
        }
        assertEquals(
            (setOf("认识", "模糊", "忘记")).size,
            ReviewRating.entries.map { it.label }.toSet().size,
        )
    }

    @Test
    fun `review data seams expose only read operations`() {
        // Exact method sets, not a prefix heuristic: any write entry point added
        // to either seam fails this test by name, so no Review Event (T11.6) or
        // Review State (T11.7) row can be written from T11.3's code path.
        val repositoryMethods = ReviewRepository::class.java.declaredMethods
            .map { it.name }
            .toSet()
        val dataSourceMethods = ReviewLexemeDataSource::class.java.declaredMethods
            .map { it.name }
            .toSet()

        assertEquals(
            setOf("observeLanguageSummaries", "observeLexemeEntries"),
            repositoryMethods,
        )
        assertEquals(
            setOf("observeLexemeCounts", "observeLexemeEntries"),
            dataSourceMethods,
        )
    }

    @Test
    fun `detail requires both a rating and a bound lexeme id`() {
        ReviewRating.entries.forEach { rating ->
            val detail = ReviewSessionState(QUEUE).selectRating(rating, 3L)

            assertTrue("${rating.name} should reach a renderable detail", detail.showsDetail)
            assertEquals(3L, detail.currentLexemeId)
            assertEquals(rating, detail.provisionalRating)
        }

        // A detail stage missing either half is not renderable: half a session
        // must fall back to recall instead of showing a judgement or a word on
        // its own.
        assertFalse(
            ReviewSessionState(QUEUE, ReviewStage.DETAIL, null, null).showsDetail,
        )
        assertFalse(
            ReviewSessionState(QUEUE, ReviewStage.DETAIL, ReviewRating.KNOW, null).showsDetail,
        )
        assertFalse(
            // Recall keeps its judgement half out of the detail path too.
            ReviewSessionState(QUEUE, ReviewStage.RECALL, ReviewRating.KNOW, 3L).showsDetail,
        )
    }

    private companion object {
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "en", "linger"),
            ReviewLexemeEntry(3L, "en", "apple"),
            ReviewLexemeEntry(4L, "ja", "残る"),
        )
        val QUEUE = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
    }
}
