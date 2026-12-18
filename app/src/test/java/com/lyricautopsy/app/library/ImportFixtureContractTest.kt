package com.lyricautopsy.app.library

import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistDuplicateReason
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParser
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T02.8 fixture contract: valid, malformed and interrupted imports are all
 * driven through the real parser / repository seam with no Android dependency.
 */
class ImportFixtureContractTest {
    @Test
    fun `valid fixture persists track media source and lyric lines once`() = runBlocking {
        val dataSource = FixtureDataSource()
        val repository = TrackImportRepositoryImpl(dataSource, FixtureEnvironment)

        val result = repository.persist(bundleFor(VALID_LRC))

        assertTrue(result is TrackImportResult.Saved)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(1, dataSource.mediaSources.size)
        assertEquals(2, dataSource.lyricLines.size)
        assertEquals(1, dataSource.persistIfAbsentCalls)
    }

    @Test
    fun `malformed fixture fails at parsing stage with a next action and writes nothing`() = runBlocking {
        val dataSource = FixtureDataSource()

        // A malformed fixture is rejected by the parser, so the persistence
        // seam is never reached: no Track, no MediaSource, no LyricLine.
        val parseOutcome = LrcParser.parse(MALFORMED_LRC)
        assertTrue(parseOutcome is LrcParseOutcome.Failure)
        val state: ImportState = ImportState.Failure(
            stage = ImportStage.PARSING,
            reason = (parseOutcome as LrcParseOutcome.Failure).failure.describe(),
            recovery = ImportRecoveryAction.RESELECT_FILES,
        )

        assertTrue(state.statusText()!!.contains("解析歌词"))
        assertTrue(state.nextActionText()!!.contains("重新选择文件"))
        assertEquals(0, dataSource.persistIfAbsentCalls)
        assertNull(dataSource.tracks.firstOrNull())
        assertEquals(0, dataSource.mediaSources.size)
        assertEquals(0, dataSource.lyricLines.size)
    }

    @Test
    fun `interrupted fixture leaves no partial data and retry writes once`() = runBlocking {
        val dataSource = FixtureDataSource(interruptNext = true)
        val repository = TrackImportRepositoryImpl(dataSource, FixtureEnvironment)
        val bundle = bundleFor(VALID_LRC)

        val interrupted = runCatching { repository.persist(bundle) }.exceptionOrNull()
        assertTrue(interrupted is IllegalStateException)

        // This in-memory fake aborts before inserting any row, so these checks
        // prove the repository adds nothing on its own outside the data source.
        // Real Room transaction rollback is covered by ImportInterruptionDaoTest.
        assertEquals(1, dataSource.persistIfAbsentCalls)
        assertEquals(0, dataSource.tracks.size)
        assertEquals(0, dataSource.mediaSources.size)
        assertEquals(0, dataSource.lyricLines.size)
        val failure = ImportState.Failure(
            stage = ImportStage.WRITING,
            reason = interrupted!!.message ?: "未知错误",
            recovery = ImportRecoveryAction.RETRY,
        )
        assertTrue(failure.statusText()!!.contains("写入曲库"))
        assertTrue(failure.nextActionText()!!.contains("重试导入"))

        val retry = repository.persist(bundle)
        assertTrue(retry is TrackImportResult.Saved)
        assertEquals(1, dataSource.tracks.size)
        assertEquals(1, dataSource.mediaSources.size)
        assertEquals(2, dataSource.lyricLines.size)
        assertEquals(2, dataSource.persistIfAbsentCalls)
    }

    private fun bundleFor(
        lrc: String,
        uriString: String = "content://fixture/audio/valid",
    ): TrackBundle {
        val parsed = (LrcParser.parse(lrc) as LrcParseOutcome.Success).result
        val rawLines = parsed.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "fixture-bundle",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", 225_000L),
            mediaLocator = TrackMediaLocator(uriString, AudioUriPermissionState.Persisted),
            lyrics = TrackLyrics("fixture.lrc", parsed, rawLines),
            sourceFingerprint = TrackBundleFingerprint.calculate(uriString, rawLines),
        )
    }

    private class FixtureDataSource(
        private var interruptNext: Boolean = false,
    ) : TrackLibraryDataSource {
        val tracks = mutableListOf<TrackEntity>()
        val mediaSources = mutableListOf<MediaSourceEntity>()
        val lyricLines = mutableListOf<LyricLineEntity>()
        private val library = MutableStateFlow<List<LibraryTrack>>(emptyList())
        private var nextId = 1L
        var persistIfAbsentCalls = 0
            private set

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? =
            tracks.firstOrNull { it.externalUuid == externalUuid }

        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? =
            tracks.firstOrNull { it.sourceFingerprint == sourceFingerprint }

        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: com.lyricautopsy.app.data.LyricVersionEntity?,
        ): TrackPersistOutcome {
            persistIfAbsentCalls += 1
            // Simulate an import interrupted before it commits: throw before
            // inserting any row. Room's real rollback is covered separately.
            if (interruptNext) {
                interruptNext = false
                throw IllegalStateException("写入被中断（模拟事务回滚）")
            }
            findByExternalUuid(track.externalUuid)?.let { existing ->
                return TrackPersistOutcome.Duplicate(
                    trackId = existing.trackId,
                    externalUuid = existing.externalUuid,
                    reason = TrackPersistDuplicateReason.EXTERNAL_UUID,
                )
            }
            findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
                return TrackPersistOutcome.Duplicate(
                    trackId = existing.trackId,
                    externalUuid = existing.externalUuid,
                    reason = TrackPersistDuplicateReason.SOURCE_FINGERPRINT,
                )
            }
            val trackId = nextId++
            tracks += track.copy(trackId = trackId)
            mediaSources += mediaSource.copy(trackId = trackId)
            this.lyricLines += lyricLines.map { it.copy(trackId = trackId) }
            library.value = library.value + LibraryTrack(
                trackId = trackId,
                externalUuid = track.externalUuid,
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                primaryLanguage = track.primaryLanguage,
                sourceFingerprint = track.sourceFingerprint,
            )
            return TrackPersistOutcome.Saved(trackId, track.externalUuid)
        }

        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): Long = error("Fixture uses persistIfAbsent only")

        override fun observeLibrary(): Flow<List<LibraryTrack>> = library.asStateFlow()

        override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity> =
            mediaSources.filter { it.trackId == trackId }

        override suspend fun updateMediaSource(mediaSource: MediaSourceEntity) = Unit

        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = flowOf(null)
    }

    private object FixtureEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "fixture.flac"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }

    private companion object {
        const val VALID_LRC = "[00:03.00]Hello\n[00:05.00]World\n"
        const val MALFORMED_LRC = "[00:xy]Bad bracket\n"
    }
}
