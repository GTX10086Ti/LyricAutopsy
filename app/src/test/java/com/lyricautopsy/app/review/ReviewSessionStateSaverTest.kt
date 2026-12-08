package com.lyricautopsy.app.review

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * T11.8 slot layout of the saved review session.
 *
 * The session is saved as a flat list, so adding the two timing instants is a
 * schema change of its own: an older save must be dropped (back to the review
 * home) instead of being restored with invented instants, and a malformed
 * instant must degrade to "unmeasured" instead of producing a bogus response
 * time. The round trip is checked on the value, not on a screen.
 */
class ReviewSessionStateSaverTest {
    @Test
    fun `a detail session round-trips through ten slots with its timing`() {
        val session = ReviewSessionState(QUEUE, recallShownAt = 1_000L)
            .selectRating(ReviewRating.FUZZY, 3L, ratedAt = 1_400L)
            .rerate(ReviewRating.FORGET)

        val slots = save(session)

        // AC1: ten slots — the eight T11.5 values plus `recallShownAt` and
        // `firstRatingAt`.
        assertEquals(10, slots.size)
        val restored = ReviewSessionStateSaver.restore(slots)
        assertEquals(session, restored)
        // The measurement survives recreation exactly, so a rotated process does
        // not lose (or restart) the response time of the open card.
        assertEquals(400L, restored?.responseTimeMs)
        assertEquals(ReviewRating.FORGET, restored?.provisionalRating)
        assertEquals(ReviewRating.FUZZY, restored?.initialRating)
    }

    /**
     * A recall page is shown *fresh* after restoration, so its saved display
     * instant is dropped instead of reused: measuring from it would charge the
     * entire time the app spent in the background to the learner's response
     * time. The screen stamps `now()` when the card appears; until then the
     * session has no display instant and therefore no fabricated duration.
     */
    @Test
    fun `a restored recall session forgets its display instant until the page is shown`() {
        val session = ReviewSessionState(QUEUE, recallShownAt = 2_000L)

        val restored = ReviewSessionStateSaver.restore(save(session))

        assertEquals(ReviewStage.RECALL, restored?.stage)
        assertEquals(QUEUE, restored?.queue)
        assertNull(restored?.recallShownAt)
        assertNull(restored?.firstRatingAt)
        assertNull(restored?.responseTimeMs)
        // Rating the restored card before the page was re-stamped measured
        // nothing at all — never "1970 until now" and never the hours off device.
        val rated = restored!!.selectRating(ReviewRating.KNOW, 3L, ratedAt = 1_000_000L)
        assertNull(rated.responseTimeMs)
    }

    /** A detail is mid-measurement, but its measurement is already closed. */
    @Test
    fun `a restored detail keeps its display instant so the measured duration survives`() {
        val session = ReviewSessionState(QUEUE, recallShownAt = 2_000L)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = 2_250L)

        val restored = ReviewSessionStateSaver.restore(save(session))

        assertEquals(ReviewStage.DETAIL, restored?.stage)
        assertEquals(2_000L, restored?.recallShownAt)
        assertEquals(2_250L, restored?.firstRatingAt)
        assertEquals(250L, restored?.responseTimeMs)
    }

    @Test
    fun `an older eight-slot save restores as no session`() {
        // T11.5/T11.6/T11.7 saved eight slots. Restoring one would mean
        // measuring from an instant nobody recorded, so the session is dropped
        // and the user lands on the review home instead.
        val legacySlots = save(ReviewSessionState(QUEUE, recallShownAt = 1_000L)).take(8)

        assertNull(ReviewSessionStateSaver.restore(legacySlots))
    }

    @Test
    fun `a malformed timing slot degrades to unmeasured instead of a wrong number`() {
        val slots = save(
            ReviewSessionState(QUEUE, recallShownAt = 1_000L)
                .selectRating(ReviewRating.KNOW, 3L, ratedAt = 1_200L),
        ).toMutableList()
        slots[9] = "not-a-timestamp"

        val restored = ReviewSessionStateSaver.restore(slots)

        // Everything else survives; only the unusable instant becomes "unknown",
        // so no event can be stamped with a fabricated duration.
        assertEquals(ReviewStage.DETAIL, restored?.stage)
        assertEquals(3L, restored?.currentLexemeId)
        assertNull(restored?.firstRatingAt)
        assertNull(restored?.responseTimeMs)
    }

    @Test
    fun `a detail save missing its rating clears the timing too`() {
        val slots = save(
            ReviewSessionState(QUEUE, recallShownAt = 1_000L)
                .selectRating(ReviewRating.KNOW, 3L, ratedAt = 1_200L),
        ).toMutableList()
        // Drop the provisional rating: the detail is no longer renderable, so it
        // is downgraded to recall.
        slots[5] = ""

        val restored = ReviewSessionStateSaver.restore(slots)

        assertEquals(ReviewStage.RECALL, restored?.stage)
        // The recall page it falls back to has not been answered, so it must not
        // inherit the finished detail's first-rating instant...
        assertNull(restored?.firstRatingAt)
        assertNull(restored?.responseTimeMs)
        // ...nor its display instant: that page is shown now, so it is stamped
        // by the screen and nothing from the dropped detail leaks into it.
        assertNull(restored?.recallShownAt)
    }

    @Test
    fun `an empty save restores as no session`() {
        assertNull(ReviewSessionStateSaver.restore(save(null)))
    }

    /** Runs the real `listSaver` with a permissive scope, like `rememberSaveable`. */
    @Suppress("UNCHECKED_CAST")
    private fun save(state: ReviewSessionState?): List<Any> {
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val saved = ReviewSessionStateSaver.run { scope.run { save(state) } }
        return saved as? List<Any> ?: emptyList()
    }

    private companion object {
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "en", "linger"),
            ReviewLexemeEntry(3L, "en", "apple"),
        )
        val QUEUE = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
    }
}
