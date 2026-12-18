package com.lyricautopsy.app.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.*
import com.lyricautopsy.app.playback.DefaultPlaybackCoordinator
import com.lyricautopsy.app.playback.Media3PlaybackEngineFactory
import com.lyricautopsy.app.playback.PlaybackState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class RelinkAudioPlaybackDeviceTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var shortWav: File
    private lateinit var longWav: File
    private lateinit var databaseName: String
    private lateinit var coordinator: DefaultPlaybackCoordinator
    private lateinit var repo: TrackImportRepositoryImpl
    private lateinit var waveforms: PracticeWaveformRepository
    private val revisions = InMemoryWaveformRevisionStore()
    private val lineStart = 2_500L
    private val lineEnd = 3_200L

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        shortWav = File(context.cacheDir, "ticket25-short-${System.nanoTime()}.wav").also { writeTone(it, 2_000) }
        longWav = File(context.cacheDir, "ticket25-long-${System.nanoTime()}.wav").also { writeTone(it, 4_000) }
        databaseName = "ticket25-audible-relink-${System.nanoTime()}.db"
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName).allowMainThreadQueries().build()
        val dao = database.trackDao()
        val track = TrackEntity(externalUuid = "ticket25-${System.nanoTime()}", title = "Recovery", artist = "Test", durationMs = 4_000, primaryLanguage = null, sourceFingerprint = "fp-${System.nanoTime()}", createdAt = 1)
        val source = MediaSourceEntity(trackId = 0, sourceKind = MediaSourceKind.LOCAL_FILE.storageKey, locator = longWav.toURI().toString(), healthState = MediaHealthState.HEALTHY.storageKey, permissionState = "PERSISTED", permissionDetail = null, createdAt = 1)
        val line = LyricLineEntity(trackId = 0, lineOrder = 1, rawStartTimeMs = lineStart, rawEndTimeMs = lineEnd, rawLineNumber = 1, rawText = "saved line", startTimeMs = lineStart, endTimeMs = lineEnd, timingSource = "RAW", normalizedText = "saved line", language = "en", inlineTimingMs = null, validityState = LyricLineValidityState.VALID.storageKey)
        trackId = runBlocking { dao.insertTrackWithMediaSource(track, source, listOf(line)) }
        val clips = database.practiceClipDao()
        runBlocking { clips.insert(PracticeClipEntity(externalUuid = "clip-${System.nanoTime()}", trackId = trackId, sourceVersionUuid = track.externalUuid, lyricLineId = null, lineKey = "line", lineOrder = 1, contextText = "saved line", occurrenceId = null, utf16Start = null, utf16End = null, selectedText = null, name = "saved interval", startMs = lineStart, endMs = lineEnd, source = PRACTICE_CLIP_SOURCE_SONG, estimated = false, createdAt = 1)) }
        repo = TrackImportRepositoryImpl(dao, FileAudioEnvironment, revisions)
        waveforms = PracticeWaveformRepository(AndroidPracticeWaveformLoader(context), revisions, AndroidRecordingAccessProbe(context), store = FileWaveformEnvelopeStore(File(context.cacheDir, "ticket25-wave-${System.nanoTime()}")))
        coordinator = DefaultPlaybackCoordinator(Media3PlaybackEngineFactory(context))
    }

    private var trackId: Long = 0

    @After fun tearDown() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { coordinator.release() }
        database.close()
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(databaseName)
        shortWav.delete(); longWav.delete()
    }

    @Test fun acceptedShortRelinkThenLongRecoveryRefreshesWaveformAndPlaysSavedInterval(): Unit = runBlocking {
        val originalUri = "file://${longWav.absolutePath}"
        val shortUri = "file://${shortWav.absolutePath}"
        val originalPeaks = waveforms.prepare(originalUri) as PracticeWaveformLoadResult.Ready
        assertEquals(4_000L, originalPeaks.envelope.durationMs)

        val short = AudioImportDraft(shortUri, shortWav.name, AudioUriPermissionState.Persisted, 2_000)
        val shortPreview = requireNotNull(repo.previewRelink(trackId, short))
        assertEquals(1, shortPreview.impact.unavailableLines)
        assertEquals(1, shortPreview.impact.unavailableClips)
        assertTrue(repo.confirmRelink(shortPreview, short) is TrackRelinkResult.Success)
        val shortPeaks = waveforms.prepare(shortUri) as PracticeWaveformLoadResult.Ready
        assertEquals(2_000L, shortPeaks.envelope.durationMs)
        assertTrue(revisions.revisionOf(shortUri) > 0)
        assertEquals(lineStart, database.practiceClipDao().observeTrackClips(trackId).first().single().startMs)

        val long = AudioImportDraft(originalUri, longWav.name, AudioUriPermissionState.Persisted, 4_000)
        val recoveryPreview = requireNotNull(repo.previewRelink(trackId, long))
        assertEquals(0, recoveryPreview.impact.unavailableLines)
        assertEquals(0, recoveryPreview.impact.unavailableClips)
        assertTrue(repo.confirmRelink(recoveryPreview, long) is TrackRelinkResult.Success)
        val refreshed = waveforms.prepare(originalUri) as PracticeWaveformLoadResult.Ready
        assertEquals(4_000L, refreshed.envelope.durationMs)
        assertTrue(revisions.revisionOf(originalUri) > 0)
        database.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries().build()
        val persistedLine = database.trackDao().observeLyricLines(trackId).first().single()
        assertEquals(lineStart, persistedLine.startTimeMs)
        assertEquals(lineEnd, persistedLine.endTimeMs)
        assertTrue("The real Media3 engine should enter the clipped interval", withContext(Dispatchers.Main) {
            coordinator.previewLine(trackId, originalUri, persistedLine.lyricLineId, lineStart, lineEnd, false)
            coordinator.state.value is PlaybackState.Previewing
        })
        Thread.sleep(1_500)
        assertFalse("The saved interval should finish at its original end", coordinator.state.value is PlaybackState.Previewing)
    }

    private fun writeTone(file: File, durationMs: Int) {
        val rate = 44_100; val count = rate * durationMs / 1_000; val bytes = count * 2
        DataOutputStream(FileOutputStream(file)).use { out ->
            out.writeBytes("RIFF"); out.writeLe(36 + bytes); out.writeBytes("WAVEfmt "); out.writeLe(16); out.writeShortLe(1); out.writeShortLe(1); out.writeLe(rate); out.writeLe(rate * 2); out.writeShortLe(2); out.writeShortLe(16); out.writeBytes("data"); out.writeLe(bytes)
            repeat(count) { i -> out.writeShortLe((sin(2 * PI * 220 * i / rate) * 8_000).toInt()) }
        }
    }
    private fun DataOutputStream.writeLe(v: Int) { writeByte(v); writeByte(v shr 8); writeByte(v shr 16); writeByte(v shr 24) }
    private fun DataOutputStream.writeShortLe(v: Int) { writeByte(v); writeByte(v shr 8) }
    private object FileAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = File(java.net.URI(uriString)).name
        override fun resolveDurationMs(uriString: String) = if (uriString.contains("short")) 2_000L else 4_000L
        override fun openAudioStream(uriString: String) = File(java.net.URI(uriString)).inputStream()
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String) = true
    }
}
