package com.lyricautopsy.app.library

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class TrackImportRepositoryImplTest {
    @Test
    fun `persist writes track media source and both identities`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)

        val result = repository.persist(bundle(permissionState = AudioUriPermissionState.Persisted))

        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        assertNotEquals(0L, saved.trackId)
        assertEquals(saved.externalUuid, UUID.fromString(saved.externalUuid).toString())
        val track = dataSource.tracks.single()
        assertEquals(saved.trackId, track.trackId)
        assertEquals(saved.externalUuid, track.externalUuid)
        assertEquals("Midnight Static", track.title)
        assertEquals("Paper Satellites", track.artist)
        assertEquals(225_000L, track.durationMs)
        assertNull(track.primaryLanguage)
        assertEquals(64, track.sourceFingerprint.length)

        val source = dataSource.mediaSources.single()
        assertEquals(track.trackId, source.trackId)
        assertEquals("LOCAL_FILE", source.sourceKind)
        assertEquals(sampleUri, source.locator)
        assertEquals("HEALTHY", source.healthState)
        assertEquals("PERSISTED", source.permissionState)
        assertNull(source.permissionDetail)

        val lines = dataSource.lyricLines
        assertEquals(2, lines.size)
        assertEquals(listOf(1, 2), lines.map { it.lineOrder })
        assertEquals(listOf("[00:03.00]Hello", "[00:05.00]World"), lines.map { it.rawText })
        assertEquals(listOf("Hello", "World"), lines.map { it.normalizedText })
        assertEquals(3_000L, lines[0].rawStartTimeMs)
        assertEquals(5_000L, lines[0].endTimeMs)
        assertEquals(225_000L, lines[1].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[1].timingSource)
        assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
        assertEquals(1, dataSource.persistIfAbsentCalls)
    }

    @Test
    fun `duplicate by fingerprint reuses existing track`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)

        val first = repository.persist(bundle())
        val second = repository.persist(bundle())

        assertTrue(first is TrackImportResult.Saved)
        assertTrue(second is TrackImportResult.Duplicate)
        val duplicate = second as TrackImportResult.Duplicate
        assertEquals(DuplicateReason.SOURCE_FINGERPRINT, duplicate.reason)
        assertEquals((first as TrackImportResult.Saved).trackId, duplicate.trackId)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(1, dataSource.mediaSources.size)
        assertEquals(2, dataSource.lyricLines.size)
        assertEquals(1, dataSource.writes)
    }

    @Test
    fun `duplicate by external uuid beats a different fingerprint`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)
        val stableUuid = "11111111-2222-3333-4444-555555555555"

        val first = repository.persist(bundle(), externalUuid = stableUuid)
        val duplicate = repository.persist(
            bundle(uriString = "content://provider/audio/99", lines = listOf("[00:09.00]Other")),
            externalUuid = stableUuid,
        )

        assertTrue(first is TrackImportResult.Saved)
        assertTrue(duplicate is TrackImportResult.Duplicate)
        assertEquals(DuplicateReason.EXTERNAL_UUID, (duplicate as TrackImportResult.Duplicate).reason)
        assertEquals(stableUuid, duplicate.externalUuid)
        assertEquals(1, dataSource.tracks.size)
    }

    @Test
    fun `concurrent imports go through the atomic entry and write only once`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)

        val results = listOf(
            async { repository.persist(bundle()) },
            async { repository.persist(bundle()) },
        ).awaitAll()

        assertEquals(1, results.count { it is TrackImportResult.Saved })
        assertEquals(1, results.count { it is TrackImportResult.Duplicate })
        assertEquals(2, dataSource.persistIfAbsentCalls)
        assertEquals(1, dataSource.writes)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(1, dataSource.mediaSources.size)
    }

    @Test
    fun `same title with different fingerprint is a new track`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)

        repository.persist(bundle())
        val differentMedia = repository.persist(
            bundle(uriString = "content://provider/audio/18", lines = listOf("[00:03.00]Hello")),
        )

        assertTrue(differentMedia is TrackImportResult.Saved)
        assertEquals(2, dataSource.tracks.size)
        assertEquals(2, dataSource.mediaSources.size)
        assertNotEquals(dataSource.tracks[0].sourceFingerprint, dataSource.tracks[1].sourceFingerprint)
    }

    @Test
    fun `permission state becomes explicit health state`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource)

        repository.persist(bundle(permissionState = AudioUriPermissionState.NotPersistable))
        repository.persist(
            bundle(
                uriString = "content://provider/audio/19",
                permissionState = AudioUriPermissionState.Error("权限丢失"),
            ),
        )

        assertEquals("NOT_PERSISTABLE", dataSource.mediaSources[0].healthState)
        assertEquals("NOT_PERSISTABLE", dataSource.mediaSources[0].permissionState)
        assertEquals("ERROR", dataSource.mediaSources[1].healthState)
        assertEquals("ERROR", dataSource.mediaSources[1].permissionState)
        assertEquals("权限丢失", dataSource.mediaSources[1].permissionDetail)
    }

    private fun bundle(
        uriString: String = sampleUri,
        lines: List<String> = listOf("[00:03.00]Hello", "[00:05.00]World"),
        permissionState: AudioUriPermissionState = AudioUriPermissionState.Persisted,
    ): TrackBundle {
        val fingerprint = TrackBundleFingerprint.calculate(uriString, lines)
        return TrackBundle(
            draftId = "track-bundle-$fingerprint",
            metadata = AudioMetadata("Midnight Static", "Paper Satellites", 225_000L),
            mediaLocator = TrackMediaLocator(
                uriString = uriString,
                permissionState = permissionState,
            ),
            lyrics = TrackLyrics(
                fileName = "Midnight Static.lrc",
                parseResult = LrcParseResult(
                    lines = lines.mapIndexed { index, rawLine ->
                        ParsedLyricLine(
                            startTimeMs = 3_000L + index * 2_000L,
                            text = rawLine.substringAfter(']'),
                            rawLine = rawLine,
                            lineNumber = index + 1,
                        )
                    },
                ),
                rawLines = lines,
            ),
            sourceFingerprint = fingerprint,
        )
    }

    private class FakeTrackLibraryDataSource : TrackLibraryDataSource {
        val tracks = mutableListOf<TrackEntity>()
        val mediaSources = mutableListOf<MediaSourceEntity>()
        val lyricLines = mutableListOf<LyricLineEntity>()
        private val library = MutableStateFlow<List<LibraryTrack>>(emptyList())
        private val persistMutex = Mutex()
        private var nextId = 100L
        var persistIfAbsentCalls = 0
            private set
        var writes = 0
            private set

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? =
            tracks.firstOrNull { it.externalUuid == externalUuid }

        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? =
            tracks.firstOrNull { it.sourceFingerprint == sourceFingerprint }

        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): TrackPersistOutcome = persistMutex.withLock {
            persistIfAbsentCalls += 1
            findByExternalUuid(track.externalUuid)?.let { existing ->
                return@withLock TrackPersistOutcome.Duplicate(
                    trackId = existing.trackId,
                    externalUuid = existing.externalUuid,
                    reason = TrackPersistDuplicateReason.EXTERNAL_UUID,
                )
            }
            findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
                return@withLock TrackPersistOutcome.Duplicate(
                    trackId = existing.trackId,
                    externalUuid = existing.externalUuid,
                    reason = TrackPersistDuplicateReason.SOURCE_FINGERPRINT,
                )
            }
            val trackId = insertTrackWithMediaSource(track, mediaSource, lyricLines)
            writes += 1
            this@FakeTrackLibraryDataSource.lyricLines += lyricLines.map {
                it.copy(trackId = trackId)
            }
            TrackPersistOutcome.Saved(trackId = trackId, externalUuid = track.externalUuid)
        }

        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): Long {
            val trackId = nextId++
            val savedTrack = track.copy(trackId = trackId)
            tracks += savedTrack
            mediaSources += mediaSource.copy(trackId = trackId)
            library.value = library.value + LibraryTrack(
                trackId = trackId,
                externalUuid = savedTrack.externalUuid,
                title = savedTrack.title,
                artist = savedTrack.artist,
                durationMs = savedTrack.durationMs,
                primaryLanguage = savedTrack.primaryLanguage,
                sourceFingerprint = savedTrack.sourceFingerprint,
            )
            return trackId
        }

        override fun observeLibrary(): Flow<List<LibraryTrack>> = library.asStateFlow()
    }

    private companion object {
        const val sampleUri = "content://provider/audio/17"
    }
}
