package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T16.2 end-to-end against real Room: seed one song with one local media source
 * and two lyric lines (RAW/VALID with inline timing, DERIVED/INVALID_TIMING),
 * export through the read-only DAO seam, then round-trip the sections through
 * T16.1's Manifest. Exporting must leave every table byte-for-byte unchanged.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTrackExportDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun seededSongMediaSourcesAndTimingLayersSurviveTheMigrationPackageRoundTrip() = runBlocking {
        val dao = database.migrationTrackExportDao()
        val trackId = seedSong()
        seedMediaSource(trackId)
        seedLyricLines(trackId)
        val before = dao.snapshot()
        assertEquals(1, before.tracks.size)
        assertEquals(1, before.mediaSources.size)
        assertEquals(2, before.lyricLines.size)

        val exported = RoomMigrationTrackExportSource(dao).snapshot()
        val sections = MigrationTrackExport.sectionsOf(exported)
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(1, summary.tracks)
        assertEquals(2, summary.lyricLines)

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = 1_700_000_000_000L,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> result.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
        }
        val decodedPackage = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }
        assertFalse(decodedPackage.isEmpty())
        assertTrue(
            MigrationChecksums.verify(
                decodedPackage.sections,
                decodedPackage.manifest.checksums,
            ).isEmpty(),
        )

        val track = MigrationTrackExport.decodeTracks(
            decodedPackage.sections.getValue(MigrationSections.TRACKS),
        ).single()
        assertEquals(TRACK_UUID, track.externalUuid)
        assertEquals("Song A", track.title)
        assertEquals("Artist A", track.artist)
        assertEquals(210_000L, track.durationMs)
        assertEquals("en", track.primaryLanguage)
        assertTrue(track.isMixedLanguage)
        assertEquals("fingerprint-a", track.sourceFingerprint)
        assertEquals(1_700_000_000_000L, track.createdAt)

        val media = track.mediaSources.single()
        assertEquals(MediaSourceKind.LOCAL_FILE.storageKey, media.sourceKind)
        assertEquals(MEDIA_URI, media.locator.value)
        assertEquals("LOCAL_CONTENT_URI", media.locator.locatorKind)
        assertFalse(media.locator.portable)
        assertTrue(media.locator.relinkRequired)
        assertTrue(media.locator.note.isNotBlank())
        assertEquals(MediaHealthState.HEALTHY.storageKey, media.healthState)
        assertEquals("GRANTED_URI", media.permissionState)
        assertEquals("read=1", media.permissionDetail)
        assertEquals(1_700_000_001_000L, media.createdAt)

        val lines = MigrationTrackExport.decodeLyricLines(
            decodedPackage.sections.getValue(MigrationSections.LYRIC_LINES),
        )
        assertEquals(2, lines.size)
        lines.forEach { assertEquals(TRACK_UUID, it.trackUuid) }
        assertEquals(exported, decodedPackage.sections.let {
            MigrationTrackExportSnapshot(
                tracks = MigrationTrackExport.decodeTracks(it.getValue(MigrationSections.TRACKS)),
                lyricLines = MigrationTrackExport.decodeLyricLines(it.getValue(MigrationSections.LYRIC_LINES)),
                lyricVersions = MigrationTrackExport.decodeLyricVersions(
                    it.getValue(MigrationSections.LYRIC_VERSIONS),
                ),
            )
        })

        val raw = lines.first { it.lineOrder == 1 }
        assertEquals(LineKey.of("en", "raw line", 1), raw.lineKey)
        assertEquals("en", raw.language)
        assertEquals("[00:12.00]raw line", raw.rawText)
        assertEquals(12_000L, raw.rawStartTimeMs)
        assertEquals(15_000L, raw.rawEndTimeMs)
        assertEquals(7, raw.rawLineNumber)
        assertEquals("raw line", raw.normalizedText)
        assertEquals(12_500L, raw.startTimeMs)
        assertEquals(16_000L, raw.endTimeMs)
        assertEquals(LyricTimingSource.RAW.storageKey, raw.timingSource)
        assertEquals(LyricLineValidityState.VALID.storageKey, raw.validityState)
        assertEquals("[0,120]|[1,340]", raw.inlineTimingMs)

        val derived = lines.first { it.lineOrder == 2 }
        assertEquals(LineKey.of("ja", "次", 1), derived.lineKey)
        assertEquals("ja", derived.language)
        assertEquals(20_000L, derived.rawStartTimeMs)
        assertEquals(null, derived.rawEndTimeMs)
        assertEquals("次", derived.normalizedText)
        assertEquals(LyricTimingSource.DERIVED.storageKey, derived.timingSource)
        assertEquals(LyricLineValidityState.INVALID_TIMING.storageKey, derived.validityState)
        assertEquals(null, derived.inlineTimingMs)

        // Full table snapshot equality proves the export wrote nothing at all.
        assertEquals(before, dao.snapshot())
    }

    private suspend fun seedSong(): Long = database.trackDao().insertTrack(
        TrackEntity(
            externalUuid = TRACK_UUID,
            title = "Song A",
            artist = "Artist A",
            durationMs = 210_000L,
            primaryLanguage = "en",
            isMixedLanguage = true,
            sourceFingerprint = "fingerprint-a",
            createdAt = 1_700_000_000_000L,
        ),
    )

    private suspend fun seedMediaSource(trackId: Long) {
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = MEDIA_URI,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED_URI",
                permissionDetail = "read=1",
                createdAt = 1_700_000_001_000L,
            ),
        )
    }

    private suspend fun seedLyricLines(trackId: Long) {
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 12_000L,
                    rawEndTimeMs = 15_000L,
                    rawLineNumber = 7,
                    rawText = "[00:12.00]raw line",
                    startTimeMs = 12_500L,
                    endTimeMs = 16_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "raw line",
                    language = "en",
                    inlineTimingMs = "[0,120]|[1,340]",
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = LineKey.of("en", "raw line", 1),
                ),
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 2,
                    rawStartTimeMs = 20_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 8,
                    rawText = "[00:20.00]次",
                    startTimeMs = 20_000L,
                    endTimeMs = 22_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "次",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.INVALID_TIMING.storageKey,
                    lineKey = LineKey.of("ja", "次", 1),
                ),
            ),
        )
    }

    private companion object {
        const val TRACK_UUID = "track-stable-uuid"
        const val MEDIA_URI = "content://com.android.providers.media.documents/document/audio%3A42"
    }
}
