package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch contract with fake extraction: one call per track, isolated failures and partial skips. */
class LibraryLexemeBackfillTest {
    @Test
    fun `every imported track is extracted once per pass`() = runBlocking {
        val tracks = FakeTrackLibrary(listOf(11L, 12L, 13L))
        val extraction = FakeExtraction()

        val result = DefaultLibraryLexemeBackfill(tracks, extraction).backfillAll()

        assertEquals(listOf(11L, 12L, 13L), extraction.calls)
        assertEquals(3, result.totalTracks)
        assertEquals(3, result.extractedTracks)
        assertEquals(0, result.skippedTracks)
        assertEquals(0, result.failedTrackCount)
    }

    /**
     * 真实幂等由 ReviewLexemeCountsDaoTest.backfillMakesEveryImportedTrackVisibleAndStaysIdempotent
     * 用真实 Room 验证；此 fake 只证明每次 pass 每首歌调用一次 extraction。
     */
    @Test
    fun `repeated backfill calls extraction once per track per pass`() = runBlocking {
        val tracks = FakeTrackLibrary(listOf(11L, 12L))
        val extraction = FakeExtraction()
        val backfill = DefaultLibraryLexemeBackfill(tracks, extraction)

        val first = backfill.backfillAll()
        val second = backfill.backfillAll()

        assertEquals(4, extraction.calls.size)
        assertEquals(2, first.extractedTracks)
        assertEquals(2, second.extractedTracks)
    }

    @Test
    fun `one failing track is isolated from the rest of the batch`() = runBlocking {
        val tracks = FakeTrackLibrary(listOf(11L, 12L, 13L))
        val extraction = FakeExtraction(failing = setOf(12L))

        val result = DefaultLibraryLexemeBackfill(tracks, extraction).backfillAll()

        assertEquals(listOf(11L, 12L, 13L), extraction.calls)
        assertEquals(2, result.extractedTracks)
        assertEquals(1, result.failedTrackCount)
        assertEquals(12L, result.failedTracks.single().trackId)
        assertTrue(result.failedTracks.single().reason.contains("12"))
    }

    @Test
    fun `missing language pack is reported as skipped not failed`() = runBlocking {
        val tracks = FakeTrackLibrary(listOf(11L, 12L))
        val extraction = FakeExtraction(skipped = setOf(12L))

        val result = DefaultLibraryLexemeBackfill(tracks, extraction).backfillAll()

        assertEquals(1, result.extractedTracks)
        assertEquals(1, result.skippedTracks)
        assertEquals(0, result.failedTrackCount)
    }

    @Test
    fun `partially skipped languages are aggregated from extracted tracks`() = runBlocking {
        val tracks = FakeTrackLibrary(listOf(11L, 12L))
        val extraction = FakeExtraction(
            partialSkipped = mapOf(
                11L to setOf(SupportedLanguage.ENGLISH),
                12L to setOf(SupportedLanguage.ENGLISH, SupportedLanguage.JAPANESE),
            ),
        )

        val result = DefaultLibraryLexemeBackfill(tracks, extraction).backfillAll()

        assertEquals(2, result.extractedTracks)
        assertEquals(0, result.skippedTracks)
        assertEquals(0, result.failedTrackCount)
        assertEquals(setOf("en", "ja"), result.skippedLanguages)
    }

    private class FakeTrackLibrary(
        ids: List<Long>,
    ) : TrackLibraryDataSource {
        private val library = MutableStateFlow(ids.map { id ->
            LibraryTrack(
                trackId = id,
                externalUuid = "uuid-$id",
                title = null,
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-$id",
            )
        })

        override fun observeLibrary(): Flow<List<LibraryTrack>> = library

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? = null

        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? = null

        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<com.lyricautopsy.app.data.LyricLineEntity>,
            version: com.lyricautopsy.app.data.LyricVersionEntity?,
        ): TrackPersistOutcome = error("not used by backfill")

        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<com.lyricautopsy.app.data.LyricLineEntity>,
        ): Long = error("not used by backfill")

        override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity> = emptyList()

        override suspend fun updateMediaSource(mediaSource: MediaSourceEntity) = Unit

        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = flowOf(null)
    }

    private class FakeExtraction(
        private val failing: Set<Long> = emptySet(),
        private val skipped: Set<Long> = emptySet(),
        private val partialSkipped: Map<Long, Set<SupportedLanguage>> = emptyMap(),
    ) : LexemeExtraction {
        val calls = mutableListOf<Long>()

        override suspend fun extractTrack(trackId: Long): LexemeExtractionResult {
            calls += trackId
            if (trackId in failing) throw IllegalStateException("bad track $trackId")
            if (trackId in skipped) {
                return LexemeExtractionResult.LanguagePackNotInstalled(SupportedLanguage.ENGLISH)
            }
            return LexemeExtractionResult.Extracted(
                lineCount = 1,
                lexemeCount = 1,
                occurrenceCount = 1,
                skippedLanguages = partialSkipped[trackId].orEmpty().toList(),
            )
        }
    }
}
