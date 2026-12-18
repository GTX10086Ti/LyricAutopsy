package com.lyricautopsy.app.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Ticket 10 / Database §§2, 5–6, Stories 27, 43: translation visibility is one
 * song-scoped boolean in `track_lyric_state`. No line exception, version label
 * or preference file is added, and a second Song keeps its own value.
 */
@RunWith(AndroidJUnit4::class)
class TrackDetailTranslationPersistenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = mutableListOf<LyricAutopsyDatabase>()
    private val files = mutableListOf<String>()

    @After
    fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        files.forEach { name ->
            val path = context.getDatabasePath(name)
            path.delete()
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
        }
    }

    @Test
    fun globalTogglePersistsPerSongOnlyAndSurvivesDatabaseReopen() = runBlocking {
        val dbName = "ticket10-visibility-${UUID.randomUUID()}.db"
        files += dbName
        var db = open(dbName)
        val repository = TrackImportRepositoryImpl(db.trackDao(), FakeImportEnvironment)
        val songA = save(repository, "song-a-fingerprint")
        val songB = save(repository, "song-b-fingerprint")
        assertTrue((songA as TrackImportResult.Saved).trackId != (songB as TrackImportResult.Saved).trackId)

        val dao = db.trackLyricStateDao()
        assertTrue(dao.stateFor(songA.trackId)!!.showTranslations)
        assertTrue(dao.stateFor(songB.trackId)!!.showTranslations)

        // Only the global toggle writes, and it is guarded by trackId.
        assertEquals(1, dao.setShowTranslations(songA.trackId, false))
        assertFalse(dao.stateFor(songA.trackId)!!.showTranslations)
        assertTrue(dao.stateFor(songB.trackId)!!.showTranslations)
        // No extra visibility column exists: line exceptions are Compose-only.
        val columns = db.openHelper.readableDatabase.query(
            "PRAGMA table_info(track_lyric_state)",
            emptyArray(),
        ).use { cursor ->
            val names = mutableListOf<String>()
            while (cursor.moveToNext()) names += cursor.getString(1)
            names.sorted()
        }
        assertEquals(listOf("activeVersionUuid", "showTranslations", "trackId"), columns)

        // Activation across a version boundary preserves the song's preference.
        val versionA = db.lyricVersionDao().versionsForTrack(songA.trackId).single()
        assertEquals(1, dao.activate(songA.trackId, versionA.versionUuid, versionA.versionUuid))
        assertFalse(dao.stateFor(songA.trackId)!!.showTranslations)

        db.close()
        db = open(dbName)
        val reopened = db.trackLyricStateDao()
        assertFalse(reopened.stateFor(songA.trackId)!!.showTranslations)
        assertTrue(reopened.stateFor(songB.trackId)!!.showTranslations)
        assertEquals(songA.trackId, reopened.stateFor(songA.trackId)!!.trackId)
        assertEquals(
            versionA.versionUuid,
            reopened.stateFor(songA.trackId)!!.activeVersionUuid,
        )
    }

    private fun open(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
            .also(opened::add)

    private suspend fun save(
        repository: TrackImportRepositoryImpl,
        fingerprint: String,
    ): TrackImportResult.Saved {
        val result = repository.persist(
            bundle = TrackBundle(
                draftId = "draft-$fingerprint",
                metadata = AudioMetadata("Song $fingerprint", "Artist", 40_000L),
                mediaLocator = TrackMediaLocator(
                    "content://media/$fingerprint",
                    AudioUriPermissionState.Persisted,
                ),
                lyrics = TrackLyrics(
                    fileName = "bilingual.lrc",
                    parseResult = LrcParseResult(
                        listOf(
                            ParsedLyricLine(1_000L, "Hold me close", "[00:01.00]Hold me close", 1),
                        ),
                    ),
                ),
                sourceFingerprint = fingerprint,
            ),
            primaryLanguage = "en",
            isMixedLanguage = false,
            lineLanguages = listOf("en"),
        )
        assertTrue(result is TrackImportResult.Saved)
        return result as TrackImportResult.Saved
    }

    private object FakeImportEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "recording.mp3"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}
