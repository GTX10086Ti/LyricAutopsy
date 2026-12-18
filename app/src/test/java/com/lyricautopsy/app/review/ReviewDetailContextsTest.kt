package com.lyricautopsy.app.review

import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T12's pure mapping/language/filtering rules, testable without Room or Compose. */
class ReviewDetailContextsTest {
    @Test
    fun `contexts are language filtered and stably ordered across songs`() {
        val rows = listOf(
            context(occurrenceId = 30L, trackId = 2L, lineOrder = 2, languageTag = "en"),
            context(occurrenceId = 10L, trackId = 1L, lineOrder = 3, languageTag = "en"),
            context(occurrenceId = 20L, trackId = 1L, lineOrder = 1, languageTag = "ja"),
            context(occurrenceId = 5L, trackId = 1L, lineOrder = 1, languageTag = "en"),
        )

        val english = orderReviewContexts(rows, "en")

        assertEquals(listOf(5L, 10L, 30L), english.map { it.occurrenceId })
        assertEquals(listOf(20L), orderReviewContexts(rows, "ja").map { it.occurrenceId })
        assertEquals(emptyList<Long>(), orderReviewContexts(rows, "fr").map { it.occurrenceId })
    }

    @Test
    fun `a dictionary occurrence gloss never masquerades as a contextual sense`() {
        val copied = context(
            contextualMeaning = "萦绕",
            provenance = LexemeProvenance.DICTIONARY.storageKey,
        )
        assertNull(copied.contextualSense())
        assertEquals("萦绕", copied.dictionaryGloss())

        val generated = context(
            contextualMeaning = "在此处指余音",
            provenance = LexemeProvenance.GENERATED.storageKey,
        )
        assertEquals("在此处指余音", generated.contextualSense())
    }

    @Test
    fun `the head form meaning wins over a labelled occurrence copy`() {
        val context = context(
            baseMeaning = "记忆",
            contextualMeaning = "萦绕",
            provenance = LexemeProvenance.DICTIONARY.storageKey,
        )
        assertEquals("记忆", context.dictionaryGloss())
    }

    @Test
    fun `mapping and pronunciation labels name both sides explicitly`() {
        val english = context(surface = "lingers", ipa = "/ˈlɪŋɡəz/")
        assertEquals(
            "Surface：lingers → 词条（Lexeme）：linger",
            surfaceToLexemeLabel(english),
        )
        assertEquals("IPA：/ˈlɪŋɡəz/", reviewPronunciationLabel(english))
        assertEquals(
            "读音（假名）：のこる",
            reviewPronunciationLabel(context(reading = "のこる")),
        )
        assertEquals("发音：—", reviewPronunciationLabel(context()))
    }

    @Test
    fun `an empty context list keeps the mapping line with an explicit dash`() {
        // The answer must not lose its Surface → Lexeme line just because the
        // selected language has no occurrence left: the surface side becomes an
        // explicit dash, the lexeme side stays the judged form.
        assertEquals(
            "Surface：— → 词条（Lexeme）：linger",
            surfaceFallbackLabel("linger"),
        )
    }

