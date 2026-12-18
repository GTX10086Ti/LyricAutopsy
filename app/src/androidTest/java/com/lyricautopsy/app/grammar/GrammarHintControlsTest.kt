package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarHintRow
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackMetadata
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T15 on a real Room database: the hint read, the hidden-marker write and the
 * pack delete.
 *
 * The pack is seeded through ticket 14's own [GrammarPackDao.applyImportForVersion], so every
 * "before" snapshot is the shape production really stores. AC4 ("user overrides
 * do not mutate source packs") is proved by comparing full rows of all three
 * pack tables — ids included — before and after a hide and a restore, not by
 * counting rows, so a changed explanation or a re-derived `pointKey` would be
 * caught too.
 */
@RunWith(AndroidJUnit4::class)
class GrammarHintControlsTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var packDao: GrammarPackDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var actions: RoomGrammarHintControlActions
    private lateinit var lines: List<LyricLineEntity>
    private var trackId: Long = 0L
    private var otherTrackId: Long = 0L

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        packDao = database.grammarPackDao()
        userContentDao = database.userContentDao()
        actions = RoomGrammarHintControlActions(
            packDao,
            UserContentRepositoryImpl(userContentDao, database.lexemeDao()),
            database,
        )
        trackId = trackDao.insertTrack(track(TRACK_UUID, "Midnight Static"))
        otherTrackId = trackDao.insertTrack(track(OTHER_TRACK_UUID, "Other Song"))
        lines = listOf(
            line(trackId, order = 1, text = "Hello world"),
            line(trackId, order = 2, text = "Sing it again"),
            line(trackId, order = 3, text = "Fade to black"),
        )
        trackDao.insertLyricLines(lines)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun hintsComeBackInLyricOrderWithTheirStoredPointKeys() = runBlocking {
        importPack(trackId, TRACK_UUID)

        val hints = packDao.observeHintsForTrack(trackId).first()

        // Line order decides the list order, so the hints read top-to-bottom like
        // the lyrics do; the point order only sorts inside one line (the first
        // line carries two hints, so its number appears twice).
        assertEquals(listOf(1, 1, 2, 3), hints.map { it.lineOrder })
        assertEquals(
            listOf(
                lines[0].lineKey,
                lines[0].lineKey,
                lines[1].lineKey,
                lines[2].lineKey,
            ),
            hints.map { it.lineKey },
        )
        assertEquals(
            listOf(
                grammarPointKey(lines[0].lineKey, "tense", "Hello", 1),
                grammarPointKey(lines[0].lineKey, "collocation", "world", 2),
                grammarPointKey(lines[1].lineKey, "modal", "Sing it", 1),
                grammarPointKey(lines[2].lineKey, "article", "Fade", 1),
            ),
            hints.map { it.pointKey },
        )
        // The quote and explanation are the stored ones, not a re-parse of them.
        val hello = hints.first()
        assertEquals("tense", hello.type)
        assertEquals("Hello", hello.quote)
        assertEquals("hello as a greeting", hello.explanation)
    }

    @Test
    fun hidingAndRestoringAPointLeavesThePackTablesByteForByte() = runBlocking {
        importPack(trackId, TRACK_UUID)
        val before = snapshot()
        val target = packDao.observeHintsForTrack(trackId).first().first()

        actions.setHidden(trackId, TRACK_UUID, target.lineKey, target.pointKey, hidden = true)

        // AC4: the source layer is untouched, the override layer gained one row.
        assertEquals("AC4: hiding must not rewrite the pack", before, snapshot())
        assertEquals(
            listOf(target.pointKey),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
        assertEquals(1, count("hidden_grammar_points"))
        // The hint itself is still returned: hidden means "do not show by
        // default", not "delete", so a restore needs no re-import.
        assertEquals(
            before.points.size,
            packDao.observeHintsForTrack(trackId).first().size,
        )

        actions.setHidden(trackId, TRACK_UUID, target.lineKey, target.pointKey, hidden = false)

        assertEquals("AC4: restoring must not rewrite the pack", before, snapshot())
        assertEquals(
            emptyList<String>(),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
        assertEquals(0, count("hidden_grammar_points"))
    }

    @Test
    fun hiddenKeysBelongToTheirOwnSongOnly() = runBlocking {
        importPack(trackId, TRACK_UUID)
        val target = packDao.observeHintsForTrack(trackId).first().first()

        actions.setHidden(trackId, TRACK_UUID, target.lineKey, target.pointKey, hidden = true)

        // A second song with the same structure must not inherit the marker: the
        // key is the track's external UUID, which no other song shares.
        assertEquals(
            listOf(target.pointKey),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
        assertEquals(
            emptyList<String>(),
            userContentDao.observeHiddenGrammarPointKeys(OTHER_TRACK_UUID).first(),
        )
        assertEquals(emptyList<GrammarHintRow>(), packDao.observeHintsForTrack(otherTrackId).first())
    }

    @Test
    fun deletingThePackEmptiesItsThreeTablesTheHintListAndTheHiddenMarkers() = runBlocking {
        importPack(trackId, TRACK_UUID)
        val target = packDao.observeHintsForTrack(trackId).first().first()
        actions.setHidden(trackId, TRACK_UUID, target.lineKey, target.pointKey, hidden = true)
        assertTrue(packDao.observeHintsForTrack(trackId).first().isNotEmpty())
        assertEquals(1, count("hidden_grammar_points"))

        actions.deletePack(trackId, TRACK_UUID)

        // One statement plus the existing cascade: no orphan line or point.
        assertEquals(0, count("grammar_packs"))
        assertEquals(0, count("grammar_pack_lines"))
        assertEquals(0, count("grammar_pack_points"))
        assertEquals(emptyList<GrammarHintRow>(), packDao.observeHintsForTrack(trackId).first())
        // The markers live in a table with no FK to the pack, so the delete must
        // clear them explicitly: otherwise a re-import would silently inherit the
        // old hidden set.
        assertEquals(0, count("hidden_grammar_points"))
        assertEquals(
            emptyList<String>(),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
    }

    @Test
    fun aStaleTargetVersionIsRejectedWithoutTouchingPackOrMarkers() = runBlocking {
        importPack(trackId, TRACK_UUID)
        val target = packDao.observeHintsForTrack(trackId).first().first()
        actions.setHidden(trackId, TRACK_UUID, target.lineKey, target.pointKey, hidden = true)
        val before = snapshot()
        val foreignVersion = "eeeeeeee-1111-2222-3333-444444444444"

        // A version the Song does not own is refused before any write, and the
        // real transaction path leaves the pack and its marker untouched.
        assertTrue(
            runCatching {
                actions.setHidden(trackId, foreignVersion, target.lineKey, target.pointKey, hidden = false)
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { actions.deletePack(trackId, foreignVersion) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertEquals(before, snapshot())
        assertEquals(1, count("hidden_grammar_points"))
        assertEquals(
            listOf(target.pointKey),
            userContentDao.observeHiddenGrammarPointKeys(TRACK_UUID).first(),
        )
    }

    // ------------------------------------------------------------------
    // Fixtures and helpers
    // ------------------------------------------------------------------

    private fun track(externalUuid: String, title: String) = TrackEntity(
        externalUuid = externalUuid,
        title = title,
        artist = "Paper Satellites",
        durationMs = null,
        primaryLanguage = "en",
        sourceFingerprint = "fingerprint-$externalUuid",
        createdAt = CREATED_AT,
    )

    private fun line(trackId: Long, order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of("en", text, 1),
    )

    /** Seeds the pack through the production import seam, not hand-written rows. */
    private suspend fun importPack(trackId: Long, trackExternalUuid: String) {
        val metadata = GrammarPackMetadata(
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
            model = "hint-model",
            promptVersion = "prompt-hint-v1",
            explanationLanguage = "zh",
            lyricsFingerprint = lyricsFingerprintOf(lines),
            trackFingerprint = "fingerprint-$trackExternalUuid",
            primaryLanguage = "en",
            batchIndex = 1,
            batchTotal = 1,
            packGeneratedAt = NOW - 1_000L,
        )
        val imported = listOf(
            packLine(
                lines[0],
                listOf(
                    point(order = 1, type = "tense", quote = "Hello", explanation = "hello as a greeting"),
                    point(order = 2, type = "collocation", quote = "world", explanation = "hello world"),
                ),
            ),
            packLine(lines[1], listOf(point(order = 1, type = "modal", quote = "Sing it"))),
            packLine(lines[2], listOf(point(order = 1, type = "article", quote = "Fade"))),
        )
        packDao.applyImportForVersion(
            trackExternalUuid = trackExternalUuid,
            versionUuid = trackExternalUuid,
            metadata = metadata,
            importedAt = IMPORTED_AT,
            lines = imported,
        )
    }

    private fun packLine(line: LyricLineEntity, points: List<GrammarPointPersistence>) =
        GrammarLinePersistence(
            lineKey = line.lineKey,
            lineOrder = line.lineOrder,
            text = line.normalizedText,
            textHash = textHash(line.normalizedText),
            language = line.language,
            points = points,
        )

    private fun point(
        order: Int,
        type: String,
        quote: String,
        explanation: String = "hint about \"$quote\"",
    ) = GrammarPointPersistence(type = type, quote = quote, explanation = explanation, order = order)

    /** Every row of the three pack tables, ids included: equality is AC4's proof. */
    private suspend fun snapshot(): PackSnapshot {
        val pack = packDao.observePack(TRACK_UUID).first()
        val storedLines = if (pack == null) emptyList() else packDao.observeLines(pack.id).first()
        return PackSnapshot(
            packs = listOfNotNull(pack),
            lines = storedLines,
            points = storedLines.flatMap { packDao.observePoints(it.id).first() },
        )
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM `$table`", emptyArray())
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private data class PackSnapshot(
        val packs: List<GrammarPackEntity>,
        val lines: List<GrammarPackLineEntity>,
        val points: List<GrammarPackPointEntity>,
    )

    private companion object {
        const val TRACK_UUID = "cccccccc-1111-2222-3333-444444444444"
        const val OTHER_TRACK_UUID = "dddddddd-1111-2222-3333-444444444444"
        const val CREATED_AT = 1_699_999_900_000L
        const val IMPORTED_AT = 1_700_000_100_000L
        const val NOW = 1_700_000_000_000L
    }
}
