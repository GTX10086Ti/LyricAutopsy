package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteConstraintException
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackImportRepositoryConstraintTest {
    @Test
    fun uniqueConstraintRaceIsMappedToDuplicateInsteadOfThrownToUi() = runBlocking {
        val existing = TrackEntity(
            trackId = 7L,
            externalUuid = "existing-uuid",
            title = "Midnight Static",
            artist = "Paper Satellites",
            durationMs = 225_000L,
            primaryLanguage = null,
            sourceFingerprint = "fingerprint-one",
            createdAt = 1_700_000_000_000L,
        )
        val dataSource = ConstraintRacingDataSource(existing)
        val repository = TrackImportRepositoryImpl(dataSource, NoopAudioImportEnvironment)

        val result = repository.persist(bundle())

        assertTrue(result is TrackImportResult.Duplicate)
        val duplicate = result as TrackImportResult.Duplicate
        assertEquals(7L, duplicate.trackId)
        assertEquals("existing-uuid", duplicate.externalUuid)
        assertEquals(DuplicateReason.SOURCE_FINGERPRINT, duplicate.reason)
        assertEquals(1, dataSource.persistCalls)
    }

    private fun bundle() = TrackBundle(
        draftId = "draft-1",
        metadata = AudioMetadata("Midnight Static", "Paper Satellites", 225_000L),
        mediaLocator = TrackMediaLocator(
            uriString = "content://provider/audio/17",
            permissionState = AudioUriPermissionState.Persisted,
        ),
        lyrics = TrackLyrics("Midnight Static.lrc", LrcParseResult(emptyList())),
        sourceFingerprint = "fingerprint-one",
    )

    private class ConstraintRacingDataSource(
        private val existing: TrackEntity,
    ) : TrackLibraryDataSource {
        private val library = MutableStateFlow<List<LibraryTrack>>(emptyList())
        var persistCalls = 0
            private set

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? = null

        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? =
            existing.takeIf { it.sourceFingerprint == sourceFingerprint }

        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: com.lyricautopsy.app.data.LyricVersionEntity?,
        ): TrackPersistOutcome {
            persistCalls += 1
            throw SQLiteConstraintException("UNIQUE constraint failed: tracks.sourceFingerprint")
        }

        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): Long = error("Insert must go through persistIfAbsent")

        override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity> =
            emptyList()

        override suspend fun updateMediaSource(mediaSource: MediaSourceEntity) = Unit

        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
            kotlinx.coroutines.flow.flowOf(null)

        override fun observeLibrary(): Flow<List<LibraryTrack>> = library.asStateFlow()
    }

    private object NoopAudioImportEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "unused"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}
