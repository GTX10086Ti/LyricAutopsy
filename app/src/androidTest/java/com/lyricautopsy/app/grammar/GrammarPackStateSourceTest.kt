package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackMetadata
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.10 AC1–AC2 against a real Room database: the production
 * [RoomGrammarPackStateSource] is the only thing under test, so these verify
 * that the assembled flow really reflects pack rows, point coverage and lyric
 * edits rather than a hand-built input.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackStateSourceTest {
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
                externalUuid = TRACK_UUID,
                title = "Midnight Static",
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = TRACK_FINGERPRINT,
                createdAt = CREATED_AT,
            ),
        )
        trackDao.insertLyricLines(listOf(lyricLine(1, "Hello world"), lyricLine(2, "Sing it again")))
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aTrackWithoutAPackIsNoneAndAFullPackIsReady() = runBlocking {
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        assertEquals(GrammarPackState.NONE, source.observeState(trackId).first())

        val lines = trackDao.observeLyricLines(trackId).first()
        importPack(lines.map { persistedLine(it, "tense") })

        assertEquals(GrammarPackState.READY, source.observeState(trackId).first())
    }

    @Test
    fun aPackThatCoversOnlyOneOfTwoLinesIsPartial() = runBlocking {
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val lines = trackDao.observeLyricLines(trackId).first()
        // Only the first line carries a point; the second is untouched, so the
        // pack holds no hint for it and coverage is genuinely partial.
        importPack(listOf(persistedLine(lines[0], "tense")))

        assertEquals(GrammarPackState.PARTIAL, source.observeState(trackId).first())
    }

    @Test
    fun anImportedLineWithoutPointsDoesNotCountAsCovered() = runBlocking {
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val lines = trackDao.observeLyricLines(trackId).first()
        // A named line with zero points is not coverage: there is no hint to show.
        importPack(
            listOf(
                persistedLine(lines[0], "tense"),
                persistedLine(lines[1], "collocation").copy(points = emptyList()),
            ),
        )

        assertEquals(GrammarPackState.PARTIAL, source.observeState(trackId).first())
    }

    @Test
    fun editingOneLyricLineMakesThePackStale() = runBlocking {
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val lines = trackDao.observeLyricLines(trackId).first()
        importPack(lines.map { persistedLine(it, "tense") })
        assertEquals(GrammarPackState.READY, source.observeState(trackId).first())

        // Same number of lines and the same order, but the text changed, so the
        // lyrics fingerprint changes and the pack no longer describes this song.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = ?, lineKey = ? WHERE id = ?",
            arrayOf("Sing it differently", "en|Sing it differently|1", lines[1].lyricLineId),
        )

        assertEquals(GrammarPackState.STALE, source.observeState(trackId).first())
    }

    @Test
    fun retimingALineWithoutChangingTextKeepsThePackReady() = runBlocking {
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val lines = trackDao.observeLyricLines(trackId).first()
        importPack(lines.map { persistedLine(it, "tense") })

        // A timestamp-only edit is exactly the case the spec says must NOT be
        // stale: the fingerprint covers text/order/language only.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET startTimeMs = startTimeMs + 500, " +
                "endTimeMs = endTimeMs + 500 WHERE id = ?",
            arrayOf(lines[0].lyricLineId),
        )

        assertEquals(GrammarPackState.READY, source.observeState(trackId).first())
    }

    @Test
    fun anInvalidTimingLineDoesNotCountAgainstCoverage() = runBlocking {
        // The detail screen never renders an invalid-timing line, so it must not
        // be part of "the lines that need covering" either.
        trackDao.insertLyricLines(listOf(invalidTimingLine(3, "Untimed line")))
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val lines = trackDao.observeLyricLines(trackId).first()
        val readable = lines.filter { it.validityState != LyricLineValidityState.INVALID_TIMING.storageKey }
        importPack(readable.map { persistedLine(it, "tense") })

        // The fingerprint still covers all three lines (as the import does), but
        // coverage only needs the two readable ones, so the pack is complete.
        assertEquals(GrammarPackState.READY, source.observeState(trackId).first())
    }

    @Test
    fun theStateFlowEmitsAgainWhenThePackOrLyricsChange() = runBlocking {
        // A badge that only ever shows its first value would be worse than none,
        // so this pins the *reactivity*: the same Flow re-emits after a pack
        // import and again after a lyric edit.
        val source = RoomGrammarPackStateSource(database.grammarPackDao(), trackDao)
        val received = Channel<GrammarPackState>(Channel.UNLIMITED)
        val job = launch { source.observeState(trackId).collect { received.send(it) } }
        try {
            assertEquals(GrammarPackState.NONE, awaitState(received, GrammarPackState.NONE))

            val lines = trackDao.observeLyricLines(trackId).first()
            importPack(lines.map { persistedLine(it, "tense") })
            assertEquals(GrammarPackState.READY, awaitState(received, GrammarPackState.READY))

            // Observers are notified when a write commits inside a Room
            // transaction; a bare execSQL bypasses that, so wrapping the edit
            // is what lets the already-collecting flow see the new text.
            database.runInTransaction {
                database.openHelper.writableDatabase.execSQL(
                    "UPDATE lyric_lines SET normalizedText = ?, lineKey = ? WHERE id = ?",
                    arrayOf("Sing it differently", "en|Sing it differently|1", lines[1].lyricLineId),
                )
            }
            assertEquals(GrammarPackState.STALE, awaitState(received, GrammarPackState.STALE))
        } finally {
            job.cancel()
        }
    }

    /** Waits for [expected] on the collected flow, failing if nothing arrives. */
    private suspend fun awaitState(
        received: ReceiveChannel<GrammarPackState>,
        expected: GrammarPackState,
    ): GrammarPackState {
        val seen = mutableListOf<GrammarPackState>()
        try {
            return withTimeout(STATE_TIMEOUT_MS) {
                // Later emissions may pass through; keep reading until the one
                // the change should produce arrives (or the timeout fails us).
                var next = received.receive()
                seen += next
                while (next != expected) {
                    next = received.receive()
                    seen += next
                }
                next
            }
        } catch (cancelled: TimeoutCancellationException) {
            throw AssertionError("timed out waiting for $expected, emitted=$seen", cancelled)
        }
    }

    private suspend fun importPack(persistedLines: List<GrammarLinePersistence>) {
        val lines = trackDao.observeLyricLines(trackId).first()
        database.grammarPackDao().applyImportForVersion(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            metadata = GrammarPackMetadata(
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
                model = "model-x",
                promptVersion = "grammar-request-v2",
                explanationLanguage = "zh",
                lyricsFingerprint = lyricsFingerprintOf(lines),
                trackFingerprint = TRACK_FINGERPRINT,
                primaryLanguage = "en",
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = NOW,
            ),
            importedAt = IMPORTED_AT,
            lines = persistedLines,
        )
    }

    private fun persistedLine(line: LyricLineEntity, type: String) = GrammarLinePersistence(
        lineKey = line.lineKey,
        lineOrder = line.lineOrder,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = listOf(
            GrammarPointPersistence(
                type = type,
                quote = line.normalizedText.substringBefore(' '),
                explanation = "A point about ${line.normalizedText}.",
                order = 1,
            ),
        ),
    )

    private fun lyricLine(
        order: Int,
        text: String,
        validityState: String = LyricLineValidityState.VALID.storageKey,
        startTimeMs: Long = order * 1_000L,
        endTimeMs: Long = (order + 1) * 1_000L,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = startTimeMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = startTimeMs,
        endTimeMs = endTimeMs,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = validityState,
        lineKey = LineKey.of("en", text, 1),
    )

    /** A line the detail screen refuses to render: zero-length timing. */
    private fun invalidTimingLine(order: Int, text: String) = lyricLine(
        order = order,
        text = text,
        validityState = LyricLineValidityState.INVALID_TIMING.storageKey,
        startTimeMs = order * 1_000L,
        endTimeMs = order * 1_000L,
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val IMPORTED_AT = 1_700_000_100_000L
        const val CREATED_AT = 1_699_999_900_000L
        const val TRACK_UUID = "55555555-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-state-track"
        const val STATE_TIMEOUT_MS = 5_000L
    }
}
