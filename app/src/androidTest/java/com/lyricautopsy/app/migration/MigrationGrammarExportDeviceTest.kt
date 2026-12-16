package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackMetadata
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.HiddenGrammarPointEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.lyricsFingerprintOf
import com.lyricautopsy.app.grammar.textHash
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
 * T16.6 end-to-end against real Room: one song with two lyric lines, one pack
 * covering both of them with three points, and one hidden marker. Export through
 * the read-only DAO seam, round-trip the section through T16.1's Manifest and
 * check that the pack can be re-derived, re-validated and that exporting writes
 * nothing.
 *
 * The foreign keys cascade, so a damaged database cannot normally hold the orphan
 * rows the export guard exists for; the marker table has no foreign key at all,
 * which is exactly how the second test reproduces a marker whose song is gone.
 */
@RunWith(AndroidJUnit4::class)
class MigrationGrammarExportDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aPackSurvivesTheMigrationPackageRoundTripWithoutTouchingAnyTable() = runBlocking {
        seedLibrary()
        val lines = seedPack()

        val dao = database.migrationGrammarExportDao()
        val packDao = database.grammarPackDao()
        val userContentDao = database.userContentDao()
        val packId = packDao.packIdForVersion(TRACK_UUID, TRACK_UUID)!!
        val beforePack = packDao.observePack(TRACK_UUID).first()
        val beforeLines = packDao.observeLines(packId).first()
        val beforePoints = beforeLines.map { packDao.observePoints(it.id).first() }
        val beforeMarkers = userContentDao.hiddenGrammarPoints()
        assertEquals(1, beforeMarkers.size)

        // A healthy database has no grammar row missing its parent and no marker
        // missing its song, so nothing would be dropped by the export's joins.
        assertEquals(0, dao.orphanRowCount())

        val exported = RoomMigrationGrammarExportSource(dao).snapshot()

        // AC2 — provenance is copied column for column.
        val pack = exported.packs.single()
        val metadata = pack.metadata
        assertEquals(TRACK_UUID, metadata.trackExternalUuid)
        assertEquals(GRAMMAR_PACK_SCHEMA_VERSION, metadata.schemaVersion)
        assertEquals(GRAMMAR_PACK_SOURCE_EXTERNAL_LLM, metadata.source)
        assertEquals(MODEL, metadata.model)
        assertEquals(PROMPT_VERSION, metadata.promptVersion)
        assertEquals("zh", metadata.explanationLanguage)
        assertEquals(lyricsFingerprintOf(lines), metadata.lyricsFingerprint)
        assertEquals(TRACK_FINGERPRINT, metadata.trackFingerprint)
        assertEquals("en", metadata.primaryLanguage)
        assertEquals(1, metadata.batchIndex)
        assertEquals(1, metadata.batchTotal)
        assertEquals(GENERATED_AT, metadata.packGeneratedAt)
        assertEquals(IMPORTED_AT, metadata.importedAt)

        // AC1 — the state is an observation of the real derivation; the lyrics
        // fingerprint matches, both lines are covered, so the pack is READY.
        assertEquals(GrammarPackState.READY.name, pack.stateAtExport)

        // Lines and points keep the pack's reading order, and every point key is
        // the stable identity the import produced.
        assertEquals(listOf(LINE_1, LINE_2), pack.lines.map { it.lineKey })
        assertEquals(listOf(0, 1), pack.lines.map { it.lineOrder })
        assertEquals(listOf(LINE_1_TEXT, LINE_2_TEXT), pack.lines.map { it.text })
        assertEquals(
            listOf("Hello", "world"),
            pack.lines.first().points.map { it.quote },
        )
        assertEquals(
            listOf("Sing it"),
            pack.lines.last().points.map { it.quote },
        )
        pack.lines.forEach { line ->
            line.points.forEach { point ->
                assertEquals(
                    grammarPointKey(line.lineKey, point.type, point.quote, point.order),
                    point.pointKey,
                )
                assertTrue(line.text!!.contains(point.quote))
            }
        }

