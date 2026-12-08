package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.1 acceptance criterion: a parse failure must not modify the database.
 *
 * The parser takes no DAO, so this cannot fail structurally today — that is
 * exactly why the contract is asserted against a real Room database: the test
 * would catch the moment parsing is wired to a write path. Both a rejected
 * document and an accepted one are checked, so neither outcome silently touches
 * the library.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackParseIsolationTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private var trackId: Long = 0L

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "track-grammar-pack",
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-grammar-pack",
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "Hello world",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "Hello world",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    // Real stable key, so a future importer has something to
                    // match a pack against.
                    lineKey = LineKey.of("en", "Hello world", 1),
                ),
            ),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun rejectingAnUnsupportedFormatOrMalformedJsonLeavesTheDatabaseUntouched() =
        runBlocking {
            val libraryBefore = trackDao.observeLibrary().first()
            val linesBefore = trackDao.observeLyricLines(trackId).first()
            assertEquals(1, libraryBefore.size)
            assertEquals(1, linesBefore.size)

            val wrongFormat = GrammarPackParser.parse("{\"format\":\"wrong\"}")
            val malformed = GrammarPackParser.parse("{not json")

            assertTrue("expected a rejection, got $wrongFormat", wrongFormat is GrammarPackParse.Rejected)
            assertTrue("expected a rejection, got $malformed", malformed is GrammarPackParse.Rejected)
            // The exact reason wording is pinned by the off-device parser test;
            // this device test only proves the rejection never touched the
            // database, which is what the ticket requires.

            // Same rows, same content: count and full equality, not just size.
            assertEquals(libraryBefore, trackDao.observeLibrary().first())
            assertEquals(linesBefore, trackDao.observeLyricLines(trackId).first())
        }

    @Test
    fun aSuccessfulParseAlsoWritesNothing() = runBlocking {
        val libraryBefore = trackDao.observeLibrary().first()
        val linesBefore = trackDao.observeLyricLines(trackId).first()

        val lineKey = LineKey.of("en", "Hello world", 1)
        val parsed = GrammarPackParser.parse(
            """
            {
              "format": "$GRAMMAR_PACK_FORMAT",
              "schemaVersion": 1,
              "manifest": {
                "trackExternalUuid": "track-grammar-pack",
                "trackFingerprint": "fingerprint-grammar-pack",
                "lyricsFingerprint": "lyrics-fingerprint"
              },
              "lines": [
                {"lineKey": "$lineKey", "points": []}
              ]
            }
            """.trimIndent(),
        )

        assertTrue("expected a parsed pack, got $parsed", parsed is GrammarPackParse.Parsed)
        assertEquals(libraryBefore, trackDao.observeLibrary().first())
        assertEquals(linesBefore, trackDao.observeLyricLines(trackId).first())
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
