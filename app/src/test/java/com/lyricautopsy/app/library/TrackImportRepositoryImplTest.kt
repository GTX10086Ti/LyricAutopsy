package com.lyricautopsy.app.library

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.LyricVersionSourceEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.io.ByteArrayInputStream
import java.io.InputStream

class TrackImportRepositoryImplTest {
    @Test
    fun `legacy untitled library song resolves DISPLAY_NAME without storing it`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val locator = "content://provider/audio/8129"
        val track = LibraryTrack(
            trackId = 1L,
            externalUuid = "legacy",
            title = null,
            artist = null,
            durationMs = 90_000L,
            primaryLanguage = "en",
            sourceFingerprint = "fingerprint",
            audioLocator = locator,
        )
        dataSource.emitLibrary(listOf(track))
        val environment = FakeAudioImportEnvironment(displayNames = mapOf(locator to "Harbor Lights.flac"))

        val resolved = TrackImportRepositoryImpl(dataSource, environment).library.first().single()

        assertEquals("Harbor Lights", resolved.title)
        assertNull(track.title)
        assertEquals(listOf(locator), environment.displayNameQueries)
    }

    @Test
    fun `library does not query display name when saved title already exists`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        dataSource.emitLibrary(
            listOf(
                LibraryTrack(
                    trackId = 1L,
                    externalUuid = "known",
                    title = "Known song",
                    artist = null,
                    durationMs = 90_000L,
                    primaryLanguage = "en",
                    sourceFingerprint = "fingerprint",
                    audioLocator = "content://provider/audio/8129",
                ),
            ),
        )
        val environment = FakeAudioImportEnvironment()

        val resolved = TrackImportRepositoryImpl(dataSource, environment).library.first().single()

        assertEquals("Known song", resolved.title)
        assertEquals("Known song", resolved.title)
        assertTrue(environment.displayNameQueries.isEmpty())
    }

    @Test
    fun `persist writes track media source and both identities`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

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
    fun `persist stores actual streamed recording size and digest`() = runBlocking {
        val bytes = "same recording from a provider".toByteArray()
        val env = FakeAudioImportEnvironment(audioBytes = bytes)
        val source = FakeTrackLibraryDataSource()

        TrackImportRepositoryImpl(source, env).persist(bundle())

        assertEquals(bytes.size.toLong(), source.mediaSources.single().byteSize)
        assertEquals(
            "b61b44e5d93d477ca5d6cfb772841f87302dd8093c3b4905a336372e12afa3ce",
            source.mediaSources.single().audioSha256,
        )
    }

    @Test
    fun `duplicate by fingerprint reuses existing track`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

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
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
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
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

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
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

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
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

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

    @Test
    fun `fingerprint includes media locator and raw lyrics`() {
        val base = TrackBundleFingerprint.calculate(sampleUri, listOf("[00:03.00]Hello"))

        assertNotEquals(
            base,
            TrackBundleFingerprint.calculate("content://provider/audio/18", listOf("[00:03.00]Hello")),
        )
        assertNotEquals(
            base,
            TrackBundleFingerprint.calculate(sampleUri, listOf("[00:04.00]Hello")),
        )
    }

    @Test
    fun `refresh marks a lost persisted permission as stale and visible`() = runBlocking {
        val environment = FakeAudioImportEnvironment(mutableSetOf(sampleUri))
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, environment)
        val saved = repository.persist(bundle()) as TrackImportResult.Saved

        assertEquals(MediaHealthState.HEALTHY, repository.refreshMediaHealth(saved.trackId)?.healthState)
        environment.persistedUris.remove(sampleUri)

        val stale = repository.refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.STALE_PERMISSION, stale?.healthState)
        assertEquals(
            MediaHealthState.STALE_PERMISSION.storageKey,
            dataSource.mediaSources.single().healthState,
        )
        assertEquals(
            MediaHealthState.STALE_PERMISSION.storageKey,
            dataSource.observeLibrary().first().single().mediaHealthState,
        )
    }

    @Test
    fun `refresh keeps readable temporary audio playable and marks expired temporary access stale`() =
        runBlocking {
            val tempUri = "content://provider/audio/temporary"
            val environment = FakeAudioImportEnvironment(readable = true)
            val dataSource = FakeTrackLibraryDataSource()
            val repository = TrackImportRepositoryImpl(dataSource, environment)
            val saved = repository.persist(
                bundle(uriString = tempUri, permissionState = AudioUriPermissionState.NotPersistable),
            ) as TrackImportResult.Saved

            val readable = repository.refreshMediaHealth(saved.trackId)
            assertEquals(MediaHealthState.NOT_PERSISTABLE, readable?.healthState)
            assertEquals("NOT_PERSISTABLE", dataSource.mediaSources.single().healthState)
            assertEquals("NOT_PERSISTABLE", dataSource.mediaSources.single().permissionState)

            environment.readable = false
            val expired = repository.refreshMediaHealth(saved.trackId)
            assertEquals(MediaHealthState.STALE_PERMISSION, expired?.healthState)
            assertTrue(expired?.detail.orEmpty().contains("重新关联音频"))
            assertEquals(
                MediaHealthState.STALE_PERMISSION.storageKey,
                dataSource.mediaSources.single().healthState,
            )
        }

    @Test
    fun `refresh verifies an app private restore without a document grant`() = runBlocking {
        val privateLocator = "file:///data/user/0/com.lyricautopsy.app/files/migration-import-audio/a.mp3"
        val environment = FakeAudioImportEnvironment()
        environment.appPrivateUris += privateLocator
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, environment)
        val saved = repository.persist(bundle()) as TrackImportResult.Saved
        dataSource.setMediaSource(
            dataSource.mediaSources.single().copy(
                locator = privateLocator,
                permissionState = "persisted",
                healthState = MediaHealthState.HEALTHY.storageKey,
            ),
        )

        val healthy = repository.refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.HEALTHY, healthy?.healthState)
        assertEquals(0, environment.grantChecks)

        environment.readable = false
        val missing = repository.refreshMediaHealth(saved.trackId)
        assertEquals(MediaHealthState.STALE_PERMISSION, missing?.healthState)
        assertTrue(missing?.detail.orEmpty().contains("重新关联音频"))
        assertEquals(0, environment.grantChecks)
    }

    @Test
    fun `refresh discards a late probe result after a newer media binding`() = runBlocking {
        val staleUri = "content://provider/audio/stale"
        val newUri = "content://provider/audio/newer"
        val environment = FakeAudioImportEnvironment(mutableSetOf(staleUri))
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, environment)
        val saved = repository.persist(bundle(uriString = staleUri)) as TrackImportResult.Saved
        environment.onGrantCheck = {
            // A relink commits while the old probe is still running.
            dataSource.setMediaSource(
                dataSource.mediaSources.single().copy(
                    locator = newUri,
                    recordingRevision = 1,
                    healthState = MediaHealthState.HEALTHY.storageKey,
                    permissionState = "PERSISTED",
                ),
            )
            environment.persistedUris.remove(staleUri)
        }

        val result = repository.refreshMediaHealth(saved.trackId)

        assertNull(result)
        val source = dataSource.mediaSources.single()
        assertEquals(newUri, source.locator)
        assertEquals(1, source.recordingRevision)
        assertEquals(MediaHealthState.HEALTHY.storageKey, source.healthState)
        assertEquals(0, dataSource.mediaSourceUpdates)
    }

    @Test
    fun `relink accepts readable temporary audio and bumps the recording revision`() = runBlocking {
        val stableUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val saved = repository.persist(bundle(), externalUuid = stableUuid) as TrackImportResult.Saved
        val trackBefore = dataSource.tracks.single()
        val linesBefore = dataSource.lyricLines.toList()
        val tempUri = "content://provider/audio/temporary-relink"

        val outcome = repository.relinkMedia(
            trackId = saved.trackId,
            draft = AudioImportDraft(
                uriString = tempUri,
                fileName = "loose.flac",
                permissionState = AudioUriPermissionState.NotPersistable,
            ),
        )

        assertTrue(outcome is TrackRelinkResult.Success)
        assertEquals(
            MediaHealthState.NOT_PERSISTABLE,
            (outcome as TrackRelinkResult.Success).healthState,
        )
        assertEquals(stableUuid, dataSource.tracks.single().externalUuid)
        assertEquals(trackBefore.sourceFingerprint, dataSource.tracks.single().sourceFingerprint)
        assertEquals(linesBefore, dataSource.lyricLines)
        val source = dataSource.mediaSources.single()
        assertEquals(tempUri, source.locator)
        assertEquals("NOT_PERSISTABLE", source.permissionState)
        assertEquals(MediaHealthState.NOT_PERSISTABLE.storageKey, source.healthState)
        assertEquals(1, source.recordingRevision)
    }

    @Test
    fun `relink rejects error permission without replacing media source`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val saved = repository.persist(bundle()) as TrackImportResult.Saved
        val sourceBefore = dataSource.mediaSources.single()

        val outcome = repository.relinkMedia(
            trackId = saved.trackId,
            draft = AudioImportDraft(
                uriString = "content://provider/audio/error",
                fileName = "unusable.flac",
                permissionState = AudioUriPermissionState.Error("系统拒绝保存读取权限"),
            ),
        )

        assertTrue(outcome is TrackRelinkResult.Rejected)
        val rejected = outcome as TrackRelinkResult.Rejected
        assertEquals(saved.trackId, rejected.trackId)
        assertEquals(MediaHealthState.ERROR, rejected.healthState)
        assertEquals("系统拒绝保存读取权限", rejected.reason)
        assertEquals(sourceBefore, dataSource.mediaSources.single())
        assertEquals(sampleUri, dataSource.mediaSources.single().locator)
        assertEquals(MediaHealthState.HEALTHY.storageKey, dataSource.mediaSources.single().healthState)
        assertEquals(0, dataSource.mediaSourceUpdates)
    }

    @Test
    fun `relink replaces only media source and keeps identity and lyric lines`() = runBlocking {
        val stableUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val saved = repository.persist(bundle(), externalUuid = stableUuid) as TrackImportResult.Saved
        val trackBefore = dataSource.tracks.single()
        val linesBefore = dataSource.lyricLines.toList()
        val newUri = "content://provider/audio/relinked"

        val outcome = repository.relinkMedia(
            trackId = saved.trackId,
            draft = AudioImportDraft(newUri, "relinked.flac", AudioUriPermissionState.Persisted),
        )

        assertTrue(outcome is TrackRelinkResult.Success)
        assertEquals(MediaHealthState.HEALTHY, (outcome as TrackRelinkResult.Success).healthState)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(stableUuid, dataSource.tracks.single().externalUuid)
        assertEquals(trackBefore.sourceFingerprint, dataSource.tracks.single().sourceFingerprint)
        assertEquals(trackBefore.title, dataSource.tracks.single().title)
        assertEquals(linesBefore, dataSource.lyricLines)
        assertEquals(1, dataSource.mediaSources.size)
        assertEquals(newUri, dataSource.mediaSources.single().locator)
        assertEquals("PERSISTED", dataSource.mediaSources.single().permissionState)
        assertEquals(MediaHealthState.HEALTHY.storageKey, dataSource.mediaSources.single().healthState)
        assertEquals(1, dataSource.mediaSourceUpdates)
    }

    @Test
    fun `persist writes confirmed language mixed flag and per line languages`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

        repository.persist(
            bundle = bundle(),
            primaryLanguage = "ja",
            isMixedLanguage = true,
            lineLanguages = listOf("en", "ja"),
        )

        val track = dataSource.tracks.single()
        assertEquals("ja", track.primaryLanguage)
        assertTrue(track.isMixedLanguage)
        assertEquals(listOf("en", "ja"), dataSource.lyricLines.map { it.language })
        // The line languages are not copied from the track's primary language.
        assertNotEquals(track.primaryLanguage, dataSource.lyricLines[0].language)
    }

    @Test
    fun `persist without language keeps unknown primary and non mixed state`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())

        repository.persist(bundle())

        val track = dataSource.tracks.single()
        assertNull(track.primaryLanguage)
        assertEquals(false, track.isMixedLanguage)
        // Parsed line language is preserved when no confirmed list is supplied.
        assertTrue(dataSource.lyricLines.all { it.language == null })
    }

    @Test
    fun `persistReviewed stores exact source digest fresh version and reviewed lines`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val source = "\uFEFF[ti:Title]\r\n  [00:01.00] Hello  \r\n[00:03.00]こんにちは\r\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Midnight Static.flac",
            lyricsFileName = "  Midnight Static.lrc  ",
        ).withLanguageConfirmation(primaryLanguage = "ja", isMixedLanguage = true)
        val baseBundle = bundle().let { bundle ->
            bundle.copy(lyrics = bundle.lyrics.copy(fileName = "  Midnight Static.lrc  "))
        }

        val result = repository.persistReviewed(baseBundle, reviewed)

        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        val track = dataSource.tracks.single()
        assertEquals(saved.trackId, track.trackId)
        assertEquals("ja", track.primaryLanguage)
        assertTrue(track.isMixedLanguage)
        assertEquals(baseBundle.sourceFingerprint, track.sourceFingerprint)
        assertEquals(64, track.sourceFingerprint.length)

        val version = dataSource.versions.single()
        assertEquals("NONE", version.splitRule)
        assertNull(version.separator)
        assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
        assertNotEquals(track.externalUuid, version.versionUuid)
        assertNotEquals(track.sourceFingerprint, version.contentFingerprint)
        assertEquals("ja", version.primaryLanguage)
        assertTrue(version.isMixedLanguage)
        assertEquals("Midnight Static.lrc", version.displayName)
        assertEquals("  Midnight Static.lrc  ", version.fileName)
        assertEquals(track.createdAt, version.createdAt)
        assertNotEquals("原有歌词", version.displayName)
        assertNotEquals("LEGACY", version.splitRule)

        val storedSource = dataSource.sources.single()
        assertEquals(version.versionUuid, storedSource.versionUuid)
        assertEquals(source, storedSource.sourceText)

        val lines = dataSource.lyricLines
        assertEquals(listOf("Hello", "こんにちは"), lines.map { it.normalizedText })
        assertEquals(listOf(version.versionUuid, version.versionUuid), lines.map { it.versionUuid })
        assertEquals(listOf(2, 3), lines.map { it.rawLineNumber })
        assertEquals("  [00:01.00] Hello  ", lines[0].rawText)
        assertEquals("[00:03.00]こんにちは", lines[1].rawText)
        assertEquals(listOf("en", "ja"), lines.map { it.language })
        assertEquals(listOf("en|Hello|1", "ja|こんにちは|1"), lines.map { it.lineKey })
        assertTrue(lines.all { it.translationText == null && it.translationRow == null })
        assertTrue(lines.all { it.inlineRangesJson == null })
    }

    @Test
    fun `persistReviewed falls back to localized display name and keeps duplicate writes out`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val source = "[00:01.00]Hello\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Midnight Static.flac",
            lyricsFileName = null,
        ).withLanguageConfirmation("en", false)
        val baseBundle = bundle().let { bundle ->
            bundle.copy(lyrics = bundle.lyrics.copy(fileName = "   "))
        }

        val first = repository.persistReviewed(baseBundle, reviewed)
        val duplicate = repository.persistReviewed(baseBundle, reviewed)

        assertTrue(first is TrackImportResult.Saved)
        assertTrue(duplicate is TrackImportResult.Duplicate)
        assertEquals(DuplicateReason.SOURCE_FINGERPRINT, (duplicate as TrackImportResult.Duplicate).reason)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(1, dataSource.versions.size)
        assertEquals(1, dataSource.sources.size)
        val version = dataSource.versions.single()
        assertEquals("未命名歌词", version.displayName)
        assertNull(version.fileName)
        assertEquals(1, dataSource.lyricLines.count { it.versionUuid == version.versionUuid })
    }

    @Test
    fun `independent save without a fingerprint collision retains original fingerprint`() = runBlocking {
        val dataSource = FakeTrackLibraryDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment())
        val source = "[00:01.00]Hello\n"
        val reviewed = ReviewedLyricsBuilder.build(source, "song.flac", "song.lrc")
            .withLanguageConfirmation("en", false)
        val uuid = "90ab482f-7dd0-4d17-a1a2-f874cfbaf4b5"
        val request = ReviewedImportRequest(
            token = "request-token", externalUuid = uuid,
            sourceFingerprint = bundle().sourceFingerprint,
            expectedCandidates = emptyList(), candidates = emptyList(), evidenceUncertain = true,
        )

        val result = repository.decideReviewed(
            bundle(), reviewed, request, ReviewedImportChoice.SAVE_INDEPENDENT,
        )

        assertTrue(result is ReviewedImportOutcome.Saved)
        assertEquals(uuid, dataSource.tracks.single().externalUuid)
        assertEquals(bundle().sourceFingerprint, dataSource.tracks.single().sourceFingerprint)
    }

    @Test
    fun `unknown media size still streams and identifies matching recording from another provider`() = runBlocking {
        val bytes = byteArrayOf(1, 3, 5, 7, 9)
        val existingLocator = "content://provider-a/audio/old"
        val selectedLocator = "content://provider-b/audio/new"
        val dataSource = FakeTrackLibraryDataSource().apply {
            emitLibrary(listOf(LibraryTrack(
                trackId = 42L, externalUuid = "song-42", title = "Cross provider",
                artist = null, durationMs = 225_000L, primaryLanguage = "en",
                sourceFingerprint = "old-fingerprint", audioLocator = existingLocator,
                activeVersionUuid = "active-42",
            )))
            candidateSnapshots = listOf(com.lyricautopsy.app.data.ImportCandidateSnapshot(
                trackId = 42L, externalUuid = "song-42", sourceFingerprint = "old-fingerprint",
                mediaSourceId = 2L, locator = existingLocator, byteSize = null,
                audioSha256 = null, recordingRevision = 0, activeVersionUuid = "active-42",
            ))
        }
        val audio = FakeAudioImportEnvironment(audioBytesByUri = mapOf(existingLocator to bytes, selectedLocator to bytes))
        val versions = object : LyricVersionManagementSource {
            override fun observeVersions(trackId: Long) = kotlinx.coroutines.flow.flowOf(emptyList<LyricVersionSummary>())
            override suspend fun renameVersion(trackId: Long, versionUuid: String, newName: String) =
                LyricVersionRenameOutcome.Rejected("unused")
            override suspend fun verifiedVersionMatch(trackId: Long, reviewed: com.lyricautopsy.app.lyricimport.ReviewedLyrics) =
                LyricVersionAddOutcome.ReuseOffered("inactive-exact-version", "Old lyrics")
        }
        val repository = TrackImportRepositoryImpl(dataSource, audio, lyricVersions = versions)
        val reviewed = ReviewedLyricsBuilder.build("[00:01.00]Hello\n", "track.flac", "track.lrc")
            .withLanguageConfirmation("en", false)

        val result = repository.decideReviewed(bundle(uriString = selectedLocator), reviewed)

        assertTrue(result is ReviewedImportOutcome.NeedsDecision)
        val decision = result as ReviewedImportOutcome.NeedsDecision
        assertEquals(listOf(42L), decision.request.candidates.map { it.trackId })
        assertTrue(decision.request.candidates.single().exactLyrics)
        assertFalse(decision.request.evidenceUncertain)
        assertEquals(bytes.size.toLong(), decision.request.selectedAudio?.byteSize)
    }

    @Test
    fun `cached bytes changed at same URI requires a fresh decision`() = runBlocking {
        val locator = "content://provider/audio/same"
        val old = byteArrayOf(1, 2, 3)
        val current = byteArrayOf(8, 9, 10)
        val oldHash = digestAudio { ByteArrayInputStream(old) }.sha256
        val dataSource = FakeTrackLibraryDataSource().apply {
            emitLibrary(listOf(LibraryTrack(
                trackId = 7L, externalUuid = "same-song", title = "Mutable source",
                artist = null, durationMs = 225_000L, primaryLanguage = "en",
                sourceFingerprint = "unchanged-fp", audioLocator = locator,
            )))
            candidateSnapshots = listOf(com.lyricautopsy.app.data.ImportCandidateSnapshot(
                7L, "same-song", bundle(uriString = locator).sourceFingerprint, 1L, locator,
                old.size.toLong(), oldHash, 0, "active-7",
            ))
        }
        val repository = TrackImportRepositoryImpl(
            dataSource,
            FakeAudioImportEnvironment(audioBytesByUri = mapOf(locator to current)),
        )
        val reviewed = ReviewedLyricsBuilder.build("[00:01.00]Hello\n", "track.flac", "track.lrc")
            .withLanguageConfirmation("en", false)

        val result = repository.decideReviewed(bundle(uriString = locator), reviewed)

        assertTrue(result is ReviewedImportOutcome.NeedsDecision)
        assertTrue((result as ReviewedImportOutcome.NeedsDecision).request.evidenceUncertain)
    }

    @Test
    fun `snapshot race reruns comparison and returns decision instead of inserting`() = runBlocking {
        val bytes = byteArrayOf(4, 4, 4, 1)
        val selectedLocator = "content://selected/audio"
        val existingLocator = "content://racer/audio"
        val dataSource = FakeTrackLibraryDataSource()
        dataSource.beforeGuardedPersist = {
            dataSource.emitLibrary(listOf(LibraryTrack(
                trackId = 88L, externalUuid = "racing-song", title = "Raced Song", artist = null,
                durationMs = 225_000L, primaryLanguage = "en", sourceFingerprint = "other-fingerprint",
                audioLocator = existingLocator, activeVersionUuid = "active-race",
            )))
            dataSource.candidateSnapshots = listOf(com.lyricautopsy.app.data.ImportCandidateSnapshot(
                88L, "racing-song", "other-fingerprint", 4L, existingLocator,
                bytes.size.toLong(), digestAudio { ByteArrayInputStream(bytes) }.sha256, 0, "active-race",
            ))
        }
        val repository = TrackImportRepositoryImpl(dataSource, FakeAudioImportEnvironment(audioBytesByUri = mapOf(
            selectedLocator to bytes, existingLocator to bytes,
        )))
        val reviewed = ReviewedLyricsBuilder.build("[00:01.00]Hello\n", "track.flac", "track.lrc")
            .withLanguageConfirmation("en", false)

        val result = repository.decideReviewed(bundle(uriString = selectedLocator), reviewed)

        assertTrue(result is ReviewedImportOutcome.NeedsDecision)
        assertEquals(0, dataSource.writes)
        assertTrue(dataSource.tracks.isEmpty())
        assertEquals(listOf(88L), (result as ReviewedImportOutcome.NeedsDecision).request.candidates.map { it.trackId })
    }

    @Test
    fun `verified distinct bytes on same source fingerprint save independently`() = runBlocking {
        val locator = "content://provider/audio/same-live"
        val old = byteArrayOf(1, 1, 2)
        val live = byteArrayOf(9, 9, 2)
        val fingerprint = bundle(uriString = locator).sourceFingerprint
        val dataSource = FakeTrackLibraryDataSource().apply {
            emitLibrary(listOf(LibraryTrack(
                12L, "live-song", "Live Song", null, 225_000L, "en", false,
                fingerprint, audioLocator = locator,
            )))
            candidateSnapshots = listOf(com.lyricautopsy.app.data.ImportCandidateSnapshot(
                12L, "live-song", fingerprint, 12L, locator, old.size.toLong(),
                digestAudio { ByteArrayInputStream(old) }.sha256, 0, "active-live",
            ))
        }
        val repository = TrackImportRepositoryImpl(
            dataSource, FakeAudioImportEnvironment(audioBytesByUri = mapOf(locator to live)),
        )
        val reviewed = ReviewedLyricsBuilder.build("[00:01.00]Hello\n", "track.flac", "track.lrc")
            .withLanguageConfirmation("en", false)
        val first = repository.decideReviewed(bundle(uriString = locator), reviewed)
        assertTrue(first is ReviewedImportOutcome.NeedsDecision)
        val saved = repository.decideReviewed(
            bundle(uriString = locator), reviewed,
            (first as ReviewedImportOutcome.NeedsDecision).request,
            ReviewedImportChoice.SAVE_INDEPENDENT,
        )
        assertTrue(saved is ReviewedImportOutcome.Saved)
        assertEquals(1, dataSource.tracks.size)
        assertNotEquals(fingerprint, dataSource.tracks.single().sourceFingerprint)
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
        val versions = mutableListOf<LyricVersionEntity>()
        val sources = mutableListOf<LyricVersionSourceEntity>()
        var candidateSnapshots = emptyList<com.lyricautopsy.app.data.ImportCandidateSnapshot>()
        var beforeGuardedPersist: (suspend () -> Unit)? = null
        private val library = MutableStateFlow<List<LibraryTrack>>(emptyList())
        private val mediaSourceFlow = MutableStateFlow<MediaSourceEntity?>(null)
        private val persistMutex = Mutex()
        private var nextId = 100L
        var persistIfAbsentCalls = 0
            private set
        var writes = 0
            private set
        var mediaSourceUpdates = 0
            private set

        fun emitLibrary(tracks: List<LibraryTrack>) {
            library.value = tracks
        }

        fun setMediaSource(source: MediaSourceEntity) {
            val index = mediaSources.indexOfFirst { it.mediaSourceId == source.mediaSourceId }
            if (index >= 0) mediaSources[index] = source else mediaSources += source
            mediaSourceFlow.value = source
            library.value = library.value.map { item ->
                if (item.trackId == source.trackId) {
                    item.copy(
                        mediaHealthState = source.healthState,
                        audioLocator = source.locator,
                    )
                } else {
                    item
                }
            }
        }

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? =
            tracks.firstOrNull { it.externalUuid == externalUuid }

        override suspend fun importCandidateSnapshots() = candidateSnapshots

        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? =
            tracks.firstOrNull { it.sourceFingerprint == sourceFingerprint }

        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: LyricVersionEntity?,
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

        override suspend fun persistIfAbsentWithSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: LyricVersionEntity,
            sourceText: String,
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
            val trackId = insertTrackWithMediaSource(track, mediaSource, emptyList())
            writes += 1
            versions += version.copy(trackId = trackId)
            sources += LyricVersionSourceEntity(version.versionUuid, sourceText)
            this@FakeTrackLibraryDataSource.lyricLines += lyricLines.map {
                it.copy(trackId = trackId, versionUuid = version.versionUuid)
            }
            TrackPersistOutcome.Saved(trackId = trackId, externalUuid = track.externalUuid)
        }

        override suspend fun persistIfAbsentWithSourceGuarded(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: LyricVersionEntity,
            sourceText: String,
            expectedCandidates: List<com.lyricautopsy.app.data.ImportCandidateSnapshot>,
        ): TrackPersistOutcome {
            beforeGuardedPersist?.let { hook -> beforeGuardedPersist = null; hook() }
            if (candidateSnapshots != expectedCandidates) {
                throw com.lyricautopsy.app.data.ImportCandidateSnapshotChangedException()
            }
            return persistIfAbsentWithSource(track, mediaSource, lyricLines, version, sourceText)
        }

        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): Long {
            val trackId = nextId++
            val savedTrack = track.copy(trackId = trackId)
            tracks += savedTrack
            val savedMediaSource = mediaSource.copy(trackId = trackId)
            mediaSources += savedMediaSource
            mediaSourceFlow.value = savedMediaSource
            library.value = library.value + LibraryTrack(
                trackId = trackId,
                externalUuid = savedTrack.externalUuid,
                title = savedTrack.title,
                artist = savedTrack.artist,
                durationMs = savedTrack.durationMs,
                primaryLanguage = savedTrack.primaryLanguage,
                sourceFingerprint = savedTrack.sourceFingerprint,
                mediaHealthState = savedMediaSource.healthState,
            )
            return trackId
        }

        override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity> =
            mediaSources.filter { it.trackId == trackId }

        override suspend fun updateMediaSource(mediaSource: MediaSourceEntity) {
            mediaSourceUpdates += 1
            val index = mediaSources.indexOfFirst { it.mediaSourceId == mediaSource.mediaSourceId }
            if (index >= 0) mediaSources[index] = mediaSource
            mediaSourceFlow.value = mediaSource
            library.value = library.value.map { item ->
                if (item.trackId == mediaSource.trackId) {
                    item.copy(mediaHealthState = mediaSource.healthState)
                } else {
                    item
                }
            }
        }

        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
            mediaSourceFlow.map { source -> source?.takeIf { it.trackId == trackId } }

        override fun observeLibrary(): Flow<List<LibraryTrack>> = library.asStateFlow()
    }

    private class FakeAudioImportEnvironment(
        val persistedUris: MutableSet<String> = mutableSetOf(),
        private val displayNames: Map<String, String> = emptyMap(),
        var readable: Boolean = true,
        var playable: Boolean = true,
        val appPrivateUris: MutableSet<String> = mutableSetOf(),
        private val audioBytes: ByteArray? = null,
        private val audioBytesByUri: Map<String, ByteArray> = emptyMap(),
    ) : AudioImportEnvironment {
        val displayNameQueries = mutableListOf<String>()
        var grantChecks = 0
            private set
        var onGrantCheck: ((String) -> Unit)? = null

        override fun resolveDisplayName(uriString: String): String {
            displayNameQueries += uriString
            return displayNames[uriString] ?: uriString.substringAfterLast('/')
        }

        override fun persistReadPermission(uriString: String) {
            persistedUris += uriString
        }

        override fun hasPersistedReadPermission(uriString: String): Boolean {
            grantChecks += 1
            onGrantCheck?.invoke(uriString)
            return uriString in persistedUris
        }

        override fun canRead(uriString: String): Boolean = readable
        override fun containsAudioTrack(uriString: String): Boolean = playable
        override fun isAppPrivateFile(uriString: String): Boolean = uriString in appPrivateUris
        override fun openAudioStream(uriString: String): InputStream? =
            (audioBytesByUri[uriString] ?: audioBytes)?.let(::ByteArrayInputStream)
    }

    private companion object {
        const val sampleUri = "content://provider/audio/17"
    }
}
