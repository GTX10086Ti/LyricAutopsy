package com.lyricautopsy.app.grammar

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.grammarPointKey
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
 * T14.13 — the Grammar Pack contract across the whole chain, on a real database.
 *
 * The unit-test suite pins each rule in isolation; these tests pin the combinations
 * an acceptance criterion names and that only a real Room transaction can prove:
 * success and partial coverage in one import, whole-pack rejection without a write,
 * staleness on a text edit and *not* on a re-time, a previewed replacement, a
 * merged multi-file import, and a write failure that leaves the old pack usable.
 *
 * The old pack is always seeded through T14.9's own atomic import, so every
 * "before" snapshot is the shape production really stores. Every no-write
 * assertion compares all three pack tables row by row, and every state assertion
 * reads the production `RoomGrammarPackStateSource`, so no test can quietly use a
 * derivation the app does not use.
 *
 * **This is an end-to-end contract matrix, not a replacement for the
 * module-level tests.** `GrammarPackImportIntegrationTest`,
 * `GrammarPackStateSourceTest`, `GrammarPackReplacementSessionTest` and their
 * siblings remain the first place fine-grained behaviour is stated; this suite
 * deliberately overlaps them where an acceptance criterion spans modules, so a
 * change inside one layer cannot pass its own test while breaking the chain the
 * learner relies on. Overlap is intentional and must not be "cleaned up" by
 * deleting either side.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackContractInstrumentedTest {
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
        trackId = trackDao.insertTrack(GrammarPackContractFixtures.track())
        lines = GrammarPackContractFixtures.threeLines(trackId)
        trackDao.insertLyricLines(lines)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    // ---------------------------------------------------------------------
    // 1. Full success chain: one document, one skipped point, PARTIAL state
    // ---------------------------------------------------------------------

    @Test
    fun fullChainImportsValidPointsSkipsTheBadQuoteAndReportsPartial() = runBlocking {
        val document = GrammarPackContractFixtures.document(
            GrammarPackContractFixtures.pack(
                lines = lines,
                packLines = listOf(
                    GrammarPackContractFixtures.packLine(
                        lines[0],
                        listOf(GrammarPackContractFixtures.point(quote = "Hello")),
                    ),
                    // The one bad quote: not a substring of "Sing it again".
                    GrammarPackContractFixtures.packLine(
                        lines[1],
                        listOf(GrammarPackContractFixtures.point(quote = "Goodbye")),
                    ),
                    GrammarPackContractFixtures.packLine(
                        lines[2],
                        listOf(GrammarPackContractFixtures.point(quote = "black")),
                    ),
                ),
            ),
        )

        val result = batchCoordinator().import(listOf(document))
        val imported = assertType<GrammarPackBatchImportResult.Imported>(result)

        assertEquals(listOf(lines[0].lineKey, lines[2].lineKey), imported.writtenLineKeys)
        assertEquals(2, imported.preview.validPointCount)
        assertEquals(1, imported.preview.invalidPointCount)
        assertEquals(1, GrammarPackContractFixtures.count(database, "grammar_packs"))
        assertEquals(2, GrammarPackContractFixtures.count(database, "grammar_pack_lines"))
        assertEquals(2, GrammarPackContractFixtures.count(database, "grammar_pack_points"))

        val stored = dao.pointsForTrack(trackId)
        assertEquals(2, stored.size)
        assertFalse("the refused quote must never land in storage", stored.any { it.quote == "Goodbye" })
        assertEquals(
            setOf(lines[0].lineKey, lines[2].lineKey),
            stored.map { it.lineKey }.toSet(),
        )
        // Two of three lines covered by a matching pack: PARTIAL, not READY.
        assertEquals(GrammarPackState.PARTIAL, currentState())
    }

    // ---------------------------------------------------------------------
    // 2. Wrong fingerprint: the whole document is rejected and nothing moves
    // ---------------------------------------------------------------------

    @Test
    fun aWrongLyricsFingerprintRejectsTheWholePackAndPreservesTheTables() = runBlocking {
        seedOldPack()
        val before = GrammarPackContractFixtures.snapshot(dao)

        val staleDocument = GrammarPackContractFixtures.document(
            GrammarPackContractFixtures.pack(
                lines = lines,
                packLines = listOf(GrammarPackContractFixtures.packLine(lines[0])),
            ),
            lyricsFingerprint = GrammarPackContractFixtures.STALE_FINGERPRINT,
        )

        val result = importCoordinator(GrammarPackContractFixtures.NEW_IMPORTED_AT).import(staleDocument)

        val rejected = assertType<GrammarPackAtomicImportResult.Rejected>(result)
        assertTrue(rejected.reason.contains("歌词已变化"))
        assertEquals("AC4: a rejection writes nothing", before, GrammarPackContractFixtures.snapshot(dao))
        assertEquals(
            GrammarPackContractFixtures.OLD_IMPORTED_AT,
            dao.observePack(GrammarPackContractFixtures.TRACK_UUID).first()!!.importedAt,
        )
    }

    // ---------------------------------------------------------------------
    // 3. Staleness: text changes stale it, timestamps do not
    // ---------------------------------------------------------------------

    @Test
    fun editingLyricTextMarksTheStoredPackStale() = runBlocking {
        seedPackCoveringEveryLine()
        assertEquals(GrammarPackState.READY, currentState())

        retagLine(order = 1, text = "Hello world, edited")

        assertEquals(GrammarPackState.STALE, currentState())
    }

    @Test
    fun retimingALyricLineLeavesTheStoredPackReady() = runBlocking {
        seedPackCoveringEveryLine()
        val fingerprintBefore = lyricsFingerprintOf(currentLines())
        assertEquals(GrammarPackState.READY, currentState())

        retimeLine(order = 1, startTimeMs = 15_000L, endTimeMs = 16_000L)

        // The fingerprint covers key/text/language only: a re-time changes none.
        assertEquals(fingerprintBefore, lyricsFingerprintOf(currentLines()))
        assertEquals(GrammarPackState.READY, currentState())
    }

    @Test
    fun changingOnlyTheLanguageMarksTheStoredPackStale() = runBlocking {
        seedPackCoveringEveryLine()
        val before = currentLines()
        assertEquals(GrammarPackState.READY, currentState())

        retagLanguage(order = 1, language = "ja")

        // Only the language (and the key derived from it) changed: text, order
        // and timings are untouched, so staleness isolates the spec's language
        // condition rather than repeating the text-edit case above.
        val after = currentLines()
        assertEquals(before.map { it.normalizedText }, after.map { it.normalizedText })
        assertEquals(before.map { it.lineOrder }, after.map { it.lineOrder })
        assertEquals(before.map { it.startTimeMs }, after.map { it.startTimeMs })
        assertEquals("ja", after.first { it.lineOrder == 1 }.language)
        assertEquals(GrammarPackState.STALE, currentState())
    }

    /**
     * T15 AC1, the third shape of a lyric change: moving a line.
     *
     * Text and language stay exactly as imported — only the order of two lines is
     * swapped — so this isolates the spec's "order" condition the same way the
     * language test isolates its own. A pack that stayed READY here would show
     * hints against the wrong lines.
     */
    @Test
    fun reorderingLyricLinesMarksTheStoredPackStale() = runBlocking {
        seedPackCoveringEveryLine()
        val before = currentLines()
        assertEquals(GrammarPackState.READY, currentState())

        reorderLines(first = 1, second = 2)

        // Same keys and same text, new positions: the row that used to be read
        // second is now read first. (The query sorts by `lineOrder`, so the
        // numbers themselves still read 1, 2, 3 — they are attached to different
        // lines, which is exactly what the fingerprint must notice.)
        val after = currentLines()
        assertEquals(lines.map { it.normalizedText }, before.map { it.normalizedText })
        assertEquals(before.map { it.lineKey }.sorted(), after.map { it.lineKey }.sorted())
        assertEquals(
            listOf("Sing it again", "Hello world", "Fade to black"),
            after.map { it.normalizedText },
        )
        assertEquals(GrammarPackState.STALE, currentState())
    }

    // ---------------------------------------------------------------------
    // 4. Re-import preview: nothing written until confirm, then a real replace
    // ---------------------------------------------------------------------

    @Test
    fun aReimportPreviewWritesNothingAndConfirmingReplacesWithFreshProvenance() = runBlocking {
        seedOldPack()
        val before = GrammarPackContractFixtures.snapshot(dao)

        val session = replacementSession()
        val prepared = session.prepare(newPack())
        val ready = assertType<GrammarPackReplacementResult.Ready>(prepared)

        val diff = ready.diff
        assertTrue("the new pack adds points", diff.added.isNotEmpty())
        assertEquals(1, diff.replaced.size)
        assertEquals("old world", diff.replaced.single().before.explanation)
        assertEquals("new world", diff.replaced.single().after.explanation)
        assertTrue("the dropped point is a removal", diff.removed.isNotEmpty())
        assertEquals(1, diff.untouchedLineCount)
        assertEquals("AC4: previewing writes nothing", before, GrammarPackContractFixtures.snapshot(dao))

        val confirmed = session.confirm()
        val replaced = assertType<GrammarPackReplacementResult.Replaced>(confirmed)
        assertEquals(GrammarPackContractFixtures.FIXED_AT, replaced.importedAt)

        val pack = dao.observePack(GrammarPackContractFixtures.TRACK_UUID).first()!!
        assertEquals(GrammarPackContractFixtures.FIXED_AT, pack.importedAt)
        assertEquals("new-model", pack.model)

        val stored = dao.pointsForTrack(trackId)
        assertEquals(
            mapOf(
                grammarPointKey(lines[0].lineKey, "tense", "Hello", 1) to "old hello",
                grammarPointKey(lines[0].lineKey, "collocation", "world", 2) to "new world",
                grammarPointKey(lines[0].lineKey, "article", "world", 3) to "new article",
                grammarPointKey(lines[1].lineKey, "preposition", "again", 1) to "new again",
                // Line 3 is named by no incoming pack line, so its hints survive.
                grammarPointKey(lines[2].lineKey, "article", "Fade", 1) to "old fade",
            ),
            stored.associate { row ->
                grammarPointKey(row.lineKey, row.type, row.quote, row.order) to row.explanation
            },
        )
        assertEquals(1, GrammarPackContractFixtures.count(database, "grammar_packs"))
    }

    // ---------------------------------------------------------------------
    // 5. Batch merge: two files become one pack with unique point keys
    // ---------------------------------------------------------------------

    @Test
    fun twoBatchDocumentsMergeIntoOnePackWithUniquePointKeys() = runBlocking {
        val documents = listOf(
            batchDocument(lines[0], batchIndex = 1, batchTotal = 2),
            batchDocument(lines[1], batchIndex = 2, batchTotal = 2),
        )

        val result = batchCoordinator().import(documents)
        val imported = assertType<GrammarPackBatchImportResult.Imported>(result)

        assertEquals(1, GrammarPackContractFixtures.count(database, "grammar_packs"))
        assertEquals(2, GrammarPackContractFixtures.count(database, "grammar_pack_lines"))
        assertEquals(2, GrammarPackContractFixtures.count(database, "grammar_pack_points"))

        val stored = dao.pointsForTrack(trackId)
        assertEquals(2, stored.size)
        assertEquals(stored.size, stored.map { grammarPointKey(it.lineKey, it.type, it.quote, it.order) }.distinct().size)
        assertEquals(documents.size, imported.merged.pack.manifest.batchTotal)
        assertEquals(null, imported.merged.pack.manifest.batchIndex)
        assertEquals(0, imported.merged.duplicateBatches)
    }

    // ---------------------------------------------------------------------
    // 6. Write failure: the whole transaction is discarded, old pack readable
    // ---------------------------------------------------------------------

    @Test
    fun aWriteFailurePreservesTheOldPackByteForByte() = runBlocking {
        seedOldPack()
        val before = GrammarPackContractFixtures.snapshot(dao)

        val result = importCoordinator(
            GrammarPackContractFixtures.NEW_IMPORTED_AT,
            writer = { importedAt -> DuplicatePointWriter(dao, importedAt) },
        ).import(packToFailWith())

        val failed = assertType<GrammarPackAtomicImportResult.Failed>(result)
        assertTrue(
            failed.cause.message.orEmpty().contains("UNIQUE") ||
                failed.cause.message.orEmpty().contains("constraint"),
        )
        assertEquals("AC4: all three tables are unchanged", before, GrammarPackContractFixtures.snapshot(dao))
        assertEquals(1, GrammarPackContractFixtures.count(database, "grammar_packs"))
        assertEquals(3, GrammarPackContractFixtures.count(database, "grammar_pack_lines"))
        assertEquals(4, GrammarPackContractFixtures.count(database, "grammar_pack_points"))

        // The old pack is still the one in force and still readable.
        val pack = dao.observePack(GrammarPackContractFixtures.TRACK_UUID).first()!!
        assertEquals("old-model", pack.model)
        assertEquals(GrammarPackContractFixtures.OLD_IMPORTED_AT, pack.importedAt)
        assertTrue(dao.pointsForTrack(trackId).isNotEmpty())
    }

    // ---------------------------------------------------------------------
    // Fixtures and helpers
    // ---------------------------------------------------------------------

    /** Asserts the runtime outcome and returns it typed, so no `!!` litters a test. */
    private inline fun <reified T> assertType(value: Any?): T {
        assertTrue("expected ${T::class.simpleName}, got $value", value is T)
        return value as T
    }

    private fun importCoordinator(
        importedAt: Long,
        writer: ((Long) -> GrammarPackAtomicWriter)? = null,
    ) = GrammarPackImportCoordinator(
        writer = writer?.invoke(importedAt) ?: RoomGrammarPackAtomicWriter(dao, versionUuid = GrammarPackContractFixtures.TRACK_UUID, importedAt = importedAt),
        trackId = trackId,
        expectation = expectation(),
        currentLines = lines,
    )

    private fun batchCoordinator() = GrammarPackBatchImportCoordinator(
        writer = RoomGrammarPackAtomicWriter(dao, versionUuid = GrammarPackContractFixtures.TRACK_UUID, importedAt = GrammarPackContractFixtures.FIXED_AT),
        trackId = trackId,
        expectation = expectation(),
        currentLines = lines,
    )

    private fun replacementSession() = GrammarPackReplacementSession(
        dao = dao,
        writerFor = { importedAt -> RoomGrammarPackAtomicWriter(dao, versionUuid = GrammarPackContractFixtures.TRACK_UUID, importedAt = importedAt) },
        trackId = trackId,
        expectation = expectation(),
        currentLines = lines,
        now = { GrammarPackContractFixtures.FIXED_AT },
    )

    private fun expectation() = GrammarPackContractFixtures.expectation(lines)

    private fun batchDocument(
        line: LyricLineEntity,
        batchIndex: Int,
        batchTotal: Int,
    ) = GrammarPackContractFixtures.document(
        GrammarPackContractFixtures.pack(
            lines = lines,
            packLines = listOf(GrammarPackContractFixtures.packLine(line)),
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        ),
    )

    private fun oldPack() = GrammarPackContractFixtures.pack(
        lines = lines,
        packLines = listOf(
            GrammarLine(
                lineKey = lines[0].lineKey,
                text = lines[0].normalizedText,
                textHash = textHash(lines[0].normalizedText),
                language = "en",
                points = listOf(
                    GrammarPoint("tense", "Hello", "old hello", 1),
                    GrammarPoint("collocation", "world", "old world", 2),
                ),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = "en",
                points = listOf(GrammarPoint("modal", "Sing it", "old sing", 1)),
            ),
            GrammarLine(
                lineKey = lines[2].lineKey,
                text = lines[2].normalizedText,
                textHash = textHash(lines[2].normalizedText),
                language = "en",
                points = listOf(GrammarPoint("article", "Fade", "old fade", 1)),
            ),
        ),
        model = "old-model",
        promptVersion = "old-prompt",
    )

    private fun newPack() = GrammarPackContractFixtures.pack(
        lines = lines,
        packLines = listOf(
            GrammarLine(
                lineKey = lines[0].lineKey,
                text = lines[0].normalizedText,
                textHash = textHash(lines[0].normalizedText),
                language = "en",
                points = listOf(
                    GrammarPoint("tense", "Hello", "old hello", 1),
                    GrammarPoint("collocation", "world", "new world", 2),
                    GrammarPoint("article", "world", "new article", 3),
                ),
            ),
            GrammarLine(
                lineKey = lines[1].lineKey,
                text = lines[1].normalizedText,
                textHash = textHash(lines[1].normalizedText),
                language = "en",
                points = listOf(GrammarPoint("preposition", "again", "new again", 1)),
            ),
        ),
        model = "new-model",
        promptVersion = "new-prompt",
    )

    private fun packToFailWith() = GrammarPackContractFixtures.pack(
        lines = lines,
        packLines = listOf(
            GrammarPackContractFixtures.packLine(lines[0]),
            GrammarPackContractFixtures.packLine(lines[1]),
        ),
        model = "new-model",
        promptVersion = "new-prompt",
    )

    private suspend fun seedOldPack() {
        val result = importCoordinator(GrammarPackContractFixtures.OLD_IMPORTED_AT).import(oldPack())
        assertTrue("seeding failed: $result", result is GrammarPackAtomicImportResult.Imported)
    }

    private suspend fun seedPackCoveringEveryLine() {
        val pack = GrammarPackContractFixtures.pack(
            lines = lines,
            packLines = lines.map { line ->
                GrammarPackContractFixtures.packLine(
                    line,
                    listOf(GrammarPackContractFixtures.point(quote = line.normalizedText.substringBefore(' '))),
                )
            },
        )
        val result = importCoordinator(GrammarPackContractFixtures.OLD_IMPORTED_AT).import(pack)
        assertTrue("seeding failed: $result", result is GrammarPackAtomicImportResult.Imported)
    }

    private suspend fun currentLines(): List<LyricLineEntity> =
        trackDao.observeLyricLines(trackId).first()

    /**
     * The state exactly as the app derives it: the production
     * [RoomGrammarPackStateSource] over the real DAO and lyric rows. Building the
     * input here would let the test's filter (and so its verdict) drift from
     * production; going through the source cannot.
     */
    private suspend fun currentState(): GrammarPackState =
        RoomGrammarPackStateSource(dao, trackDao).observeState(trackId).first()

    /** Changes a lyric line's text (and its derived key) exactly as an edit would. */
    private fun retagLine(order: Int, text: String) {
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET normalizedText = ?, lineKey = ? WHERE trackId = ? AND lineOrder = ?",
            arrayOf(text, com.lyricautopsy.app.library.LineKey.of("en", text, 1), trackId, order),
        )
    }

    /** Re-times a lyric line without touching its text, key or language. */
    private fun retimeLine(order: Int, startTimeMs: Long, endTimeMs: Long) {
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET startTimeMs = ?, endTimeMs = ? WHERE trackId = ? AND lineOrder = ?",
            arrayOf(startTimeMs, endTimeMs, trackId, order),
        )
    }

    /**
     * Re-tags a lyric line's language.
     *     * `lineKey` is `<language>|<text>|<ordinal>`, so a real language edit rewrites
     * the key too — that is the same edit, not a second one. Text, line order and
     * timings are left untouched.
     */
    private fun retagLanguage(order: Int, language: String) {
        val text = lines.first { it.lineOrder == order }.normalizedText
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET language = ?, lineKey = ? WHERE trackId = ? AND lineOrder = ?",
            arrayOf(language, com.lyricautopsy.app.library.LineKey.of(language, text, 1), trackId, order),
        )
    }

    /**
     * Swaps two lines' positions without touching their text, language or
     * timings — the order-only edit T15 AC1 names. `lineOrder` has no unique
     * index, so a single statement is enough.
     */
    private fun reorderLines(first: Int, second: Int) {
        database.openHelper.writableDatabase.execSQL(
            "UPDATE lyric_lines SET lineOrder = CASE lineOrder " +
                "WHEN ? THEN ? WHEN ? THEN ? ELSE lineOrder END WHERE trackId = ?",
            arrayOf(first, second, second, first, trackId),
        )
    }

    /**
     * Injects a real unique-index violation in the second accepted line, so the
     * DAO's own transaction (not a fake rollback) proves the rollback.
     */
    private class DuplicatePointWriter(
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
            return GrammarPackRoomSink(dao, pack, versionUuid = GrammarPackContractFixtures.TRACK_UUID, importedAt = importedAt).commitAll(trackId, poisoned)
        }
    }
}
