package com.lyricautopsy.app.audioimport

import android.content.Context
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.AudioMetadataReadOutcome
import com.lyricautopsy.app.trackbundle.AudioMetadataReader
import com.lyricautopsy.app.trackbundle.TrackBundleImporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Guided import against a file-backed, populated Room database using the real
 * TrackImportRepositoryImpl/TrackBundleImporter contract (Room v13 unchanged).
 */
@RunWith(AndroidJUnit4::class)
class SingleSongImportPersistenceDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private val audioEnvironment = FakeAudioEnvironment()

    @Before
    fun setUp() {
        databaseName = "guided-import-${UUID.randomUUID()}.db"
        database = openDatabase()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun reopen(): LyricAutopsyDatabase {
        database.close()
        database = openDatabase()
        return database
    }

    private fun countRows(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM `$table`")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }

    private fun importRepository(): TrackImportRepositoryImpl =
        TrackImportRepositoryImpl(
            dataSource = database.trackDao(),
            audioImportEnvironment = audioEnvironment,
        )

    private val metadataReader = object : AudioMetadataReader {
        override fun read(uriString: String): AudioMetadataReadOutcome =
            AudioMetadataReadOutcome.Success(
                AudioMetadata(
                    title = "Fixture Song",
                    artist = "Fixture Artist",
                    durationMs = 225_000L,
                ),
            )
    }

    @Test
    fun successfulGuidedImportSavesOneSongOpensItAndSurvivesDatabaseReopen() {
        val registry = ControlledResultRegistry()
        val repository = importRepository()
        var opened: LibraryTrack? = null
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = audioEnvironment,
            repository = repository,
            importer = TrackBundleImporter(metadataReader),
            onOpenTrack = { opened = it },
        )
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language")
            .assert(hasText("确认语言 · 英语", substring = true))
            .performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("confirm_import").assert(hasText("确认导入")).performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, countRows("tracks"))
        assertEquals(1, countRows("media_sources"))
        assertEquals(2, countRows("lyric_lines"))

        composeRule.onNodeWithTag("open_saved_track").assertIsEnabled().performClick()
        composeRule.waitUntil(5_000) { opened != null }
        val saved = opened!!
        assertEquals("Fixture Song", saved.title)
        assertEquals("en", saved.primaryLanguage)
        assertFalse(saved.isMixedLanguage)
        val mediaBeforeClose = runBlocking {
            database.trackDao().mediaSourcesForTrack(saved.trackId)
        }
        assertEquals("PERSISTED", mediaBeforeClose.single().permissionState)
        val externalUuid = saved.externalUuid
        val fingerprint = saved.sourceFingerprint
        val trackId = saved.trackId

        // Close and reopen the populated database: the saved Song and identity survive once.
        val reopened = reopen()
        val dao = reopened.trackDao()
        val libraryAfter = runBlocking { dao.observeLibrary().first() }
        assertEquals(1, libraryAfter.size)
        val row = libraryAfter.single()
        assertEquals(trackId, row.trackId)
        assertEquals(externalUuid, row.externalUuid)
        assertEquals(fingerprint, row.sourceFingerprint)
        assertEquals("Fixture Song", row.title)
        assertEquals("Fixture Artist", row.artist)
        assertEquals(225_000L, row.durationMs)
        assertEquals("en", row.primaryLanguage)
        assertEquals(64, fingerprint.length)
        val media = runBlocking { dao.mediaSourcesForTrack(trackId) }
        assertEquals(1, media.size)
        assertEquals("content://fixture/audio/1", media.single().locator)
        assertEquals("PERSISTED", media.single().permissionState)
        assertEquals(MediaHealthState.HEALTHY.storageKey, media.single().healthState)
        val lines = runBlocking { dao.observeLyricLines(trackId).first() }
        assertEquals(listOf("Hello", "World"), lines.map { it.normalizedText })
        assertEquals(listOf(1, 2), lines.map { it.lineOrder })
        assertEquals(listOf("en", "en"), lines.map { it.language })
        assertEquals(1, countRows("tracks"))
        assertEquals(1, countRows("media_sources"))
        assertEquals(2, countRows("lyric_lines"))
    }

    @Test
    fun injectedWriteFailureRollsBackAndRetryWritesExactlyOnce() {
        val registry = ControlledResultRegistry()
        val repository = importRepository()
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = audioEnvironment,
            repository = repository,
            importer = TrackBundleImporter(metadataReader),
        )
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")

        // Inject a late failure inside the import transaction (after tracks/media insert).
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_lyric_insert BEFORE INSERT ON lyric_lines " +
                "BEGIN SELECT RAISE(ABORT, 'injected lyric failure'); END",
        )
        try {
            composeRule.onNodeWithTag("confirm_import").performClick()
            composeRule.waitForTag("import_error_notice")
            composeRule.onNodeWithTag("import_error_message")
                .assert(hasText("injected lyric failure", substring = true))
            composeRule.onNodeWithTag("confirm_import")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assert(hasText("重试导入"))
            composeRule.onNodeWithTag("import_success_confirmation").assertDoesNotExist()
            // Room rolled the whole transaction back: no partial Song or lines.
            assertEquals(0, countRows("tracks"))
            assertEquals(0, countRows("media_sources"))
            assertEquals(0, countRows("lyric_lines"))
            assertTrue(runBlocking { database.trackDao().observeLibrary().first() }.isEmpty())
        } finally {
            database.openHelper.writableDatabase
                .execSQL("DROP TRIGGER IF EXISTS fail_lyric_insert")
        }

        // Retrying the preserved draft writes one complete Song.
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, countRows("tracks"))
        assertEquals(1, countRows("media_sources"))
        assertEquals(2, countRows("lyric_lines"))
        composeRule.onNodeWithTag("import_success_confirmation").assertIsDisplayed()
        composeRule.onNodeWithTag("import_success_song")
            .assert(hasText("Fixture Song", substring = true))
            .assert(hasText("英语", substring = true))

        val reopened = reopen()
        val libraryAfter = runBlocking { reopened.trackDao().observeLibrary().first() }
        assertEquals(1, libraryAfter.size)
        val track = libraryAfter.single()
        assertNotNull(UUID.fromString(track.externalUuid))
        assertEquals("Fixture Song", track.title)
        assertEquals("en", track.primaryLanguage)
        assertEquals(1, countRows("tracks"))
        assertEquals(1, countRows("media_sources"))
        assertEquals(2, countRows("lyric_lines"))
        // Reopening the saved Song identity from the reopened library is stable.
        assertEquals(track.trackId, runBlocking { reopened.trackDao().observeLibrary().first() }.single().trackId)
        assertEquals(
            listOf("Hello", "World"),
            runBlocking { reopened.trackDao().observeLyricLines(track.trackId).first() }
                .map { it.normalizedText },
        )
    }
}