        // AC3 — the hidden marker is preserved with its stable identities.
        assertEquals(
            listOf(LINE_2 to hiddenPointKey()),
            pack.hiddenPointKeys.map { it.lineKey to it.pointKey },
        )

        // AC4 — the section goes through T16.1's Manifest with the right count,
        // verifiable checksums and a decode that demands structural consistency.
        val sections = MigrationGrammarExport.sectionsOf(exported)
        val summary = MigrationDataSummary.fromSections(sections)!!
        assertEquals(1, summary.grammarPacks)
        assertEquals(0, summary.userContent)

        val packageValue = MigrationPackage(
            manifest = MigrationManifest(
                exportedAt = EXPORTED_AT,
                appVersionName = "1.0",
                appVersionCode = 1L,
                checksums = MigrationChecksums.compute(sections),
                dataSummary = summary,
                mediaPolicy = MigrationMediaPolicy.METADATA_ONLY,
            ),
            sections = sections,
        )
        val text = when (val result = MigrationManifestCodec.encode(packageValue)) {
            is MigrationPackageEncode.Valid -> result.text
            is MigrationPackageEncode.Rejected -> throw AssertionError(result.reason)
        }
        val decodedPackage = when (val result = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Valid -> result.migrationPackage
            is MigrationPackageDecode.Rejected -> throw AssertionError(result.reason)
        }
        assertTrue(MigrationChecksums.verify(decodedPackage.sections, decodedPackage.manifest.checksums).isEmpty())
        assertEquals(1, decodedPackage.manifest.dataSummary.grammarPacks)

        val restored = MigrationGrammarExport.decodeSnapshot(decodedPackage.sections)
        assertEquals(exported, restored)

        // AC1 — the restored pack re-derives the same READY state from the same
        // lyrics, and a changed fingerprint of the same pack is STALE.
        val currentKeys = lines.map { it.lineKey }.toSet()
        assertEquals(
            GrammarPackState.READY,
            MigrationGrammarExport.deriveState(
                restored.packs.single(),
                lyricsFingerprintOf(lines),
                currentKeys,
            ),
        )
        assertEquals(
            GrammarPackState.STALE,
            MigrationGrammarExport.deriveState(
                restored.packs.single(),
                lyricsFingerprintOf(lines.dropLast(1)),
                currentKeys,
            ),
        )

        // No local row id reaches the package.
        val sectionText = decodedPackage.sections.values.joinToString("\n")
        listOf("packId", "lineId", "rowId", "\"id\"").forEach { forbidden ->
            assertFalse("语法段泄漏了本地 row id：$forbidden", sectionText.contains(forbidden))
        }

