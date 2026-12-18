package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Manifest matching is the import's gate: the lyrics fingerprint decides whether
 * the whole package is usable, and every other fingerprint difference is only a
 * warning. These are pure rules, so they are tested as data in and data out —
 * no database, no file, no network.
 *
 * The assertions check the typed outcome ([GrammarPackRejection] /
 * [GrammarPackMetadataMismatch]), never the Chinese wording: the wording is for
 * the learner and may be reworded without changing a single decision. Only the
 * dedicated [GrammarPackManifestMatch.message] test pins the text, and there it
 * only requires the three refusals to stay distinguishable.
 */
class GrammarPackMatchTest {
    @Test
    fun `an identical manifest matches`() {
        val result = matchManifest(manifest(), expectation())

        assertEquals(GrammarPackManifestMatch.Match, result)
    }

    @Test
    fun `a lyrics fingerprint difference rejects the package`() {
        val result = matchManifest(
            manifest(lyricsFingerprint = OTHER_LYRICS_FINGERPRINT),
            expectation(),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH, rejected.cause)
        // The detail keeps both values for logs, not for decisions.
        assertTrue(rejected.detail.contains(OTHER_LYRICS_FINGERPRINT))
        assertTrue(rejected.detail.contains(LYRICS_FINGERPRINT))
    }

    @Test
    fun `a track fingerprint difference only warns`() {
        val result = matchManifest(
            manifest(trackFingerprint = "another-source-fingerprint"),
            expectation(),
        )

        val warning = result as GrammarPackManifestMatch.Warning
        assertEquals(
            listOf(GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS),
            warning.reasons,
        )
    }

    @Test
    fun `a different primary language on both sides only warns`() {
        val result = matchManifest(
            manifest(primaryLanguage = "ja"),
            expectation(primaryLanguage = "en"),
        )

        val warning = result as GrammarPackManifestMatch.Warning
        assertEquals(
            listOf(GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_DIFFERS),
            warning.reasons,
        )
        // Both sides' values survive into the rendered warning.
        assertTrue(warning.detail.contains("ja"))
        assertTrue(warning.detail.contains("en"))
    }

    @Test
    fun `a pack without primary language warns but a known-language pack against an unknown one does not`() {
        val undeclared = matchManifest(
            manifest(primaryLanguage = null),
            expectation(primaryLanguage = "en"),
        )
        val undeclaredWarning = undeclared as GrammarPackManifestMatch.Warning
        assertEquals(
            listOf(GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_UNDECLARED),
            undeclaredWarning.reasons,
        )

        // The library has no language and the pack names one: nothing to
        // contradict, so this is still a plain match. The asymmetry is
        // deliberate — only the library side can be fallen back from.
        val libraryUnknown = matchManifest(
            manifest(primaryLanguage = "en"),
            expectation(primaryLanguage = null),
        )
        assertEquals(GrammarPackManifestMatch.Match, libraryUnknown)
    }

    @Test
    fun `two metadata differences produce two reasons in a stable order`() {
        val result = matchManifest(
            manifest(trackFingerprint = "another-source-fingerprint", primaryLanguage = "ja"),
            expectation(primaryLanguage = "en"),
        )

        val warning = result as GrammarPackManifestMatch.Warning
        assertEquals(
            listOf(
                GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS,
                GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_DIFFERS,
            ),
            warning.reasons,
        )
        // One learner-facing line per reason.
        assertEquals(2, warning.message().lines().size)
    }

    @Test
    fun `a different track uuid rejects the package`() {
        val result = matchManifest(
            manifest(trackExternalUuid = "22222222-2222-2222-2222-222222222222"),
            expectation(trackExternalUuid = TRACK_UUID),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.TRACK_UUID_MISMATCH, rejected.cause)
        assertTrue(rejected.detail.contains(TRACK_UUID))
        assertTrue(rejected.detail.contains("22222222-2222-2222-2222-222222222222"))
    }

    @Test
    fun `a lyrics mismatch rejects even when metadata also differs`() {
        val result = matchManifest(
            manifest(
                trackFingerprint = "another-source-fingerprint",
                lyricsFingerprint = OTHER_LYRICS_FINGERPRINT,
                primaryLanguage = "ja",
            ),
            expectation(),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH, rejected.cause)
    }

    @Test
    fun `prompt model time and batch differences never affect the match`() {
        val result = matchManifest(
            manifest(
                promptVersion = "grammar-request-v2",
                model = "another-model",
                generatedAt = null,
                batchIndex = 3,
                batchTotal = 4,
            ),
            expectation(),
        )

        assertEquals(GrammarPackManifestMatch.Match, result)
    }

    @Test
    fun `an uppercase fingerprint is malformed rather than a lyrics change`() {
        // A model that rewrote the hex produces a 64-character value that is
        // not a fingerprint at all: calling that "the lyrics changed" would
        // send the learner to re-export a request it never needed.
        val result = matchManifest(
            manifest(lyricsFingerprint = LYRICS_FINGERPRINT.uppercase()),
            expectation(),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, rejected.cause)
    }

    @Test
    fun `a malformed fingerprint on the library side is rejected too`() {
        val result = matchManifest(
            manifest(),
            expectation(lyricsFingerprint = "not-a-fingerprint"),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, rejected.cause)
    }

    @Test
    fun `the fingerprint format is checked before the song identity`() {
        val result = matchManifest(
            manifest(
                trackExternalUuid = "22222222-2222-2222-2222-222222222222",
                lyricsFingerprint = LYRICS_FINGERPRINT.uppercase(),
            ),
            expectation(),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, rejected.cause)
    }

