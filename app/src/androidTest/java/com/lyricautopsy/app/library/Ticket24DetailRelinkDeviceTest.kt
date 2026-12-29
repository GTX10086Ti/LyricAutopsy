package com.lyricautopsy.app.library

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AndroidAudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioSelectionResult
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.OpenAudioDocument
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

/**
 * Ticket 24 · S5.01–03 · Stories 48, 51–52.
 *
 * From the A unavailable state in Song details, 重新关联音频 opens the audio
 * picker directly, accepts readable temporary audio, updates the media source
 * and leaves the Song's lyrics and identity intact.
 */
@RunWith(AndroidJUnit4::class)
class Ticket24DetailRelinkDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var environment: RelinkEnvironment
    private val createdFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        databaseName = "ticket24-relink-${UUID.randomUUID()}.db"
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
        environment = RelinkEnvironment(context)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        context.deleteDatabase(databaseName)
        createdFiles.forEach { runCatching { it.delete() } }
    }

    @Test
    fun unavailableSongDetailsRelinksDirectlyToReadableTemporaryAudio() {
        val oldFile = wavFile("old")
        val newFile = wavFile("new")
        val oldUri = "file://${oldFile.absolutePath}"
        val newUri = "file://${newFile.absolutePath}"
        val repository = TrackImportRepositoryImpl(database.trackDao(), environment)
        val saved = runBlocking {
            repository.persistReviewed(bundleFor(oldUri), reviewed())
        } as TrackImportResult.Saved
        val trackUuid = saved.externalUuid
        val linesBefore = runBlocking { database.trackDao().observeLyricLines(saved.trackId).first() }
        // The persisted grant is gone before the app opens: reopen probing marks it stale.
        environment.failPersist = true
        val registry = RelinkRegistry(
            AudioSelectionResult(
                uriString = newUri,
                intentFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
            ),
        )
        val playback = FakePlayback()
        val lifecycleOwner = object : LifecycleOwner {
            val lifecycleRegistry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = lifecycleRegistry
        }
        composeRule.runOnUiThread {
            lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }

        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides FakeRegistryOwner(registry),
                LocalLifecycleOwner provides lifecycleOwner,
            ) {
                MaterialTheme {
                    LyricAutopsyApp(
                        contentProvider = object : BaselineContentProvider {
                            override fun summary(destination: PrimaryDestination) = destination.name
                        },
                        audioImportDraftFactory = AudioImportDraftFactory(environment),
                        lrcImportInteractor = LrcImportInteractor(NoopLrcEnvironment),
                        trackImporter = NoopTrackImporter,
                        trackImportRepository = repository,
                        lyricLineDataSource = database.trackDao(),
                        trackMediaSourceDataSource = database.trackDao(),
                        playbackController = playback,
                        trackLibraryDataSource = database.trackDao(),
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("open_track_${saved.trackId}").assertIsDisplayed()
            }.isSuccess
        }
        composeRule.onNodeWithTag("open_track_${saved.trackId}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("track_relink_audio").assertExists()
            }.isSuccess
        }

        // Foreground return probes the open Song again.
        val probesBeforeReturn = environment.grantChecks
        composeRule.runOnUiThread {
            lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.STARTED
        }
        composeRule.waitForIdle()
        composeRule.runOnUiThread {
            lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            environment.grantChecks > probesBeforeReturn
        }

        // S5.01: playback is disabled with a reason and a direct relink action.
        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable_reason", useUnmergedTree = true)
            .assertTextContains("重新关联音频", substring = true)
        composeRule.onNodeWithTag("track_relink_audio")
            .assertIsDisplayed()
            .assertTextContains("重新关联音频")
            .performClick()

        composeRule.waitUntil(timeoutMillis = 10_000L) { registry.launches > 0 }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("track_detail_unavailable"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("已重新关联音频", substring = true)
            .assertIsDisplayed()

        // S5.03: the readable temporary candidate replaced the unavailable binding.
        val source = runBlocking { database.trackDao().mediaSourcesForTrack(saved.trackId).single() }
        assertEquals(newUri, source.locator)
        assertEquals("NOT_PERSISTABLE", source.permissionState)
        assertEquals(MediaHealthState.NOT_PERSISTABLE.storageKey, source.healthState)
        assertEquals(1, source.recordingRevision)
        assertEquals(
            trackUuid,
            runBlocking { database.trackDao().findByExternalUuid(trackUuid)?.externalUuid },
        )
        assertEquals(
            linesBefore,
            runBlocking { database.trackDao().observeLyricLines(saved.trackId).first() },
        )
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("track_media_temporary_warning"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        // Ticket 17 · layout A: the warning stays in the scrolling body below the
        // pinned transport, so it is reached the way a learner reaches it.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("track_media_temporary_warning"))
        composeRule.onNodeWithTag("track_media_temporary_warning", useUnmergedTree = true)
            .assertTextEquals("仅临时可读，失效后可重新关联")
        composeRule.onNodeWithTag("track_relink_audio").assertDoesNotExist()
        assertEquals(1, registry.launches)
        assertTrue(newFile.exists())

        // Playback failure probes access again: an expired temporary file turns
        // the Song unavailable without touching identity or lyrics.
        val expiredFile = File(newFile.parentFile, newFile.name + ".expired")
        assertTrue(newFile.renameTo(expiredFile))
        val readProbesBeforeFailure = environment.readProbes
        playback.state.value = PlaybackState.Error(
            stage = com.lyricautopsy.app.playback.PlaybackStage.PREVIEW,
            message = "临时授权已失效",
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            environment.readProbes > readProbesBeforeFailure
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                database.trackDao().mediaSourcesForTrack(saved.trackId).single().healthState ==
                    MediaHealthState.STALE_PERMISSION.storageKey
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("track_relink_audio").assertExists()
            }.isSuccess
        }
        assertEquals(trackUuid, runBlocking { database.trackDao().findByExternalUuid(trackUuid)?.externalUuid })
        assertEquals(linesBefore, runBlocking { database.trackDao().observeLyricLines(saved.trackId).first() })
        assertTrue(expiredFile.renameTo(newFile))
    }

    private fun reviewed() = ReviewedLyricsBuilder.build(
        sourceText = "[00:01.00]Hello world\n[00:02.00]Second line\n",
        audioFileName = "ticket24-old.wav",
        lyricsFileName = "ticket24.lrc",
    ).withLanguageConfirmation("en", false)

    private fun bundleFor(uriString: String): TrackBundle {
        val lines = listOf("[00:01.00]Hello world", "[00:02.00]Second line")
        val parse = LrcParseResult(
            lines = lines.mapIndexed { index, raw ->
                com.lyricautopsy.app.lyricimport.ParsedLyricLine(
                    startTimeMs = 1_000L + index * 1_000L,
                    text = raw.substringAfter(']'),
                    rawLine = raw,
                    lineNumber = index + 1,
                )
            },
        )
        return TrackBundle(
            draftId = "ticket24-relink-${UUID.randomUUID()}",
            // Match the generated WAV's actual MediaMetadataRetriever duration;
            // relink preview therefore remains the ordinary, no-warning path.
            metadata = AudioMetadata("Ticket 24 Song", "Test Artist", 4_000L),
            mediaLocator = TrackMediaLocator(
                uriString = uriString,
                permissionState = AudioUriPermissionState.Persisted,
            ),
            lyrics = TrackLyrics(fileName = "ticket24.lrc", parseResult = parse, rawLines = lines),
            sourceFingerprint = TrackBundleFingerprint.calculate(uriString, lines),
        )
    }

    private fun wavFile(label: String): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "ticket24")
            .apply { mkdirs() }
        val file = File(dir, "ticket24-$label-${UUID.randomUUID()}.wav")
        file.writeBytes(wavBytes())
        createdFiles += file
        return file
    }

    private class RelinkRegistry(
        private val selection: AudioSelectionResult,
    ) : ActivityResultRegistry() {
        var launches = 0
            private set

        override fun <I : Any?, O : Any?> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            launches += 1
            if (contract is OpenAudioDocument) {
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, selection as O)
            }
        }
    }

    private class FakeRegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private class RelinkEnvironment(private val context: Context) : AudioImportEnvironment {
        private val real = AndroidAudioImportEnvironment(context)
        var failPersist = false
        var grantChecks = 0
            private set
        var readProbes = 0
            private set

        override fun resolveDisplayName(uriString: String): String = real.resolveDisplayName(uriString)
        override fun resolveMimeType(uriString: String): String? = real.resolveMimeType(uriString)
        override fun resolveDurationMs(uriString: String): Long? = real.resolveDurationMs(uriString)
        override fun canRead(uriString: String): Boolean {
            readProbes += 1
            return real.canRead(uriString)
        }

        override fun containsAudioTrack(uriString: String): Boolean = real.containsAudioTrack(uriString)
        override fun isAppPrivateFile(uriString: String): Boolean = real.isAppPrivateFile(uriString)
        override fun persistReadPermission(uriString: String) {
            if (failPersist) throw SecurityException("not persistable")
        }

        override fun hasPersistedReadPermission(uriString: String): Boolean {
            grantChecks += 1
            return false
        }
    }

    private class FakePlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = Unit

        override fun previewLine(request: PreviewRequest) = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() {
            if (state.value is PlaybackState.Error) state.value = PlaybackState.Idle
        }

        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }

    private object NoopLrcEnvironment : LrcImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused.lrc"
        override fun readText(uriString: String) = ""
    }

    private object NoopTrackImporter : TrackImporter {
        override fun createBundle(
            audioDraft: com.lyricautopsy.app.audioimport.AudioImportDraft,
            lrcFileName: String?,
            lrcResult: LrcParseResult,
        ): TrackBundle = error("not used")
    }

    private companion object {
        fun wavBytes(durationMs: Int = 4_000, sampleRate: Int = 8_000): ByteArray {
            val samples = sampleRate * durationMs / 1_000
            val dataSize = samples * 2
            val out = ByteArrayOutputStream()
            fun le16(value: Int) {
                out.write(value and 0xFF)
                out.write((value ushr 8) and 0xFF)
            }
            fun le32(value: Int) {
                out.write(value and 0xFF)
                out.write((value ushr 8) and 0xFF)
                out.write((value ushr 16) and 0xFF)
                out.write((value ushr 24) and 0xFF)
            }
            out.write("RIFF".toByteArray())
            le32(36 + dataSize)
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            le32(16)
            le16(1)
            le16(1)
            le32(sampleRate)
            le32(sampleRate * 2)
            le16(2)
            le16(16)
            out.write("data".toByteArray())
            le32(dataSize)
            for (i in 0 until samples) {
                val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 8_000).toInt()
                le16(sample and 0xFFFF)
            }
            return out.toByteArray()
        }
    }
}
