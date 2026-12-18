package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GrammarLinePersistence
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.9 acceptance criteria against a real Room database.
 *
 * The failure writer deliberately duplicates a point identity in the second
 * accepted line, so the DAO's real unique index rejects it. Because
 * [GrammarPackDao.applyImportForVersion] is one Room transaction, the provenance update
 * and the first line's replacement must both disappear; no fake rollback is
 * used here.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackAtomicImportTest {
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
            lyricLine(1, "Hello world"),
            lyricLine(2, "Sing it again"),
        )
        trackDao.insertLyricLines(lines)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun writeFailureRollsBackAllThreeTables() = runBlocking {
        seedOldPack()
        val before = snapshot()

        val result = coordinator(FailingSecondLineWriter(dao, NEW_IMPORTED_AT)).import(newPack())

        val failed = result as? GrammarPackAtomicImportResult.Failed
        assertNotNull("expected a failed write, got $result", failed)
        assertTrue(failed!!.cause.message.orEmpty().contains("UNIQUE") || failed.cause.message.orEmpty().contains("constraint"))
        // Provenance, lines and points must all be byte-for-byte the old pack.
        assertEquals(before, snapshot())
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(3, count("grammar_pack_points"))
    }

    @Test
    fun reimportDoesNotDuplicatePoints() = runBlocking {
        seedOldPack()
        val before = snapshot()
        val expectedKeys = before.points.map { it.pointKey }.toSet()

        val result = coordinator(
            RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = OLD_IMPORTED_AT + 1_000L),
        ).import(oldPack())

        assertTrue("expected an imported pack, got $result", result is GrammarPackAtomicImportResult.Imported)
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(3, count("grammar_pack_points"))
        val after = snapshot()
        assertEquals(expectedKeys, after.points.map { it.pointKey }.toSet())
        assertEquals(before.points.size, after.points.size)
        assertEquals(3, dao.pointsForTrack(trackId).size)
        assertEquals(
            3,
            dao.pointsForTrack(trackId).distinctBy { grammarPointKey(it.lineKey, it.type, it.quote, it.order) }.size,
        )
    }

    @Test
    fun previousValidPackRemainsUsableAfterFailure() = runBlocking {
        seedOldPack()
        val oldEntity = dao.observePack(TRACK_UUID).first()!!
        val oldPoints = dao.pointsForTrack(trackId)
        assertTrue(oldPoints.isNotEmpty())

        val result = coordinator(FailingSecondLineWriter(dao, NEW_IMPORTED_AT)).import(newPack())

        assertTrue("expected a failed write, got $result", result is GrammarPackAtomicImportResult.Failed)
        assertEquals(oldEntity, dao.observePack(TRACK_UUID).first())
        assertEquals(oldPoints, dao.pointsForTrack(trackId))
        assertEquals("old-model", dao.observePack(TRACK_UUID).first()!!.model)
    }

    @Test
    fun aFailedImportCanBeRetriedSafely() = runBlocking {
        seedOldPack()
        val before = snapshot()

        val failed = coordinator(FailingSecondLineWriter(dao, NEW_IMPORTED_AT)).import(newPack())
        assertTrue("expected a failed write, got $failed", failed is GrammarPackAtomicImportResult.Failed)
        assertEquals(before, snapshot())

        val retried = coordinator(
            RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = RETRY_IMPORTED_AT),
        ).import(newPack())
        val imported = retried as? GrammarPackAtomicImportResult.Imported
        assertNotNull("expected a successful retry, got $retried", imported)

        val finalPack = dao.observePack(TRACK_UUID).first()!!
        assertEquals("new-model", finalPack.model)
        assertEquals(RETRY_IMPORTED_AT, finalPack.importedAt)
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(2, count("grammar_pack_points"))
        val stored = dao.pointsForTrack(trackId)
        assertEquals(imported!!.preview.validPointCount, stored.size)
        assertFalse(stored.any { it.quote == "Hello" || it.quote == "Sing it" })
        assertEquals(
            setOf(
                grammarPointKey(lines[0].lineKey, "article", "world", 1),
                grammarPointKey(lines[1].lineKey, "tense", "again", 1),
            ),
            stored.map { grammarPointKey(it.lineKey, it.type, it.quote, it.order) }.toSet(),
        )
    }

    private suspend fun seedOldPack() {
        val result = coordinator(
            RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = OLD_IMPORTED_AT),
        ).import(oldPack())
        assertTrue("seeding failed: $result", result is GrammarPackAtomicImportResult.Imported)
    }

    private fun coordinator(writer: GrammarPackAtomicWriter) = GrammarPackImportCoordinator(
        writer = writer,
        trackId = trackId,
        expectation = expectation(lines),
        currentLines = lines,
    )

    private fun expectation(currentLines: List<LyricLineEntity>) = GrammarPackExpectation(
        trackExternalUuid = TRACK_UUID,
        versionUuid = TRACK_UUID,
        trackFingerprint = TRACK_FINGERPRINT,
        lyricsFingerprint = lyricsFingerprintOf(currentLines),
        primaryLanguage = "en",
        targetIsActive = true,
        matchingVersionUuids = setOf(TRACK_UUID),
    )

    private fun oldPack() = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = manifest("old-model", "old-prompt", NOW),
        lines = listOf(
            GrammarLine(
                lineKey = lines[0].lineKey,
                text = lines[0].normalizedText,
                textHash = textHash(lines[0].normalizedText),
                language = "en",
                points = listOf(
                    grammarPoint("tense", "Hello", 1),
                    grammarPoint("collocation", "world", 2),
                ),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = "en",
                points = listOf(grammarPoint("modal", "Sing it", 1)),
            ),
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
                points = listOf(grammarPoint("article", "world", 1)),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = "en",
                points = listOf(grammarPoint("tense", "again", 1)),
            ),
        ),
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
            batchIndex = 1,
            batchTotal = 1,
        )

    private fun grammarPoint(type: String, quote: String, order: Int) = GrammarPoint(
        type = type,
        quote = quote,
        explanation = "A point about $quote.",
        order = order,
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

    /** Injects a real unique-index failure in the second accepted line. */
    private class FailingSecondLineWriter(
        private val dao: GrammarPackDao,
        private val importedAt: Long,
    ) : GrammarPackAtomicWriter {
        override suspend fun write(
            trackId: Long,
            pack: GrammarPack,
            lines: List<GrammarLinePersistence>,
        ): Long {
            val poisoned = lines.mapIndexed { index, line ->
                if (index == 1) {
                    val duplicate = line.points.first().copy(explanation = "Injected duplicate pointKey")
                    line.copy(points = line.points + duplicate)
                } else {
                    line
                }
            }
            return GrammarPackRoomSink(dao, pack, versionUuid = TRACK_UUID, importedAt = importedAt).commitAll(trackId, poisoned)
        }
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val OLD_IMPORTED_AT = 1_700_000_100_000L
        const val NEW_IMPORTED_AT = 1_700_000_200_000L
        const val RETRY_IMPORTED_AT = 1_700_000_300_000L
        const val CREATED_AT = 1_699_999_900_000L
        const val TRACK_UUID = "44444444-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-atomic-import-track"
    }
}