    @Test
    fun `the three refusals and the match stay distinguishable in their message`() {
        val wrongSong = matchManifest(
            manifest(trackExternalUuid = "22222222-2222-2222-2222-222222222222"),
            expectation(),
        ).message()
        val staleLyrics = matchManifest(
            manifest(lyricsFingerprint = OTHER_LYRICS_FINGERPRINT),
            expectation(),
        ).message()
        val malformed = matchManifest(
            manifest(lyricsFingerprint = "oops"),
            expectation(),
        ).message()
        val matched = matchManifest(manifest(), expectation()).message()

        val messages = listOf(wrongSong, staleLyrics, malformed, matched)
        assertTrue(messages.all { it.isNotBlank() })
        assertEquals(messages.size, messages.toSet().size)
        // The stale-lyrics wording must not be reused for a malformed value.
        assertNotEquals(staleLyrics, malformed)
    }

    @Test
    fun `the lyrics fingerprint of two known lines is a pinned hash`() {
        // A hard-coded baseline: a change to the mapping (field order, the
        // separator, the language fallback) breaks this on purpose. The value
        // is SHA-256 over "en|Hello|1\0Hello\0en\0en|World|1\0World\0en\0".
        val lines = listOf(
            lyricLine(order = 1, text = "Hello"),
            lyricLine(order = 2, text = "World"),
        )

        assertEquals(
            "804f93c085d610de20069347f129587f01b14efdd7f2cd7e4bb5452683c7b191",
            lyricsFingerprintOf(lines),
        )
    }

    @Test
    fun `buildRequest and lyricsFingerprintOf agree on shuffled lines with untagged ones`() {
        // The regression the two fingerprints must never regress on: the value
        // an export writes and the value an import compares against are the
        // same function of the same rows, including sorting and the empty
        // language of untagged lines.
        val shuffled = listOf(
            lyricLine(order = 3, text = "Third", language = null),
            lyricLine(order = 1, text = "First"),
            lyricLine(order = 2, text = "Second", language = null),
        )

        val request = buildRequest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = VERSION,
            trackTitle = "Midnight Static",
            primaryLanguage = "en",
            trackFingerprint = TRACK_FINGERPRINT,
            lines = shuffled,
            generatedAt = 1L,
        )

        assertEquals(lyricsFingerprintOf(shuffled), request.lyricsFingerprint)
        // Sorting is the mapping's job, so the row order must not matter.
        assertEquals(
            lyricsFingerprintOf(shuffled.sortedBy { it.lineOrder }),
            request.lyricsFingerprint,
        )
        assertTrue(request.batches.single().lines.any { it.language == "" })
    }

    @Test
    fun `matching versions are computed from every version's original fingerprint`() {
        val versions = mapOf(
            "version-a" to LYRICS_FINGERPRINT,
            "version-b" to OTHER_LYRICS_FINGERPRINT,
            "version-c" to LYRICS_FINGERPRINT,
        )

        // Two versions share identical originals: both are candidates, so a
        // legacy v1 pack can never be treated as unambiguous for this Song.
        assertEquals(
            setOf("version-a", "version-c"),
            matchingVersionsFor(LYRICS_FINGERPRINT, versions),
        )
        assertEquals(
            setOf("version-b"),
            matchingVersionsFor(OTHER_LYRICS_FINGERPRINT, versions),
        )
        // A fingerprint no version has (or a blank one) matches nothing.
        assertTrue(matchingVersionsFor("f".repeat(64), versions).isEmpty())
        assertTrue(matchingVersionsFor("   ", mapOf("version-a" to "   ")).isEmpty())
    }

    private fun manifest(
        trackExternalUuid: String = TRACK_UUID,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = LYRICS_FINGERPRINT,
        versionUuid: String? = VERSION,
        primaryLanguage: String? = "en",
        promptVersion: String? = "grammar-request-v1",
        model: String? = "model-x",
        generatedAt: Long? = 1_700_000_000_000L,
        batchIndex: Int? = 1,
        batchTotal: Int? = 1,
    ): GrammarPackManifest = GrammarPackManifest(
        trackExternalUuid = trackExternalUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint,
        versionUuid = versionUuid,
        primaryLanguage = primaryLanguage,
        promptVersion = promptVersion,
        model = model,
        explanationLanguage = "zh",
        generatedAt = generatedAt,
        batchIndex = batchIndex,
        batchTotal = batchTotal,
    )

    private fun expectation(
        trackExternalUuid: String = TRACK_UUID,
        trackFingerprint: String = TRACK_FINGERPRINT,
        lyricsFingerprint: String = LYRICS_FINGERPRINT,
        primaryLanguage: String? = "en",
        versionUuid: String = VERSION,
        targetIsActive: Boolean = true,
        matchingVersionUuids: Set<String> = setOf(versionUuid),
    ): GrammarPackExpectation = GrammarPackExpectation(
        trackExternalUuid = trackExternalUuid,
        versionUuid = versionUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprint,
        primaryLanguage = primaryLanguage,
        targetIsActive = targetIsActive,
        matchingVersionUuids = matchingVersionUuids,
    )

    private fun lyricLine(
        order: Int,
        text: String,
        language: String? = "en",
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of(language, text, 1),
    )

    private companion object {
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val VERSION = "dddd0001-2222-3333-4444-555555555555"

        /** A source fingerprint: opaque to the match, so any string is valid. */
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"

        /** Real shape: 64 lowercase hex characters. */
        const val LYRICS_FINGERPRINT =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val OTHER_LYRICS_FINGERPRINT =
            "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
    }
}
