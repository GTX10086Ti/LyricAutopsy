package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackDao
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.11 against a real Room database: two batch documents are merged into one
 * song-level pack and committed by the same atomic write T14.9 uses.
 *
 * The failure writer poisons the second accepted line with a duplicate
 * `pointKey`, so the DAO's real unique index rejects the whole transaction. That
 * is how AC4 is proven honestly: no fake rollback, the three tables must be
 * byte-for-byte the old pack.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackMergeIntegrationTest {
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
    fun twoBatchesMergeIntoOneSongLevelPackAndWriteOnce() = runBlocking {
        seedOldPack()

        val result = batchCoordinator(RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = NEW_IMPORTED_AT)).import(
            listOf(
                documentFor(batchIndex = 1, packLines = listOf(line0Batch())),
                documentFor(batchIndex = 2, packLines = listOf(line1Batch())),
            ),
        )

        val imported = result as? GrammarPackBatchImportResult.Imported
        assertNotNull("expected an imported merge, got $result", imported)
        // One pack, both lyric lines, four unique point identities.
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(4, count("grammar_pack_points"))
        val stored = dao.pointsForTrack(trackId)
        val keys = stored.map { grammarPointKey(it.lineKey, it.type, it.quote, it.order) }
        assertEquals(4, keys.size)
        assertEquals(4, keys.toSet().size)
        // The stored pack is song-level: no single batch index, total 2.
        val pack = dao.observePack(TRACK_UUID).first()!!
        assertNull(pack.batchIndex)
        assertEquals(2, pack.batchTotal)
        assertEquals(imported!!.merged.pack.manifest.model, pack.model)
    }

    @Test
    fun aFailedMergeWritePreservesTheExistingValidPack() = runBlocking {
        seedOldPack()
        val before = snapshot()
        val oldPackEntity = dao.observePack(TRACK_UUID).first()!!
        val oldPoints = dao.pointsForTrack(trackId)

        val result = batchCoordinator(FailingSecondLineWriter(dao, NEW_IMPORTED_AT)).import(
            listOf(
                documentFor(batchIndex = 1, packLines = listOf(line0Batch())),
                documentFor(batchIndex = 2, packLines = listOf(line1Batch())),
            ),
        )

        val failed = result as? GrammarPackBatchImportResult.Failed
        assertNotNull("expected a failed write, got $result", failed)
        assertTrue(
            failed!!.cause.message.orEmpty().contains("UNIQUE") ||
                failed.cause.message.orEmpty().contains("constraint"),
        )
        // Every table is exactly the old pack, and the old hints are still readable.
        assertEquals(before, snapshot())
        assertEquals(1, count("grammar_packs"))
        assertEquals(2, count("grammar_pack_lines"))
        assertEquals(3, count("grammar_pack_points"))
        assertEquals(oldPackEntity, dao.observePack(TRACK_UUID).first())
        assertEquals(oldPoints, dao.pointsForTrack(trackId))
        assertEquals("old-model", dao.observePack(TRACK_UUID).first()!!.model)
    }

    @Test
    fun aMissingBatchLeavesTheUncoveredLinePartial() = runBlocking {
        val result = batchCoordinator(RoomGrammarPackAtomicWriter(dao, versionUuid = TRACK_UUID, importedAt = NEW_IMPORTED_AT)).import(
            listOf(documentFor(batchIndex = 1, packLines = listOf(line0Batch()))),
        )

        val imported = result as? GrammarPackBatchImportResult.Imported
        assertNotNull("expected an imported partial pack, got $result", imported)
        assertTrue(imported!!.preview.uncoveredLineCount >= 1)
        // The second lyric line has no hint, so the stored pack is genuinely partial.
        val source = RoomGrammarPackStateSource(dao, trackDao)
        assertEquals(GrammarPackState.PARTIAL, source.observeState(trackId).first())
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

    private fun batchCoordinator(writer: GrammarPackAtomicWriter) = GrammarPackBatchImportCoordinator(
        writer = writer,
        trackId = trackId,
        expectation = expectation(),
        currentLines = lines,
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

    private fun manifest(model: String, generatedAt: Long, batchIndex: Int?, batchTotal: Int?) =
        GrammarPackManifest(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            trackFingerprint = TRACK_FINGERPRINT,
            lyricsFingerprint = lyricsFingerprintOf(lines),
            primaryLanguage = "en",
            promptVersion = "prompt-v1",
            model = model,
            explanationLanguage = "zh",
            generatedAt = generatedAt,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        )

    private fun oldPack() = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = manifest("old-model", NOW, batchIndex = 1, batchTotal = 1),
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

    private fun line0Batch() = GrammarLine(
        lineKey = lines[0].lineKey,
        text = lines[0].normalizedText,
        textHash = textHash(lines[0].normalizedText),
        language = "en",
        points = listOf(
            grammarPoint("article", "world", 1),
            grammarPoint("tense", "Hello", 2),
        ),
    )

    private fun line1Batch() = GrammarLine(
        lineKey = lines[1].lineKey,
        text = lines[1].normalizedText,
        textHash = textHash(lines[1].normalizedText),
        language = "en",
        points = listOf(
            grammarPoint("modal", "Sing it", 1),
            grammarPoint("collocation", "again", 2),
        ),
    )

    private fun grammarPoint(type: String, quote: String, order: Int) = GrammarPoint(
        type = type,
        quote = quote,
        explanation = "A point about $quote.",
        order = order,
    )

    private fun documentFor(batchIndex: Int, packLines: List<GrammarLine>): String {
        val pack = GrammarPack(
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            manifest = manifest("merged-model", NOW + 5_000L, batchIndex = batchIndex, batchTotal = 2),
            lines = packLines,
        )
        return packJson(pack)
    }

    private fun packJson(pack: GrammarPack): String {
        val manifest = pack.manifest
        val packLines = pack.lines.joinToString(",\n") { line ->
            """
            |    {
            |      "lineKey": "${line.lineKey}",
            |      "text": "${line.text.orEmpty()}",
            |      "textHash": "${line.textHash.orEmpty()}",
            |      "language": "${line.language.orEmpty()}",
            |      "points": [${line.points.joinToString(", ") { point ->
                """{"type":"${point.type}","quote":"${point.quote}","explanation":"${point.explanation}","order":${point.order}}"""
            }}]
            |    }
            """.trimMargin()
        }
        return """
        {
          "format": "$GRAMMAR_PACK_FORMAT",
          "schemaVersion": ${pack.schemaVersion},
          "manifest": {
            "trackExternalUuid": "${manifest.trackExternalUuid}",
            "versionUuid": "${manifest.versionUuid.orEmpty()}",
            "trackFingerprint": "${manifest.trackFingerprint}",
            "lyricsFingerprint": "${manifest.lyricsFingerprint}",
            "primaryLanguage": "${manifest.primaryLanguage.orEmpty()}",
            "promptVersion": "${manifest.promptVersion.orEmpty()}",
            "model": "${manifest.model.orEmpty()}",
            "explanationLanguage": "${manifest.explanationLanguage.orEmpty()}",
            "generatedAt": ${manifest.generatedAt ?: "null"},
            "batchIndex": ${manifest.batchIndex ?: "null"},
            "batchTotal": ${manifest.batchTotal ?: "null"}
          },
          "lines": [
        $packLines
          ]
        }
        """.trimIndent()
    }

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
        val packs: List<com.lyricautopsy.app.data.GrammarPackEntity>,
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
        const val CREATED_AT = 1_699_999_900_000L
        const val TRACK_UUID = "99999999-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-merge-integration-track"
    }
}
