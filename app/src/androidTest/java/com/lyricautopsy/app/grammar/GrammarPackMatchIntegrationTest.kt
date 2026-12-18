package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.2 acceptance criteria against real persisted rows.
 *
 * The expectation is built from the database through [lyricsFingerprintOf] and
 * the real [LineKey] values, and the pack manifest copies those values. This
 * proves the manifest check is fed by the same mapping the export uses, not by
 * a second implementation that could drift. The pack is assembled by hand
 * because the request document and the pack document are different formats;
 * the parser is covered by its own test.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackMatchIntegrationTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private var trackId: Long = 0L

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_UUID,
                title = "Midnight Static",
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = TRACK_FINGERPRINT,
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                lyricLine(1, "Hello world", "en"),
                lyricLine(2, "Sing it again", "en"),
                lyricLine(3, "One more time", "en"),
            ),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aPackBuiltFromThePersistedLinesMatches() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines)

        // The fingerprint came from the real rows and the manifest copies it,
        // so the check must accept the pack.
        assertEquals(GrammarPackManifestMatch.Match, matchManifest(pack.manifest, expectationFor(lines)))
        // Sanity: the key used is the persisted stable key, not a local id.
        assertEquals(listOf("en|Hello world|1", "en|Sing it again|1", "en|One more time|1"), lines.map { it.lineKey })
    }

    @Test
    fun editingOneLineRejectsThePackForAStaleLyricsRevision() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines)

        // The learner corrected one line after the pack was produced. Only the
        // lyrics fingerprint changes; the stored pack still names the old text.
        val corrected = lines.map { line ->
            if (line.lineOrder == 2) line.copy(normalizedText = "Sing it once more") else line
        }

        val result = matchManifest(pack.manifest, expectationFor(corrected))
        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH, rejected.cause)
    }

    @Test
    fun aMetadataOnlyDifferenceWarnsButStillMatchesTheLyrics() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines)

        // Same song and same lyrics, but the manifest claims another source
        // fingerprint — a metadata-only difference, so a warning, not a reject.
        val retagged = pack.copy(
            manifest = pack.manifest.copy(trackFingerprint = "another-source-fingerprint"),
        )

        val result = matchManifest(retagged.manifest, expectationFor(lines))
        val warning = result as GrammarPackManifestMatch.Warning
        assertEquals(
            listOf(GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS),
            warning.reasons,
        )
    }

    @Test
    fun aPackForAnotherTrackIsRejectedEvenWithMatchingLyrics() = runBlocking {
        val lines = trackDao.observeLyricLines(trackId).first()
        val pack = packFor(lines)

        val result = matchManifest(
            pack.manifest.copy(trackExternalUuid = "another-track"),
            expectationFor(lines),
        )

        val rejected = result as GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.TRACK_UUID_MISMATCH, rejected.cause)
    }

    /**
     * Builds the manifest from the current rows through the export mapping, the
     * way a real export would: the fingerprints are [lyricsFingerprintOf] and
     * the stored track's source fingerprint, not invented strings.
     */
    private suspend fun packFor(lines: List<LyricLineEntity>): GrammarPack {
        val track = track()
        return GrammarPack(
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            manifest = GrammarPackManifest(
                trackExternalUuid = track.externalUuid,
                versionUuid = TRACK_UUID,
                trackFingerprint = track.sourceFingerprint,
                lyricsFingerprint = lyricsFingerprintOf(lines),
                primaryLanguage = track.primaryLanguage,
                promptVersion = GRAMMAR_PACK_PROMPT_VERSION,
                model = "model-x",
                explanationLanguage = GRAMMAR_PACK_EXPLANATION_LANGUAGE,
                generatedAt = NOW,
                batchIndex = 1,
                batchTotal = 1,
            ),
            lines = emptyList(),
        )
    }

    private suspend fun expectationFor(lines: List<LyricLineEntity>): GrammarPackExpectation {
        val track = track()
        return GrammarPackExpectation(
            trackExternalUuid = track.externalUuid,
            versionUuid = TRACK_UUID,
            trackFingerprint = track.sourceFingerprint,
            lyricsFingerprint = lyricsFingerprintOf(lines),
            primaryLanguage = track.primaryLanguage,
            targetIsActive = true,
            matchingVersionUuids = setOf(TRACK_UUID),
        )
    }

    /** The one persisted track, read by its external identity. */
    private suspend fun track(): TrackEntity = requireNotNull(trackDao.findByExternalUuid(TRACK_UUID))

    private fun lyricLine(order: Int, text: String, language: String?) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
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
        const val NOW = 1_700_000_000_000L
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
    }
}
