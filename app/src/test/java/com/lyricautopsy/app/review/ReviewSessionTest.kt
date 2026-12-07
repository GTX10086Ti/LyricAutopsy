package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure session semantics of the review machine: any judgement moves recall →
 * detail, carries the provisional rating *and* the lexeme id it was made on,
 * a re-rating rewrites only that provisional value, and nothing here writes to
 * persistence.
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
    fun `re-rating in detail keeps selectRating a no-op so rerate stays separate`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L)

        val reRated = detail.selectRating(ReviewRating.FORGET, 4L)

        // selectRating keeps its recall-only contract; T11.4's re-rating is the
        // separate `rerate` seam and must not smuggle a lexeme re-bind either.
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
    fun `every re-rating option has its own stable test tag`() {
        val tags = ReviewRating.entries.map { reratingTestTag(it) }

        assertEquals(
            listOf(
                "review_detail_rate_know",
                "review_detail_rate_fuzzy",
                "review_detail_rate_forget",
            ),
            tags,
        )
        assertEquals(tags.size, tags.toSet().size)
        // The detail buttons must not reuse the recall page's tags.
        ReviewRating.entries.forEach { rating ->
            assertTrue(reratingTestTag(rating) != ratingTestTag(rating))
        }
    }

    @Test
    fun `both stages build their rating tags from the shared slug`() {
        // One slug per option, shared by recall and detail, so the two screens
        // cannot drift apart (and neither needs its own `when`).
        assertEquals(listOf("know", "fuzzy", "forget"), ReviewRating.entries.map { it.slug })
        ReviewRating.entries.forEach { rating ->
            assertEquals("review_rating_" + rating.slug, ratingTestTag(rating))
            assertEquals("review_detail_rate_" + rating.slug, reratingTestTag(rating))
        }
        // The re-rating row is titled like the prototype: "改判：[认识][模糊][忘记]".
        assertEquals("改判", RERATE_TITLE)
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

    @Test
    fun `rerating rewrites only the provisional value`() {
        ReviewRating.entries.forEach { initial ->
            val detail = ReviewSessionState(QUEUE).selectRating(initial, 3L)
            ReviewRating.entries.forEach { turned ->
                val reRated = detail.rerate(turned)

                // AC2: only the provisional value moves; the stage, the bound
                // lexeme and the queue keep their values (value equality is
                // enough — the test must not pin the instances).
                assertEquals(turned, reRated.provisionalRating)
                assertEquals(ReviewStage.DETAIL, reRated.stage)
                assertEquals(3L, reRated.currentLexemeId)
                assertTrue(reRated.showsDetail)
                assertEquals(QUEUE, reRated.queue)
            }
        }
    }

    @Test
    fun `rerating neither advances nor completes the queue`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L)

        val reRated = detail.rerate(ReviewRating.FORGET)

        // AC4: re-rating is not "next" — the queue keeps its order, its
        // completed set and its head, so the same lexeme is still current.
        assertEquals(QUEUE.orderedLexemeIds, reRated.queue.orderedLexemeIds)
        assertEquals(QUEUE.completedIds, reRated.queue.completedIds)
        assertEquals(QUEUE.next, reRated.queue.next)
        assertEquals(3L, reRated.queue.next)
        assertEquals("en", reRated.queue.languageTag)
        assertEquals(ReviewQueueMode.SINGLE, reRated.queue.mode)
    }

    @Test
    fun `rerating outside a renderable detail is a no-op`() {
        val recall = ReviewSessionState(QUEUE)
        assertSame(recall, recall.rerate(ReviewRating.FORGET))

        // Half a detail (rating or lexeme missing) is not renderable, so it has
        // nothing to re-rate either: the stray rating is left as it was instead
        // of being "confirmed" through this seam.
        val noLexeme = ReviewSessionState(QUEUE, ReviewStage.DETAIL, ReviewRating.KNOW, null)
        assertSame(noLexeme, noLexeme.rerate(ReviewRating.FORGET))
        assertEquals(ReviewRating.KNOW, noLexeme.rerate(ReviewRating.FORGET).provisionalRating)
    }

    @Test
    fun `two reratings keep only the last judgement`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L)

        val reRated = detail
            .rerate(ReviewRating.FUZZY)
            .rerate(ReviewRating.FORGET)

        // T11.5 records one final result for this lexeme, so the session must
        // hold one value: the last one the user chose.
        assertEquals(ReviewRating.FORGET, reRated.provisionalRating)
        assertEquals(ReviewStage.DETAIL, reRated.stage)
        assertEquals(3L, reRated.currentLexemeId)
    }

    @Test
    fun `session transitions only accept in-memory values`() {
        // Structural guard for AC3, not the only evidence for it: every method
        // that returns a `ReviewSessionState` may only take pure, session-local
        // values, so no DAO, database, Context or executor can reach these
        // seams and no Review Event or State row can be written from here.
        // The method *names* are deliberately not pinned: T11.5 adds
        // `advance(queue)` and a later ticket may widen `copy`, and either is
        // still an in-memory transition rather than a persistence seam.
        val transitions = ReviewSessionState::class.java.declaredMethods.filter {
            !it.isSynthetic &&
                !it.name.contains('$') &&
                ReviewSessionState::class.java.isAssignableFrom(it.returnType)
        }
        assertFalse("the session must expose at least one transition", transitions.isEmpty())

        // `Class` values, so nullability is invisible here: `Long?` and `Long`
        // both erase to `Long`/`long`, and `List<Long>?` to `List`.
        val allowedParameters = setOf(
            ReviewSessionState::class.java,
            ReviewQueueState::class.java,
            ReviewStage::class.java,
            ReviewRating::class.java,
            String::class.java,
            java.lang.Long::class.java,
            Long::class.javaPrimitiveType,
            java.lang.Integer::class.java,
            Int::class.javaPrimitiveType,
            java.lang.Boolean::class.java,
            Boolean::class.javaPrimitiveType,
        )
        transitions.forEach { method ->
            method.parameterTypes.forEach { type ->
                val inMemory = type in allowedParameters ||
                    List::class.java.isAssignableFrom(type) ||
                    Set::class.java.isAssignableFrom(type)
                assertTrue(
                    "${method.name} takes ${type.name}, which is not an in-memory session type",
                    inMemory,
                )
            }
        }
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
