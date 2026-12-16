package com.lyricautopsy.app.usercontent

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 13 AC3 on a real database: hidden grammar markers are scoped by the
 * exact `(Song, version)` pair, round-trip through user-content v2, map v1
 * markers to their deterministic legacy scope, stay invisible without their
 * exact owner and are never written with an empty version UUID.
 */
@RunWith(AndroidJUnit4::class)
class UserContentVersionedMarkerExportTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var repository: UserContentRepositoryImpl
    private lateinit var versionA: String
    private lateinit var versionB: String
    private lateinit var lineKey: String

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        userContentDao = database.userContentDao()
        repository = UserContentRepositoryImpl(userContentDao, database.lexemeDao())

        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = TRACK_UUID,
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fp-versioned-markers",
                createdAt = NOW,
            ),
        )
        val lines = listOf(
            lyricLine(trackId, "en|Hello world|1", "Hello world"),
            lyricLine(trackId, "en|Sing it again|1", "Sing it again"),
        )
        trackDao.insertLyricLines(lines)
        val linesA = trackDao.observeLyricLines(trackId).first()
        versionA = linesA.first().versionUuid
        versionB = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "Version B",
            primaryLanguage = "en",
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            linesA.map { it.copy(lyricLineId = 0, versionUuid = versionB) },
        )
        lineKey = linesA.first().lineKey
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun versionScopedMarkersRoundTripThroughV2WithoutCrossingOwners() = runBlocking {
        repository.setGrammarPointHidden(TRACK_UUID, versionA, lineKey, "p1", true)
        repository.setGrammarPointHidden(TRACK_UUID, versionB, lineKey, "p1", true)
        // The same line/point key is hidden independently for both versions.
        assertEquals(2, userContentDao.hiddenGrammarPoints().size)

        val json = repository.exportJson(NOW)

        assertTrue(json.contains("\"version\":$USER_CONTENT_EXPORT_VERSION"))
        assertTrue(json.contains(versionA))
        assertTrue(json.contains(versionB))
        assertTrue(json.contains("\"versionUuid\":\"$versionA\""))
        assertTrue(json.contains("\"versionUuid\":\"$versionB\""))

        userContentDao.clearAllUserContent()
        assertTrue(userContentDao.hiddenGrammarPoints().isEmpty())

        assertEquals(UserContentRestoreResult.Restored(0), repository.restoreJson(json))

        assertEquals(
            setOf(versionA, versionB),
            repository.hiddenGrammarPoints().map { it.versionUuid }.toSet(),
        )
        assertEquals(2, userContentDao.hiddenGrammarPoints().size)
        // Active version A displays only its own marker; B's marker is separate.
        assertEquals(
            listOf("p1"),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
        assertEquals(
            1,
            database.trackLyricStateDao().activate(
                trackIdOf(TRACK_UUID),
                versionA,
                versionB,
            ),
        )
        assertEquals(
            listOf("p1"),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )

        // Restoring one version (A) leaves B's marker untouched: deletion by
        // exact pair never crosses versions.
        repository.setGrammarPointHidden(TRACK_UUID, versionB, lineKey, "p1", false)
        assertEquals(
            listOf(versionA),
            userContentDao.hiddenGrammarPoints().map { it.versionUuid },
        )
    }

    @Test
    fun legacyV1MarkersMapToLegacyScopeAndUnboundMarkersStayInvisible() = runBlocking {
        val ghost = "dddddddd-1111-2222-3333-444444444444"
        val v1 = """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":1,"exportedAt":1,
            "lexemes":[],
            "hiddenGrammarPoints":[{"trackExternalUuid":"$ghost",
            "lineKey":"en|Ghost line|1","pointKey":"p1"}]}"""

        assertEquals(UserContentRestoreResult.Restored(0), repository.restoreJson(v1))

        // Preserved, with the deterministic legacy scope (the Song UUID).
        val restored = repository.hiddenGrammarPoints().single()
        assertEquals(ghost, restored.trackExternalUuid)
        assertEquals(legacyHiddenGrammarVersionScope(ghost), restored.versionUuid)
        assertEquals(1, userContentDao.hiddenGrammarPoints().size)
        assertTrue(userContentDao.hiddenGrammarPoints().single().versionUuid.isNotBlank())
        // Not displayed: there is no active version that is the exact owner.
        assertTrue(userContentDao.observeHiddenGrammarPointKeys(ghost).first().isEmpty())
        // Not displayed under another Song/owner either.
        assertTrue(userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first().isEmpty())

        // Re-export writes the legacy scope explicitly as a v2 marker.
        val reexported = repository.exportJson(NOW)
        assertTrue(reexported.contains("\"version\":$USER_CONTENT_EXPORT_VERSION"))
        assertTrue(reexported.contains("\"versionUuid\":\"$ghost\""))
    }

    @Test
    fun v2MarkersWithEmptyOrMissingVersionAreRejectedAndWriteNothing() = runBlocking {
        repository.setGrammarPointHidden(TRACK_UUID, versionA, lineKey, "p1", true)
        val before = userContentDao.hiddenGrammarPoints()

        val missing = """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":2,"exportedAt":1,
            "lexemes":[],"hiddenGrammarPoints":[{"trackExternalUuid":"$TRACK_UUID",
            "lineKey":"$lineKey","pointKey":"p2"}]}"""
        val blank = """{"format":"$USER_CONTENT_EXPORT_FORMAT","version":2,"exportedAt":1,
            "lexemes":[],"hiddenGrammarPoints":[{"trackExternalUuid":"$TRACK_UUID",
            "versionUuid":"   ","lineKey":"$lineKey","pointKey":"p2"}]}"""

        listOf(missing, blank).forEach { json ->
            val result = repository.restoreJson(json)
            assertTrue("expected rejection, got $result", result is UserContentRestoreResult.Rejected)
            assertTrue((result as UserContentRestoreResult.Rejected).reason.contains("versionUuid"))
        }
        assertEquals(before, userContentDao.hiddenGrammarPoints())
    }

    @Test
    fun markerWritesRequireANonblankOwnedScope() = runBlocking {
        // Blank version never reaches the table.
        assertTrue(
            runCatching {
                repository.setGrammarPointHidden(TRACK_UUID, "   ", lineKey, "p1", true)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        // An existing Song refuses a version it does not own.
        assertTrue(
            runCatching {
                repository.setGrammarPointHidden(TRACK_UUID, "not-a-version", lineKey, "p1", true)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        // An unbound marker may only use its deterministic legacy scope.
        val ghost = "eeeeeeee-1111-2222-3333-444444444444"
        assertTrue(
            runCatching {
                repository.setGrammarPointHidden(ghost, "random-version", lineKey, "p1", true)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        repository.setGrammarPointHidden(ghost, ghost, lineKey, "p1", true)
        val unbound = userContentDao.hiddenGrammarPoints().single()
        assertEquals(ghost, unbound.trackExternalUuid)
        assertEquals(ghost, unbound.versionUuid)
        assertFalse(unbound.versionUuid.isBlank())
        // Preserved but invisible without its exact owner.
        assertTrue(userContentDao.observeHiddenGrammarPointKeys(ghost).first().isEmpty())

        assertTrue(
            runCatching {
                repository.clearHiddenGrammarPoints(TRACK_UUID, " ")
            }.exceptionOrNull() is IllegalArgumentException,
        )
        // Nothing above wrote a marker for the existing Song.
        assertTrue(
            userContentDao.hiddenGrammarPoints().none { it.trackExternalUuid == TRACK_UUID },
        )
    }

    private suspend fun trackIdOf(externalUuid: String): Long =
        requireNotNull(trackDao.findByExternalUuid(externalUuid)).trackId

    private fun lyricLine(trackId: Long, key: String, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = if (key.contains("Hello")) 1 else 2,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = if (key.contains("Hello")) 1 else 2,
        rawText = "[00:01.00]$text",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private companion object {
        const val TRACK_UUID = "abababab-1111-2222-3333-444444444444"
        const val NOW = 1_700_000_000_000L
    }
}