    @Test
    fun `missing and blocked audio are explicit states not silent failures`() = runBlocking {
        val healthy = MediaSourceEntity(
            trackId = 1L,
            sourceKind = "LOCAL_FILE",
            locator = "content://audio/1",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
        assertEquals(
            ReviewTrackAudio.Available("content://audio/1"),
            reviewTrackAudio(healthy),
        )
        assertEquals(
            ReviewTrackAudio.Unavailable("未关联音频"),
            reviewTrackAudio(null),
        )
        assertTrue(healthy.copy(locator = "  ").let { reviewTrackAudio(it) } is ReviewTrackAudio.Unavailable)
        assertEquals(
            ReviewTrackAudio.Unavailable("音频不可用，请重新关联音频。"),
            reviewTrackAudio(
                healthy.copy(healthState = MediaHealthState.STALE_PERMISSION.storageKey),
            ),
        )
        // Ticket 24: readable temporary access stays playable with the shared warning.
        assertEquals(
            ReviewTrackAudio.Available(
                "content://audio/1",
                warning = "仅临时可读，失效后可重新关联",
            ),
            reviewTrackAudio(
                healthy.copy(
                    healthState = MediaHealthState.NOT_PERSISTABLE.storageKey,
                    permissionState = "NOT_PERSISTABLE",
                ),
            ),
        )
        // Verified app-private restores and legacy lowercase persisted rows do not
        // require a document grant once the stored health is healthy.
        val privateUri = "file:///data/user/0/com.lyricautopsy.app/files/a.mp3"
        assertEquals(
            ReviewTrackAudio.Available(privateUri),
            reviewTrackAudio(
                healthy.copy(
                    locator = privateUri,
                    permissionState = "APP_PRIVATE",
                ),
            ),
        )
        assertEquals(
            ReviewTrackAudio.Available(privateUri),
            reviewTrackAudio(
                healthy.copy(
                    locator = privateUri,
                    permissionState = "persisted",
                ),
            ),
        )
        // Relinking-required and error media states are unavailable with a reason.
        assertTrue(
            reviewTrackAudio(
                healthy.copy(
                    healthState = MediaHealthState.STALE_PERMISSION.storageKey,
                    permissionState = "RELINK_REQUIRED",
                    permissionDetail = "迁移后需要重新关联音频",
                ),
            ) is ReviewTrackAudio.Unavailable,
        )
        assertEquals(
            ReviewTrackAudio.Unavailable("本地音频读取权限为错误状态"),
            reviewTrackAudio(
                healthy.copy(
                    healthState = MediaHealthState.ERROR.storageKey,
                    permissionState = "ERROR",
                    permissionDetail = "本地音频读取权限为错误状态",
                ),
            ),
        )
    }

    /** Ticket 32: the chosen context's own duration travels with its audio. */
    @Test
    fun `audio states carry the recording duration of each context`() = runBlocking {
        val rows = listOf(
            context(occurrenceId = 1L, trackId = 1L),
            context(occurrenceId = 2L, trackId = 2L),
        )
        val source = object : TrackMediaSourceDataSource {
            override fun observeMediaSource(trackId: Long) = flowOf(
                MediaSourceEntity(
                    trackId = trackId,
                    sourceKind = "LOCAL_FILE",
                    locator = "content://audio/$trackId",
                    healthState = MediaHealthState.HEALTHY.storageKey,
                    permissionState = "GRANTED",
                    permissionDetail = null,
                    createdAt = 0L,
                ),
            )
        }

        val states = observeReviewTrackAudio(
            flowOf(rows), source, flowOf(mapOf(1L to 8_000L, 2L to 40_000L)),
        ).first()

        assertEquals(ReviewTrackAudio.Available("content://audio/1", 8_000L), states[1L])
        assertEquals(ReviewTrackAudio.Available("content://audio/2", 40_000L), states[2L])
    }

    @Test
    fun `audio states follow the context list and cover every distinct track`() = runBlocking {
        val rows = listOf(
            context(occurrenceId = 1L, trackId = 1L),
            context(occurrenceId = 2L, trackId = 2L),
            context(occurrenceId = 3L, trackId = 1L),
        )
        val source = object : TrackMediaSourceDataSource {
            override fun observeMediaSource(trackId: Long) = flowOf(
                if (trackId == 1L) {
                    MediaSourceEntity(
                        trackId = trackId,
                        sourceKind = "LOCAL_FILE",
                        locator = "content://audio/1",
                        healthState = MediaHealthState.HEALTHY.storageKey,
                        permissionState = "GRANTED",
                        permissionDetail = null,
                        createdAt = 0L,
                    )
                } else {
                    null
                },
            )
        }

        val states = observeReviewTrackAudio(flowOf(rows), source).first()

        assertEquals(2, states.size)
        assertEquals(ReviewTrackAudio.Available("content://audio/1"), states[1L])
        assertEquals(ReviewTrackAudio.Unavailable("未关联音频"), states[2L])
    }
}

private fun context(
    occurrenceId: Long = 1L,
    trackId: Long = 1L,
    lineOrder: Int = 1,
    languageTag: String = "en",
    surface: String = "linger",
    ipa: String? = null,
    reading: String? = null,
    baseMeaning: String? = null,
    contextualMeaning: String? = null,
    provenance: String? = null,
): ReviewLexemeContext = ReviewLexemeContext(
    occurrenceId = occurrenceId,
    lexemeId = 1L,
    lyricLineId = occurrenceId,
    lineOrder = lineOrder,
    languageTag = languageTag,
    surface = surface,
    utf16Start = 0,
    utf16End = surface.length,
    normalizedForm = "linger",
    displayForm = "linger",
    partOfSpeech = "verb",
    ipa = ipa,
    reading = reading,
    baseMeaning = baseMeaning,
    meaningSource = null,
    contextualMeaning = contextualMeaning,
    provenance = provenance,
    trackId = trackId,
    trackTitle = "Song $trackId",
)
