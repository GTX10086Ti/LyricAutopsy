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
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 13 AC1/AC2/AC4 against a real Room database.
 *
 * Two versions of one Song carry identical originals (same line keys, same
 * lyrics fingerprint) but different packs. Everything the learner sees — pack
 * load, hints, badge/coverage, hidden markers — must follow the active version
 * only, and replacing one version, a failed write or a late response from the
 * other version must leave every row of the untouched version identical.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackVersionIsolationTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var dao: GrammarPackDao
    private lateinit var userContentRepository: UserContentRepositoryImpl
    private lateinit var actions: RoomGrammarHintControlActions
    private lateinit var stateSource: RoomGrammarPackStateSource

    private var trackId: Long = 0L
    private lateinit var versionA: String
    private lateinit var versionB: String
    private lateinit var linesA: List<LyricLineEntity>
    private lateinit var linesB: List<LyricLineEntity>

    private val trackUuid = GrammarPackContractFixtures.TRACK_UUID
    private val trackFingerprint = GrammarPackContractFixtures.TRACK_FINGERPRINT

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        stateDao = database.trackLyricStateDao()
        dao = database.grammarPackDao()
        userContentRepository = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        actions = RoomGrammarHintControlActions(dao, userContentRepository, database)
        stateSource = RoomGrammarPackStateSource(dao, trackDao)

        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = trackUuid,
                title = "Midnight Static",
                artist = "The Static",
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = trackFingerprint,
                createdAt = CREATED_AT,
            ),
        )
        trackDao.insertLyricLines(seedLines(trackId))
        linesA = trackDao.observeLyricLines(trackId).first()
        versionA = linesA.first().versionUuid
        assertEquals(trackUuid, versionA)

        // Version B has the same originals (same line keys) but its own UUID.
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
        linesB = database.lexemeDao().lyricLinesForVersion(trackId, versionB)
        assertEquals(linesA.map { it.lineKey }, linesB.map { it.lineKey })
        assertEquals(lyricsFingerprintOf(linesA), lyricsFingerprintOf(linesB))
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    // ------------------------------------------------------------------
    // AC1: load, hints, badge, coverage, hidden markers follow the version.
    // ------------------------------------------------------------------

    @Test
    fun identicalOriginalsWithDifferentPacksScopeLoadHintsBadgeAndCoverage() = runBlocking {
        importPack(packA(linesA, "model-a"))
        importPack(packB(linesB, "model-b"))
        assertEquals(2, count("grammar_packs"))
        assertNotEquals(
            packIdFor(versionA),
            packIdFor(versionB),
        )

        // Version A is active: only its pack, its hints and its coverage show.
        assertEquals("model-a", dao.observePack(trackUuid).first()!!.model)
        assertEquals("model-a", dao.observePackForVersion(trackUuid, versionA).first()!!.model)
        assertEquals("model-b", dao.observePackForVersion(trackUuid, versionB).first()!!.model)
        val hintsA = dao.observeHintsForTrack(trackId).first()
        assertEquals(2, hintsA.size)
        assertEquals(listOf("Hello", "Sing it"), hintsA.map { it.quote })
        assertEquals(GrammarPackState.READY, stateSource.observeState(trackId).first())

        // Switch to B: pack load, hints and badge/coverage all move together.
        assertEquals(1, stateDao.activate(trackId, versionA, versionB))
        assertEquals("model-b", dao.observePack(trackUuid).first()!!.model)
        val hintsB = dao.observeHintsForTrack(trackId).first()
        assertEquals(1, hintsB.size)
        assertEquals("Hello", hintsB.single().quote)
        assertEquals(GrammarPackState.PARTIAL, stateSource.observeState(trackId).first())

        // Switch back: A's records are exactly what they were.
        assertEquals(1, stateDao.activate(trackId, versionB, versionA))
        assertEquals("model-a", dao.observePack(trackUuid).first()!!.model)
        assertEquals(2, dao.observeHintsForTrack(trackId).first().size)
        assertEquals(GrammarPackState.READY, stateSource.observeState(trackId).first())
    }

    @Test
    fun hiddenMarkersAndPackDeletionAreScopedToTheExactVersionPair() = runBlocking {
        importPack(packA(linesA, "model-a"))
        importPack(packB(linesB, "model-b"))

        val lineKey = linesA.first().lineKey
        val sharedPointKey = grammarPointKey(lineKey, "tense", "Hello", 1)

        // Hide the same line/point key in version A (the version on screen).
        actions.setHidden(trackId, versionA, lineKey, sharedPointKey, hidden = true)
        assertEquals(
            listOf(sharedPointKey),
            database.userContentDao().observeHiddenGrammarPointKeys(trackUuid).first(),
        )
        assertEquals(
            listOf(versionA),
            database.userContentDao().exportHiddenGrammarPoints().map { it.versionUuid },
        )

        // Version B has the same point but its own marker scope: not hidden.
        assertEquals(1, stateDao.activate(trackId, versionA, versionB))
        assertEquals(
            emptyList<String>(),
            database.userContentDao().observeHiddenGrammarPointKeys(trackUuid).first(),
        )
        actions.setHidden(trackId, versionB, lineKey, sharedPointKey, hidden = true)
        assertEquals(
            listOf(sharedPointKey),
            database.userContentDao().observeHiddenGrammarPointKeys(trackUuid).first(),
        )
        assertEquals(
            setOf(versionA, versionB),
            database.userContentDao().exportHiddenGrammarPoints().map { it.versionUuid }.toSet(),
        )

        // Back on A, A's marker is still there; B's row did not replace it.
        assertEquals(1, stateDao.activate(trackId, versionB, versionA))
        assertEquals(
            listOf(sharedPointKey),
            database.userContentDao().observeHiddenGrammarPointKeys(trackUuid).first(),
        )
        assertEquals(
            2,
            count("hidden_grammar_points"),
        )

        // Delete B's pack while B is active: only B's pack and B's marker go.
        val snapshotABefore = snapshotVersion(versionA)
        assertEquals(1, stateDao.activate(trackId, versionA, versionB))
        actions.deletePack(trackId, versionB)
        assertNull(dao.observePackForVersion(trackUuid, versionB).first())
        assertNull(dao.packIdForVersion(trackUuid, versionB))
        assertEquals(
            listOf(versionA),
            database.userContentDao().exportHiddenGrammarPoints().map { it.versionUuid },
        )
        // A's pack rows (ids included) and marker are untouched.
        assertEquals(snapshotABefore, snapshotVersion(versionA))

        // Re-activate A: its hints, hidden marker and READY badge are intact.
        assertEquals(1, stateDao.activate(trackId, versionB, versionA))
        assertEquals(2, dao.observeHintsForTrack(trackId).first().size)
        assertEquals(
            listOf(sharedPointKey),
            database.userContentDao().observeHiddenGrammarPointKeys(trackUuid).first(),
        )
        assertEquals(GrammarPackState.READY, stateSource.observeState(trackId).first())
    }

    // ------------------------------------------------------------------
    // AC1/AC4: replace one version; switch A -> B -> A; other rows intact.
    // ------------------------------------------------------------------

    @Test
    fun replacingOneVersionKeepsTheOtherVersionIdenticalAndRejectsStaleTargets() = runBlocking {
        importPack(packA(linesA, "model-a"))
        importPack(packB(linesB, "model-b"))
        val beforeA = snapshotVersion(versionA)
        val beforeB = snapshotVersion(versionB)
        val lineKeyA = linesA.first().lineKey

        // Replace A through the production replacement session.
        val session = GrammarPackReplacementSession(
            dao = dao,
            writerFor = { ts -> RoomGrammarPackAtomicWriter(dao, versionUuid = versionA, importedAt = ts) },
            trackId = trackId,
            expectation = expectationFor(linesA, versionA),
            currentLines = linesA,
            now = { FIXED_AT },
        )
        val prepared = session.prepare(
            packA(
                linesA,
                "model-a-replaced",
                extraQuote = "Hello",
                secondPointType = "collocation",
            ),
        )
        assertTrue("expected a ready replacement, got $prepared", prepared is GrammarPackReplacementResult.Ready)
        val replaced = session.confirm()
        assertTrue("expected a replaced result, got $replaced", replaced is GrammarPackReplacementResult.Replaced)

        val afterReplaceA = snapshotVersion(versionA)
        assertEquals("model-a-replaced", afterReplaceA.pack!!.model)
        assertEquals(beforeA.pack!!.id, afterReplaceA.pack!!.id)
        assertEquals(beforeB, snapshotVersion(versionB))
        // Only A's hidden marker can exist; none were written by the replacement.
        assertTrue(database.userContentDao().exportHiddenGrammarPoints().isEmpty())

        // A failed batch write against A leaves both versions byte-for-byte intact.
        val failed = GrammarPackBatchImportCoordinator(
            writer = DuplicateSecondLineWriter(dao, versionA, NOW + 7),
            trackId = trackId,
            expectation = expectationFor(linesA, versionA),
            currentLines = linesA,
        ).import(
            listOf(
                GrammarPackContractFixtures.document(packA(linesA, "batch-a")),
                GrammarPackContractFixtures.document(
                    packA(linesA, "batch-b", batchIndex = 2, batchTotal = 2),
                ),
            ),
        )
        assertTrue("expected a failed batch, got $failed", failed is GrammarPackBatchImportResult.Failed)
        assertEquals("model-a-replaced", snapshotVersion(versionA).pack!!.model)
        assertEquals(afterReplaceA, snapshotVersion(versionA))
        assertEquals(beforeB, snapshotVersion(versionB))

        // Switch to B, then retry with a stale response for A:
        // the v2 target is still A, but A is no longer active -> rejected at apply.
        assertEquals(1, stateDao.activate(trackId, versionA, versionB))
        val staleWriterResult = GrammarPackImportCoordinator(
            writer = RoomGrammarPackAtomicWriter(dao, versionUuid = versionA, importedAt = NOW + 9),
            trackId = trackId,
            expectation = expectationFor(linesA, versionA, targetIsActive = true),
            currentLines = linesA,
        ).import(packA(linesA, "stale-model"))
        val rejected = staleWriterResult as? GrammarPackAtomicImportResult.Rejected
        assertNotNull("expected stale target rejection, got $staleWriterResult", rejected)
        assertTrue(rejected!!.reason.contains("目标歌词版本已切换"))
        assertEquals(afterReplaceA, snapshotVersion(versionA))
        assertEquals(beforeB, snapshotVersion(versionB))

        // A late v2 pack for A against the active target B is rejected before write.
        val lateForA = GrammarPackImportCoordinator(
            writer = RoomGrammarPackAtomicWriter(dao, versionUuid = versionB, importedAt = NOW + 10),
            trackId = trackId,
            expectation = expectationFor(linesB, versionB, candidates = setOf(versionA, versionB)),
            currentLines = linesB,
        ).import(packA(linesA, "late-model"))
        val lateRejected = lateForA as? GrammarPackAtomicImportResult.Rejected
        assertNotNull("expected version mismatch, got $lateForA", lateRejected)
        assertTrue(lateRejected!!.reason.contains("另一个歌词版本"))
        assertEquals(afterReplaceA, snapshotVersion(versionA))
        assertEquals(beforeB, snapshotVersion(versionB))

        // Switching back restores A's grammar, hints and badge exactly.
        assertEquals(1, stateDao.activate(trackId, versionB, versionA))
        val hintsA = dao.observeHintsForTrack(trackId).first()
        assertEquals(3, hintsA.size)
        assertEquals("model-a-replaced", dao.observePack(trackUuid).first()!!.model)
        assertEquals(GrammarPackState.READY, stateSource.observeState(trackId).first())
        // And B's stored rows still equal the pre-test snapshot.
        assertEquals(beforeB, snapshotVersion(versionB))
        assertTrue("old A point should be replaced", hintsA.none { it.quote == "world" })
    }

    // ------------------------------------------------------------------
    // AC2: legacy v1 stored metadata and standalone v1 acceptance.
    // ------------------------------------------------------------------

    @Test
    fun legacyV1PackIsKeptAsSchemaOneAndAcceptedOnlyForOneUnambiguousActiveTarget() =
        runBlocking {
            // A Song with one version: a standalone v1 response is unambiguous.
            val soloUuid = "cccccccc-1111-2222-3333-444444444444"
            val soloTrackId = trackDao.insertTrack(
                TrackEntity(
                    externalUuid = soloUuid,
                    title = "Solo Song",
                    artist = null,
                    durationMs = null,
                    primaryLanguage = "en",
                    sourceFingerprint = "fp-solo",
                    createdAt = CREATED_AT,
                ),
            )
            trackDao.insertLyricLines(seedLines(soloTrackId))
            val soloLines = trackDao.observeLyricLines(soloTrackId).first()
            val legacyPack = GrammarPack(
                schemaVersion = GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
                manifest = GrammarPackManifest(
                    trackExternalUuid = soloUuid,
                    trackFingerprint = "fp-solo",
                    lyricsFingerprint = lyricsFingerprintOf(soloLines),
                    versionUuid = null,
                    primaryLanguage = "en",
                    promptVersion = "grammar-request-v2",
                    model = "legacy-model",
                    explanationLanguage = "zh",
                    generatedAt = NOW,
                    batchIndex = 1,
                    batchTotal = 1,
                ),
                lines = listOf(
                    GrammarLine(
                        lineKey = soloLines[0].lineKey,
                        text = soloLines[0].normalizedText,
                        textHash = textHash(soloLines[0].normalizedText),
                        language = soloLines[0].language,
                        points = listOf(GrammarPoint("tense", "Hello", "legacy hint", 1)),
                    ),
                ),
            )
            val soloExpectation = GrammarPackExpectation(
                trackExternalUuid = soloUuid,
                versionUuid = soloUuid,
                trackFingerprint = "fp-solo",
                lyricsFingerprint = lyricsFingerprintOf(soloLines),
                primaryLanguage = "en",
                targetIsActive = true,
                matchingVersionUuids = setOf(soloUuid),
            )
            val imported = GrammarPackImportCoordinator(
                writer = RoomGrammarPackAtomicWriter(dao, versionUuid = soloUuid, importedAt = NOW + 1),
                trackId = soloTrackId,
                expectation = soloExpectation,
                currentLines = soloLines,
            ).import(GrammarPackContractFixtures.document(legacyPack))
            assertTrue("expected legacy import, got $imported", imported is GrammarPackAtomicImportResult.Imported)
            // Stored v1 metadata keeps its actual schema value (never rewritten to 2).
            val stored = dao.observePackForVersion(soloUuid, soloUuid).first()!!
            assertEquals(GRAMMAR_PACK_LEGACY_SCHEMA_VERSION, stored.schemaVersion)
            assertEquals("legacy-model", stored.model)

            // The main Song has two versions with identical originals: a v1 answer
            // matches both and must be refused instead of silently picking one.
            val legacyForAmbiguous = GrammarPack(
                schemaVersion = GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
                manifest = GrammarPackManifest(
                    trackExternalUuid = trackUuid,
                    trackFingerprint = trackFingerprint,
                    lyricsFingerprint = lyricsFingerprintOf(linesA),
                    versionUuid = null,
                    primaryLanguage = "en",
                    promptVersion = "grammar-request-v2",
                    model = "legacy-model",
                    explanationLanguage = "zh",
                    generatedAt = NOW,
                    batchIndex = 1,
                    batchTotal = 1,
                ),
                lines = listOf(
                    GrammarLine(
                        lineKey = linesA[0].lineKey,
                        text = linesA[0].normalizedText,
                        textHash = textHash(linesA[0].normalizedText),
                        language = linesA[0].language,
                        points = listOf(GrammarPoint("tense", "Hello", "legacy hint", 1)),
                    ),
                ),
            )
            val ambiguous = GrammarPackImportCoordinator(
                writer = RoomGrammarPackAtomicWriter(dao, versionUuid = versionA, importedAt = NOW + 2),
                trackId = trackId,
                expectation = expectationFor(linesA, versionA, candidates = setOf(versionA, versionB)),
                currentLines = linesA,
            ).import(legacyForAmbiguous)
            val rejected = ambiguous as? GrammarPackAtomicImportResult.Rejected
            assertNotNull("expected ambiguous legacy rejection, got $ambiguous", rejected)
            assertTrue(rejected!!.reason.contains("旧版 Grammar Pack"))
            assertNull(dao.observePackForVersion(trackUuid, versionA).first())
            // Earlier legacy pack for the solo Song still carries schema 1.
            assertEquals(
                GRAMMAR_PACK_LEGACY_SCHEMA_VERSION,
                dao.observePackForVersion(soloUuid, soloUuid).first()!!.schemaVersion,
            )
        }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Imports [pack] into the version its manifest names.
     *
     * A pack write is accepted only for the Song's live active version (the DAO
     * re-checks this inside the write transaction), so the helper switches to
     * the pack's version with the guarded [com.lyricautopsy.app.data.TrackLyricStateDao.activate]
     * when needed, imports, and restores the previous active version so the
     * caller keeps the activation state it set up.
     */
    private suspend fun importPack(pack: GrammarPack) {
        val version = pack.manifest.versionUuid!!
        val versionLines = if (version == versionA) linesA else linesB
        val previous = requireNotNull(stateDao.activeVersionUuid(trackId)) {
            "Song $trackId has no active lyric version"
        }
        if (previous != version) {
            assertEquals(1, stateDao.activate(trackId, previous, version))
        }
        val result = GrammarPackImportCoordinator(
            writer = RoomGrammarPackAtomicWriter(dao, versionUuid = version, importedAt = NOW + 1),
            trackId = trackId,
            expectation = expectationFor(versionLines, version),
            currentLines = versionLines,
        ).import(pack)
        assertTrue("import failed: $result", result is GrammarPackAtomicImportResult.Imported)
        if (previous != version) {
            assertEquals(1, stateDao.activate(trackId, version, previous))
        }
    }

    private suspend fun packIdFor(versionUuid: String): Long =
        requireNotNull(dao.packIdForVersion(trackUuid, versionUuid))

    private fun expectationFor(
        versionLines: List<LyricLineEntity>,
        versionUuid: String,
        candidates: Set<String> = setOf(versionUuid),
        targetIsActive: Boolean = true,
    ) = GrammarPackExpectation(
        trackExternalUuid = trackUuid,
        versionUuid = versionUuid,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprintOf(versionLines),
        primaryLanguage = "en",
        targetIsActive = targetIsActive,
        matchingVersionUuids = candidates,
    )

    private fun packA(
        versionLines: List<LyricLineEntity>,
        model: String,
        extraQuote: String = "world",
        batchIndex: Int = 1,
        batchTotal: Int = 1,
        /**
         * The second point of line 0. Defaults to an unsupported type ("noun")
         * so the base fixture keeps exactly two accepted hints; the replacement
         * case passes a supported type to add one more observable hint.
         */
        secondPointType: String = "noun",
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = trackUuid,
            trackFingerprint = trackFingerprint,
            lyricsFingerprint = lyricsFingerprintOf(versionLines),
            versionUuid = versionA,
            primaryLanguage = "en",
            promptVersion = GRAMMAR_PACK_PROMPT_VERSION,
            model = model,
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        ),
        lines = listOf(
            GrammarLine(
                lineKey = versionLines[0].lineKey,
                text = versionLines[0].normalizedText,
                textHash = textHash(versionLines[0].normalizedText),
                language = versionLines[0].language,
                points = listOf(
                    GrammarPoint("tense", "Hello", "A hint about Hello.", 1),
                    GrammarPoint(secondPointType, extraQuote, "A hint about $extraQuote.", 2),
                ),
            ),
            GrammarLine(
                lineKey = versionLines[1].lineKey,
                text = versionLines[1].normalizedText,
                textHash = textHash(versionLines[1].normalizedText),
                language = versionLines[1].language,
                points = listOf(GrammarPoint("modal", "Sing it", "A hint about Sing it.", 1)),
            ),
        ),
    )

    /** Same point identities as A on line 0, but only one covered line (PARTIAL). */
    private fun packB(versionLines: List<LyricLineEntity>, model: String) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = trackUuid,
            trackFingerprint = trackFingerprint,
            lyricsFingerprint = lyricsFingerprintOf(versionLines),
            versionUuid = versionB,
            primaryLanguage = "en",
            promptVersion = GRAMMAR_PACK_PROMPT_VERSION,
            model = model,
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = 1,
            batchTotal = 1,
        ),
        lines = listOf(
            GrammarLine(
                lineKey = versionLines[0].lineKey,
                text = versionLines[0].normalizedText,
                textHash = textHash(versionLines[0].normalizedText),
                language = versionLines[0].language,
                points = listOf(GrammarPoint("tense", "Hello", "A hint about Hello.", 1)),
            ),
        ),
    )

    private fun seedLines(trackId: Long): List<LyricLineEntity> = listOf(
        line(trackId, 1, "Hello world"),
        line(trackId, 2, "Sing it again"),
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

    private suspend fun snapshotVersion(versionUuid: String): PackSnapshot {
        val pack = dao.observePackForVersion(trackUuid, versionUuid).first()
        val storedLines = if (pack == null) emptyList() else dao.observeLines(pack.id).first()
        return PackSnapshot(
            pack = pack,
            lines = storedLines,
            points = storedLines.flatMap { dao.observePoints(it.id).first() },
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
        val pack: GrammarPackEntity?,
        val lines: List<GrammarPackLineEntity>,
        val points: List<GrammarPackPointEntity>,
    )

    /** Injects a real unique-index violation in the second line, to fail the transaction. */
    private class DuplicateSecondLineWriter(
        private val dao: GrammarPackDao,
        private val versionUuid: String,
        private val importedAt: Long,
    ) : GrammarPackAtomicWriter {
        override suspend fun write(
            trackId: Long,
            pack: GrammarPack,
            lines: List<GrammarLinePersistence>,
        ): Long {
            val poisoned = lines.mapIndexed { index, line ->
                if (index == 1) {
                    line.copy(points = line.points + line.points.first().copy(explanation = "dup"))
                } else {
                    line
                }
            }
            return GrammarPackRoomSink(dao, pack, versionUuid = versionUuid, importedAt = importedAt)
                .commitAll(trackId, poisoned)
        }
    }

    private companion object {
        const val CREATED_AT = 1_699_999_900_000L
        const val NOW = 1_700_000_000_000L
        const val FIXED_AT = 1_700_000_900_000L
    }
}
