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

            val detail = session.selectRating(rating, 3L, RATED_AT)

            assertEquals(ReviewStage.DETAIL, detail.stage)
            assertEquals(rating, detail.provisionalRating)
            assertEquals(3L, detail.currentLexemeId)
            assertEquals(QUEUE, session.queue)
        }
    }

    @Test
    fun `selecting a rating never touches the queue`() {
        val session = ReviewSessionState(QUEUE.markCompleted(3L))

        val detail = session.selectRating(ReviewRating.FORGET, 2L, RATED_AT)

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
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L, RATED_AT)

        val reRated = detail.selectRating(ReviewRating.FORGET, 4L, RATED_AT)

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
            setOf(
                "observeLanguageSummaries",
                "observeLexemeEntries",
                // T12 adds a read-only context projection; no write seam was
                // introduced by the detail screen.
                "observeLexemeContexts",
            ),
            repositoryMethods,
        )
        assertEquals(
            setOf(
                "observeLexemeCounts",
                "observeDueCounts",
                "observeNewCounts",
                "observeLexemeEntries",
                "observeLexemeContexts",
            ),
            dataSourceMethods,
        )
    }

    @Test
    fun `detail requires both a rating and a bound lexeme id`() {
        ReviewRating.entries.forEach { rating ->
            val detail = ReviewSessionState(QUEUE).selectRating(rating, 3L, RATED_AT)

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
            val detail = ReviewSessionState(QUEUE).selectRating(initial, 3L, RATED_AT)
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
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L, RATED_AT)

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
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L, RATED_AT)

        val reRated = detail
            .rerate(ReviewRating.FUZZY)
            .rerate(ReviewRating.FORGET)

        // "next" records one final result for this lexeme, so the session must
        // hold one value: the last one the user chose.
        assertEquals(ReviewRating.FORGET, reRated.provisionalRating)
        assertEquals(ReviewStage.DETAIL, reRated.stage)
        assertEquals(3L, reRated.currentLexemeId)
        // ...while the recall-page judgement it started from stays frozen.
        assertEquals(ReviewRating.KNOW, reRated.initialRating)
    }

    @Test
    fun `selecting a rating freezes it as the initial rating`() {
        ReviewRating.entries.forEach { rating ->
            val detail = ReviewSessionState(QUEUE).selectRating(rating, 3L, RATED_AT)

            // AC1: the recall-page value is kept as *initial* so "next" can
            // report it next to the final value; before any re-rating the two
            // are the same, so the result must not claim a change.
            assertEquals(rating, detail.initialRating)
            assertEquals(rating, detail.provisionalRating)
            assertEquals(detail.initialRating, detail.provisionalRating)
        }
    }

    @Test
    fun `advance is only valid inside a renderable detail`() {
        // AC1: recall has no confirmed judgement, so it cannot produce a result.
        assertNull(ReviewSessionState(QUEUE).advance(NEXT_AT))
        // A stray judgement on the recall stage must not be confirmable either.
        assertNull(
            ReviewSessionState(QUEUE, ReviewStage.RECALL, ReviewRating.KNOW, 3L, ReviewRating.KNOW)
                .advance(NEXT_AT),
        )
        // Half a detail (no lexeme, or no initial rating to report) is not
        // renderable, so it yields nothing instead of a half-filled result.
        assertNull(ReviewSessionState(QUEUE, ReviewStage.DETAIL, null, null, null).advance(NEXT_AT))
        assertNull(
            ReviewSessionState(QUEUE, ReviewStage.DETAIL, ReviewRating.KNOW, null, ReviewRating.KNOW)
                .advance(NEXT_AT),
        )
        assertNull(
            ReviewSessionState(QUEUE, ReviewStage.DETAIL, ReviewRating.KNOW, 3L).advance(NEXT_AT),
        )
    }

    @Test
    fun `advancing confirms the judgement and returns to recall with the next lexeme`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.KNOW, 3L, RATED_AT)

        val advance = detail.advance(NEXT_AT)

        // AC2: the returned state is a bare recall state — same queue, no stage
        // leftovers — and it carries the result of the lexeme just judged.
        val next = advance as ReviewAdvance.Next
        assertEquals(ReviewStage.RECALL, next.session.stage)
        assertNull(next.session.provisionalRating)
        assertNull(next.session.initialRating)
        assertNull(next.session.currentLexemeId)
        assertFalse(next.session.showsDetail)
        assertEquals(setOf(3L), next.session.queue.completedIds)
        assertEquals(2L, next.session.queue.next)
        // The queue's order, mode and language survive the advance.
        assertEquals(QUEUE.orderedLexemeIds, next.session.queue.orderedLexemeIds)
        assertEquals(ReviewQueueMode.SINGLE, next.session.queue.mode)
        assertEquals("en", next.session.queue.languageTag)

        assertEquals(
            ReviewFinalResult(
                lexemeId = 3L,
                initialRating = ReviewRating.KNOW,
                finalRating = ReviewRating.KNOW,
            ),
            next.result,
        )
        // The session the advance was called on is untouched: transitions are
        // pure, so a re-emission cannot see a half-completed queue.
        assertEquals(emptySet<Long>(), detail.queue.completedIds)
        assertEquals(3L, detail.queue.next)
    }

    @Test
    fun `advancing the last lexeme completes the queue`() {
        val single = ReviewQueueState.fromEntries(
            entries = listOf(ReviewLexemeEntry(3L, "en", "apple")),
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
        )

        val advance = ReviewSessionState(single)
            .selectRating(ReviewRating.FUZZY, 3L, RATED_AT)
            .advance(NEXT_AT)

        // AC3: nothing is left, so there is no next session to show — the caller
        // returns to the review home and still gets the final result.
        val completed = advance as ReviewAdvance.Completed
        assertEquals(
            ReviewFinalResult(3L, ReviewRating.FUZZY, ReviewRating.FUZZY),
            completed.result,
        )
    }

    @Test
    fun `a rerating before next makes the rerated value the final one`() {
        val advance = ReviewSessionState(QUEUE)
            .selectRating(ReviewRating.KNOW, 3L, RATED_AT)
            .rerate(ReviewRating.FORGET)
            .advance(NEXT_AT) as ReviewAdvance.Next

        // AC1: the provisional value becomes the final one only on "next"; the
        // recall-page value is still reported as the initial one, and the change
        // is stated rather than left for every consumer to infer.
        assertEquals(ReviewRating.KNOW, advance.result.initialRating)
        assertEquals(ReviewRating.FORGET, advance.result.finalRating)
        assertTrue(advance.result.wasRerated)
        assertEquals(3L, advance.result.lexemeId)
    }

    @Test
    fun `advancing after a rerating still yields exactly one result`() {
        val next = ReviewSessionState(QUEUE)
            .selectRating(ReviewRating.KNOW, 3L, RATED_AT)
            .rerate(ReviewRating.FUZZY)
            .rerate(ReviewRating.FORGET)
            .advance(NEXT_AT) as ReviewAdvance.Next

        // The re-ratings collapsed into the single confirmed value, and the
        // next lexeme has not been judged yet, so it cannot produce a second
        // result either.
        assertEquals(ReviewRating.FORGET, next.result.finalRating)
        assertNull(next.session.advance(NEXT_AT))
    }

    @Test
    fun `walking the whole queue yields one result per lexeme then completion`() {
        var session = ReviewSessionState(QUEUE)
        val results = mutableListOf<ReviewFinalResult>()
        // A clock that moves forward across cards, so no card is measured from a
        // later instant than the one it was rated at.
        var instant = RATED_AT

        while (true) {
            instant += 1_000L
            val lexemeId = requireNotNull(session.queue.next)
            session = session.selectRating(ReviewRating.KNOW, lexemeId, instant)
            val advance = requireNotNull(session.advance(instant + 100L))
            when (advance) {
                is ReviewAdvance.Next -> {
                    results += advance.result
                    session = advance.session
                }
                is ReviewAdvance.Completed -> {
                    results += advance.result
                    break
                }
            }
        }

        // One result per queued lexeme, in queue order, and the queue ends
        // completed instead of wrapping around.
        assertEquals(QUEUE.orderedLexemeIds, results.map { it.lexemeId })
        assertEquals(listOf(3L, 2L, 1L), results.map { it.lexemeId })
        assertEquals(results.size, results.map { it.lexemeId }.toSet().size)
        assertTrue(results.none { it.wasRerated })
        assertTrue(results.all { it.finalRating == ReviewRating.KNOW })
    }

    @Test
    fun `exiting a detail advances nothing`() {
        val detail = ReviewSessionState(QUEUE).selectRating(ReviewRating.FORGET, 3L, RATED_AT)

        // AC4: "退出" is not "下一词". The session is simply dropped by the
        // caller, so the queue it held still has the same head — and the only
        // result-producing seam stays unused.
        assertEquals(QUEUE, detail.queue)
        assertEquals(emptySet<Long>(), detail.queue.completedIds)
        assertEquals(3L, detail.queue.next)
        // Restarting from the same entries reproduces the same first card.
        val restarted = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
        assertEquals(QUEUE, restarted)
    }

    @Test
    fun `the final result is an in-memory payload without Room mapping`() {
        val fields = ReviewFinalResult::class.java.declaredFields
            .filterNot { it.isSynthetic || it.name.startsWith("$") }

        // T11.6 owns the Review Event row; this payload must stay a plain value
        // so nothing here can be mistaken for (or become) a table. Only the
        // values an event needs are stored: `wasRerated` is derived from the two
        // ratings, so it cannot be supplied disagreeing with them, and T11.8's
        // response time travels with the result because the writer must not
        // re-derive it from a clock that has already moved past the rating.
        assertEquals(
            setOf("lexemeId", "initialRating", "finalRating", "responseTimeMs"),
            fields.map { it.name }.toSet(),
        )
        assertTrue(
            "wasRerated must stay a derived property, not a stored field",
            ReviewFinalResult::class.java.declaredMethods.any { it.name == "getWasRerated" },
        )
        fields.forEach { field ->
            field.annotations.forEach { annotation ->
                assertFalse(
                    "${field.name} is a Room annotation (${annotation.annotationClass.simpleName})",
                    annotation.annotationClass.java.name.startsWith("androidx.room"),
                )
            }
        }
    }

    @Test
    fun `session transitions only accept in-memory values`() {
        // Structural guard for AC3, not the only evidence for it: every method
        // that returns a `ReviewSessionState` may only take pure, session-local
        // values, so no DAO, database, Context or executor can reach these
        // seams and no Review Event or State row can be written from here.
        // The method *names* are deliberately not pinned: T11.5 added `advance()`
        // (the result-carrying seam, covered by the test above) and a later
        // ticket may widen `copy`, and either is still an in-memory transition
        // rather than a persistence seam.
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
        /**
         * The clock the signature-carrying tests use. The instants are only
         * "a plausible order of events" here; the exact response-time arithmetic
         * is asserted in `ResponseTimeTest`.
         */
        const val RATED_AT = 1_000_400L
        const val NEXT_AT = 1_001_000L
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "en", "linger"),
            ReviewLexemeEntry(3L, "en", "apple"),
            ReviewLexemeEntry(4L, "ja", "残る"),
        )
        val QUEUE = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
    }
}
