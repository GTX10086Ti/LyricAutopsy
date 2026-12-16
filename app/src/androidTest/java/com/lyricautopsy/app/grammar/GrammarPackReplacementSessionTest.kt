package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.12 acceptance criteria against a real Room database.
 *
 * The old pack is seeded through T14.9's own atomic import, so "before" and
 * "after" are the shapes the app really stores. Every no-write assertion compares
 * a full snapshot of the three pack tables **and** the provenance row's
 * `importedAt`, which is what a silent overwrite would change first.
 *
 * The new pack changes one explanation, adds one point and drops one, and says
 * nothing about the third line — so both halves of the removal rule are covered
 * by one fixture: a point of a named line is removed, while a whole unnamed line
 * keeps its hints.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackReplacementSessionTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var dao: GrammarPackDao
    private lateinit var lines: List<LyricLineEntity>
    private var trackId: Long = 0L

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        dao = database.grammarPackDao()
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
        lines = listOf(
            lyricLine(1, "Hello world again"),
            lyricLine(2, "Sing it one more time"),
            lyricLine(3, "Nothing here"),
        )
        trackDao.insertLyricLines(lines)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun preparingAReplacementWritesNothing() = runBlocking {
        seedOldPack()
        val before = snapshot()

        val result = session().prepare(newPack())

        assertTrue("expected a ready preview, got $result", result is GrammarPackReplacementResult.Ready)
        assertEquals(before, snapshot())
        assertEquals(OLD_IMPORTED_AT, dao.observePack(TRACK_UUID).first()!!.importedAt)
        assertEquals(1, count("grammar_packs"))
        assertEquals(3, count("grammar_pack_lines"))
        assertEquals(4, count("grammar_pack_points"))
    }

    @Test
    fun thePreviewNamesEveryDifference() = runBlocking {
        seedOldPack()

        val ready = session().prepare(newPack()) as? GrammarPackReplacementResult.Ready
        assertNotNull("expected a ready preview", ready)
        val diff = ready!!.diff

        // Two points the old pack never had: one on the reworded line, one on the
        // line whose only old point the new pack dropped.
        assertEquals(listOf("again", "time"), diff.added.map { it.quote })
        assertEquals(listOf("world"), diff.replaced.map { it.after.quote })
        assertEquals("old world", diff.replaced.single().before.explanation)
        assertEquals("new world", diff.replaced.single().after.explanation)
        assertEquals(listOf("Sing it"), diff.removed.map { it.quote })
        // "Hello" is the one verdict the panel must not report as a change.
        assertEquals(1, diff.unchangedCount)
        // The pack says nothing about the third line, so its hints are kept.
        assertEquals(1, diff.untouchedLineCount)
        assertTrue(diff.isEmpty.not())
    }

    @Test
    fun cancellingLeavesTheCurrentPackUntouched() = runBlocking {
        seedOldPack()
        val before = snapshot()
        val session = session()

        val ready = session.prepare(newPack())
        assertTrue("expected a ready preview, got $ready", ready is GrammarPackReplacementResult.Ready)
        // Cancelling is not calling confirm(); the session must have no other path
        // that writes, so the database is exactly what it was before prepare().
        assertEquals(before, snapshot())
        assertEquals(OLD_IMPORTED_AT, dao.observePack(TRACK_UUID).first()!!.importedAt)
    }

    @Test
    fun confirmingReplacesThePointsAndStampsTheImportTime() = runBlocking {
        seedOldPack()
        val session = session(now = { FIXED_AT })

        val ready = session.prepare(newPack()) as? GrammarPackReplacementResult.Ready
        assertNotNull("expected a ready preview", ready)

        val confirmation = session.confirm()
        val replaced = confirmation as? GrammarPackReplacementResult.Replaced
        assertNotNull("expected a replacement, got $confirmation", replaced)
        assertEquals(FIXED_AT, replaced!!.importedAt)
        assertEquals(ready!!.diff, replaced.diff)

        val pack = dao.observePack(TRACK_UUID).first()!!
        assertEquals(FIXED_AT, pack.importedAt)
        assertNotEquals(OLD_IMPORTED_AT, pack.importedAt)
        // Provenance moves with the replacement, not only the timestamp.
        assertEquals("new-model", pack.model)
        assertEquals("new-prompt", pack.promptVersion)

        val stored = dao.pointsForTrack(trackId)
        assertEquals(
            mapOf(
                grammarPointKey(lines[0].lineKey, "tense", "Hello", 1) to "old hello",
                grammarPointKey(lines[0].lineKey, "collocation", "world", 2) to "new world",
                grammarPointKey(lines[0].lineKey, "article", "again", 3) to "new again",
                grammarPointKey(lines[1].lineKey, "preposition", "time", 1) to "new time",
                // The third line was named by no pack line: T14.8 keeps it.
                grammarPointKey(lines[2].lineKey, "article", "Nothing", 1) to "old nothing",
            ),
            stored.associate { row ->
                grammarPointKey(row.lineKey, row.type, row.quote, row.order) to row.explanation
            },
        )
        assertTrue("the dropped point must be gone", stored.none { it.quote == "Sing it" })
        assertEquals(1, count("grammar_packs"))
    }

    @Test
    fun confirmingWithoutAPreviewWritesNothing() = runBlocking {
        seedOldPack()
        val before = snapshot()

        val result = session(now = { FIXED_AT }).confirm()

        val failed = result as? GrammarPackReplacementResult.Failed
        assertNotNull("expected a refusal, got $result", failed)
        assertEquals("尚未计算替换预览", failed!!.reason)
        assertEquals(before, snapshot())
    }

    private suspend fun seedOldPack() {
        val result = GrammarPackImportCoordinator(
            writer = RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = OLD_IMPORTED_AT),
            trackId = trackId,
            expectation = expectation(),
            currentLines = lines,
        ).import(oldPack())
        assertTrue("seeding failed: $result", result is GrammarPackAtomicImportResult.Imported)
    }

    private fun session(now: () -> Long = { FIXED_AT }) = GrammarPackReplacementSession(
        dao = dao,
        // A Room writer built from the confirmation stamp: the same value the
        // Replaced result reports back, which is what AC4 asserts. Tests that
        // want a spy would pass { _ -> fakeWriter } instead.
        writerFor = { ts -> RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = ts) },
        trackId = trackId,
        expectation = expectation(),
        currentLines = lines,
        now = now,
    )

    private fun expectation() = GrammarPackExpectation(
        trackExternalUuid = TRACK_UUID,
        versionUuid = TRACK_UUID,
        trackFingerprint = TRACK_FINGERPRINT,
        lyricsFingerprint = lyricsFingerprintOf(lines),
        primaryLanguage = "en",
        targetIsActive = true,
        matchingVersionUuids = setOf(TRACK_UUID),
    )

    private fun oldPack() = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = manifest("old-model", "old-prompt", NOW),
        lines = listOf(
            packLine(lines[0], listOf("tense" to "Hello", "collocation" to "world"), "old"),
            packLine(lines[1], listOf("modal" to "Sing it"), "old"),
            packLine(lines[2], listOf("article" to "Nothing"), "old"),
        ),
    )

    private fun newPack() = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = manifest("new-model", "new-prompt", NOW + 5_000L),
        lines = listOf(
            GrammarLine(
                lineKey = lines[0].lineKey,
                text = lines[0].normalizedText,
                textHash = textHash(lines[0].normalizedText),
                language = "en",
                points = listOf(
                    // Wording unchanged.
                    GrammarPoint("tense", "Hello", "old hello", 1),
                    // Same identity, new wording: a replacement.
                    GrammarPoint("collocation", "world", "new world", 2),
                    // A point the old pack never had.
                    GrammarPoint("article", "again", "new again", 3),
                ),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = "en",
                // Only this point survives, so "Sing it" is a removal.
                points = listOf(GrammarPoint("preposition", "time", "new time", 1)),
            ),
        ),
    )

    private fun packLine(
        line: LyricLineEntity,
        points: List<Pair<String, String>>,
        prefix: String,
    ) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = "en",
        points = points.mapIndexed { index, (type, quote) ->
            GrammarPoint(type, quote, "$prefix ${quote.lowercase()}", index + 1)
        },
    )

    private fun manifest(model: String, promptVersion: String, generatedAt: Long) =
        GrammarPackManifest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            trackFingerprint = TRACK_FINGERPRINT,
            lyricsFingerprint = lyricsFingerprintOf(lines),
            primaryLanguage = "en",
            promptVersion = promptVersion,
            model = model,
            explanationLanguage = "zh",
            generatedAt = generatedAt,
            batchIndex = null,
            batchTotal = null,
        )

    private fun lyricLine(order: Int, text: String) = LyricLineEntity(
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

    private suspend fun snapshot(): Snapshot {
        val pack = dao.observePack(TRACK_UUID).first()
        val storedLines = if (pack == null) emptyList() else dao.observeLines(pack.id).first()
        return Snapshot(
            packs = listOfNotNull(pack),
            lines = storedLines,
            points = storedLines.flatMap { dao.observePoints(it.id).first() },
        )
    }

    private fun count(table: String): Int = database.openHelper.readableDatabase
        .query("SELECT COUNT(*) FROM `$table`", emptyArray())
        .use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private data class Snapshot(
        val packs: List<GrammarPackEntity>,
        val lines: List<GrammarPackLineEntity>,
        val points: List<GrammarPackPointEntity>,
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val OLD_IMPORTED_AT = 1_700_000_100_000L
        const val FIXED_AT = 1_700_000_900_000L
        const val CREATED_AT = 1_699_999_900_000L
        const val TRACK_UUID = "66666666-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-replacement-session-track"
    }
}