        // Exporting is read-only: every pack and marker table is unchanged.
        assertEquals(beforePack, packDao.observePack(TRACK_UUID).first())
        assertEquals(beforeLines, packDao.observeLines(packId).first())
        assertEquals(beforePoints, beforeLines.map { packDao.observePoints(it.id).first() })
        assertEquals(beforeMarkers, userContentDao.hiddenGrammarPoints())
    }

    /**
     * A marker can outlive its song: `hidden_grammar_points` has no foreign key to
     * `tracks`, so a damaged or manually edited database can hold a marker that
     * belongs to nothing. It must refuse the export rather than be dropped.
     */
    @Test
    fun aMarkerWhoseSongIsGoneRefusesTheExportInsteadOfBeingDropped() = runBlocking {
        seedLibrary()
        seedPack()
        val dao = database.migrationGrammarExportDao()
        assertEquals(0, dao.orphanRowCount())

        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = "track-that-does-not-exist",
                lineKey = LINE_1,
                pointKey = hiddenPointKey(),
                createdAt = IMPORTED_AT,
                versionUuid = "track-that-does-not-exist",
            ),
        )
        assertEquals(1, dao.orphanRowCount())

        val rejection = try {
            RoomMigrationGrammarExportSource(dao).snapshot()
            null
        } catch (failure: MigrationGrammarExportRejection) {
            failure
        }
        assertTrue("孤儿隐藏标记必须拒绝导出，不能静默丢弃", rejection != null)
        val reason = rejection!!.message.orEmpty()
        assertTrue("拒绝理由必须说明有多少行找不到归属：$reason", reason.contains("1 条"))
        assertTrue("拒绝理由必须点名隐藏标记：$reason", reason.contains("隐藏标记"))
    }

    private suspend fun seedLibrary() {
        val trackDao = database.trackDao()
        val trackId = trackDao.insertTrack(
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
        trackDao.insertLyricLines(
            listOf(
                lyricLine(trackId, 0, LINE_1_TEXT),
                lyricLine(trackId, 1, LINE_2_TEXT),
            ),
        )
    }

    /** Writes the pack through the production Room sink seam and returns its lyrics. */
    private suspend fun seedPack(): List<LyricLineEntity> {
        val trackId = database.trackDao().findByExternalUuid(TRACK_UUID)!!.trackId
        val lines = database.trackDao().observeLyricLines(trackId).first()
        database.grammarPackDao().applyImportForVersion(
            trackExternalUuid = TRACK_UUID,
            versionUuid = TRACK_UUID,
            metadata = GrammarPackMetadata(
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
                model = MODEL,
                promptVersion = PROMPT_VERSION,
                explanationLanguage = "zh",
                lyricsFingerprint = lyricsFingerprintOf(lines),
                trackFingerprint = TRACK_FINGERPRINT,
                primaryLanguage = "en",
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = GENERATED_AT,
            ),
            importedAt = IMPORTED_AT,
            lines = listOf(
                GrammarLinePersistence(
                    lineKey = LINE_1,
                    lineOrder = 0,
                    text = LINE_1_TEXT,
                    textHash = textHash(LINE_1_TEXT),
                    language = "en",
                    points = listOf(
                        GrammarPointPersistence("tense", "Hello", "A point about Hello.", 1),
                        GrammarPointPersistence("tense", "world", "A point about world.", 2),
                    ),
                ),
                GrammarLinePersistence(
                    lineKey = LINE_2,
                    lineOrder = 1,
                    text = LINE_2_TEXT,
                    textHash = textHash(LINE_2_TEXT),
                    language = "en",
                    points = listOf(
                        GrammarPointPersistence("collocation", "Sing it", "A point about Sing it.", 1),
                    ),
                ),
            ),
        )
        database.userContentDao().insertHiddenGrammarPoint(
            HiddenGrammarPointEntity(
                trackExternalUuid = TRACK_UUID,
                lineKey = LINE_2,
                pointKey = hiddenPointKey(),
                createdAt = IMPORTED_AT,
                versionUuid = TRACK_UUID,
            ),
        )
        return lines
    }

    private fun lyricLine(trackId: Long, order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:0${order + 1}.00]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of("en", text, 1),
    )

    private fun hiddenPointKey(): String = grammarPointKey(LINE_2, "collocation", "Sing it", 1)

    private companion object {
        val LINE_1_TEXT = "Hello world"
        val LINE_2_TEXT = "Sing it again"
        val LINE_1: String = LineKey.of("en", LINE_1_TEXT, 1)
        val LINE_2: String = LineKey.of("en", LINE_2_TEXT, 1)

        const val TRACK_UUID = "22222222-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-midnight-static"
        const val MODEL = "model-x"
        const val PROMPT_VERSION = "grammar-request-v2"
        const val CREATED_AT = 1_699_999_900_000L
        const val GENERATED_AT = 1_700_000_000_000L
        const val IMPORTED_AT = 1_700_000_100_000L
        const val EXPORTED_AT = 1_700_000_200_000L
    }
}
