package com.lyricautopsy.app.migration

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LEGACY_SCHEDULER_VERSION
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.review.ReviewRating
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T16.5 end-to-end against real Room: seed one lexeme with a Review State and
 * two events (one with an unmeasured response time and a reraing, one with a
 * measured 2400 ms), one lexeme with events but no state, and one never-reviewed
 * lexeme. Export through the read-only DAO seam and round-trip both sections
 * through T16.1's Manifest.
 *
 * Three things this test exists to prove: the current state and the append-only
 * history survive with their order, ratings, algorithm versions and response
 * times intact; the section carries no local row id; and exporting writes
 * nothing — every review table is compared before and after.
 */
@RunWith(AndroidJUnit4::class)
class MigrationReviewExportDeviceTest {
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
    fun reviewStateAndHistorySurviveTheMigrationPackageRoundTripWithoutTouchingTheTables() =
        runBlocking {
            seedLexemes()
            seedReviewData()

            val dao = database.migrationReviewExportDao()
            val eventDao = database.reviewEventDao()
            val stateDao = database.reviewStateDao()
            val lexemeDao = database.lexemeDao()
            val beforeLexemes = lexemeDao.lexemes()
            val beforeStates = stateDao.states()
            val beforeEvents = eventDao.events()
            assertEquals(3, beforeLexemes.size)
            assertEquals(1, beforeStates.size)
            assertEquals(3, beforeEvents.size)

            // The foreign keys hold on a healthy database: no review row is
            // missing its lexeme, so nothing would be dropped by the export.
            assertEquals(0, dao.orphanRowCount())

            val exported = RoomMigrationReviewExportSource(dao).snapshot()

            // AC1 — exactly the reviewed lexeme has a state; the events-only and
            // untouched lexemes contribute none.
            assertEquals(listOf(REVIEWED_UUID), exported.states.map { it.lexemeUuid })
            val state = exported.states.single()
            assertEquals(ReviewRating.KNOW.storageKey, state.lastRating)
            assertEquals(LAST_REVIEWED_AT, state.lastReviewedAt)
            assertEquals(LAST_DUE_AT, state.dueAt)
            assertEquals(2, state.reviewCount)
            assertEquals(LAST_REVIEWED_AT, state.updatedAt)

            // AC2 — the history is exported in occurrence order, ratings are
            // storage keys and the scheduler version is verbatim.
            assertEquals(
                listOf("event-rerated", "event-forget", "event-plain"),
                exported.events.map { it.externalUuid },
            )
            assertEquals(
                listOf(REVIEWED_UUID, EVENTS_ONLY_UUID, REVIEWED_UUID),
                exported.events.map { it.lexemeUuid },
            )
            val rerated = exported.events.first()
            assertEquals(ReviewRating.FUZZY.storageKey, rerated.initialRating)
            assertEquals(ReviewRating.KNOW.storageKey, rerated.finalRating)
            assertTrue(rerated.wasRerated)
            assertEquals(LEGACY_SCHEDULER_VERSION, rerated.schedulerVersion)
            assertEquals(SCHEDULER_VERSION, exported.events.last().schedulerVersion)

            // AC3 — an unmeasured response stays null, a measured 0 stays 0 and a
            // measured value is copied.
            assertNull(rerated.responseTimeMs)
            assertEquals(0L, exported.events[1].responseTimeMs)
            assertEquals(2_400L, exported.events[2].responseTimeMs)
            assertEquals(false, exported.events[1].detailOpened)
            assertTrue(exported.events[2].detailOpened)

            val sections = MigrationReviewExport.sectionsOf(exported)
            val summary = MigrationDataSummary.fromSections(sections)!!
            assertEquals(1, summary.reviewStates)
            assertEquals(3, summary.reviewEvents)
            assertEquals(0, summary.lexemes)

            val packageValue = MigrationPackage(
                manifest = MigrationManifest(
                    exportedAt = 1_700_000_100_000L,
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
            assertTrue(
                MigrationChecksums.verify(
                    decodedPackage.sections,
                    decodedPackage.manifest.checksums,
                ).isEmpty(),
            )
            assertEquals(1, decodedPackage.manifest.dataSummary.reviewStates)
            assertEquals(3, decodedPackage.manifest.dataSummary.reviewEvents)

            // AC4 — the sections decode back into an equal snapshot, and the
            // scheduling values are addressable by stable lexeme UUID.
            val restored = MigrationReviewExport.decodeSnapshot(decodedPackage.sections)
            assertEquals(exported, restored)
            assertEquals(
                LAST_DUE_AT,
                MigrationReviewExport.stateByLexemeUuid(restored.states)
                    .getValue(REVIEWED_UUID)
                    .dueAt,
            )
            val eventsByLexeme = MigrationReviewExport.eventsByLexemeUuid(restored.events)
            assertEquals(
                listOf("event-rerated", "event-plain"),
                eventsByLexeme.getValue(REVIEWED_UUID).map { it.externalUuid },
            )
            assertEquals(
                listOf("event-forget"),
                eventsByLexeme.getValue(EVENTS_ONLY_UUID).map { it.externalUuid },
            )
            assertFalse(eventsByLexeme.containsKey(UNTOUCHED_UUID))

            // AC1/AC2 — no local row id leaks into either section.
            val sectionText = decodedPackage.sections.values.joinToString("\n")
            listOf("lexemeId", "eventId", "\"id\"").forEach { forbidden ->
                assertFalse("复习段泄漏了本地 row id：$forbidden", sectionText.contains(forbidden))
            }

            // The export path is read-only: every review table is unchanged.
            assertEquals(beforeLexemes, lexemeDao.lexemes())
            assertEquals(beforeStates, stateDao.states())
            assertEquals(beforeEvents, eventDao.events())
        }

    /**
     * A damaged database can hold review rows whose lexeme is gone. The export's
     * `JOIN lexemes` would drop them without a trace, so the source must refuse
     * instead of writing a backup that silently lost a judgement.
     */
    @Test
    fun anOrphanReviewRowRefusesTheExportInsteadOfBeingDropped() = runBlocking {
        seedLexemes()
        seedReviewData()
        val dao = database.migrationReviewExportDao()
        assertEquals(0, dao.orphanRowCount())

        insertOrphanReviewRows()

        // Both sub-counts fire: one orphan state and one orphan event.
        assertEquals(2, dao.orphanRowCount())

        val rejection = try {
            RoomMigrationReviewExportSource(dao).snapshot()
            null
        } catch (failure: MigrationReviewExportRejection) {
            failure
        }
        assertTrue("孤儿行必须拒绝导出，不能静默丢弃", rejection != null)
        val reason = rejection!!.message.orEmpty()
        assertTrue("拒绝理由必须说明有多少行找不到词条：$reason", reason.contains("2 条"))
        assertTrue(
            "拒绝理由必须点名复习状态与复习事件：$reason",
            reason.contains("复习状态") && reason.contains("复习事件"),
        )
    }

    /**
     * The schema's foreign keys cascade, so no DAO can produce an orphan row;
     * for this one connection the constraint is lifted to reproduce exactly the
     * damaged-database state the export guard exists for.
     */
    private fun insertOrphanReviewRows() {
        val writable = database.openHelper.writableDatabase
        writable.execSQL("PRAGMA foreign_keys = OFF")
        writable.execSQL(
            "INSERT INTO review_states (lexemeId, lastRating, lastReviewedAt, dueAt, " +
                "reviewCount, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(
                ORPHAN_LEXEME_ID,
                ReviewRating.FORGET.storageKey,
                1_700_000_090_000L,
                1_700_000_090_000L,
                1,
                1_700_000_090_000L,
            ),
        )
        writable.execSQL(
            "INSERT INTO review_events (externalUuid, lexemeId, initialRating, finalRating, " +
                "wasRerated, detailOpened, occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(
                "event-orphan",
                ORPHAN_LEXEME_ID,
                ReviewRating.FORGET.storageKey,
                ReviewRating.FORGET.storageKey,
                0,
                1,
                1_700_000_090_000L,
                900L,
                SCHEDULER_VERSION,
            ),
        )
    }

    private suspend fun seedLexemes() {
        val lexemeDao = database.lexemeDao()
        lexemeDao.insertLexeme(lexeme(REVIEWED_UUID, "en", "sake"))
        lexemeDao.insertLexeme(lexeme(EVENTS_ONLY_UUID, "ja", "酒"))
        lexemeDao.insertLexeme(lexeme(UNTOUCHED_UUID, "en", "linger"))
    }

    private fun lexeme(externalUuid: String, language: String, form: String) = LexemeEntity(
        externalUuid = externalUuid,
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = "noun",
        ipa = null,
        reading = null,
        baseMeaning = "释义",
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = 1_700_000_000_000L,
    )

    /**
     * Seeds through the production recording transaction for the reviewed lexeme
     * (so the state's `reviewCount` is derived exactly as in the app) and through
     * the bare event insert for the events-only lexeme, which deliberately has no
     * state.
     */
    private suspend fun seedReviewData() {
        val recordingDao = database.reviewRecordingDao()
        val reviewedId = database.lexemeDao().findByExternalUuid(REVIEWED_UUID)!!.lexemeId
        val eventsOnlyId = database.lexemeDao().findByExternalUuid(EVENTS_ONLY_UUID)!!.lexemeId

        // A legacy row: unmeasured response time, a rerating, "legacy" scheduler.
        recordingDao.record(
            event = ReviewEventEntity(
                externalUuid = "event-rerated",
                lexemeId = reviewedId,
                initialRating = ReviewRating.FUZZY.storageKey,
                finalRating = ReviewRating.KNOW.storageKey,
                wasRerated = true,
                detailOpened = true,
                occurredAt = 1_700_000_300_000L,
                responseTimeMs = null,
                schedulerVersion = LEGACY_SCHEDULER_VERSION,
            ),
            state = state(reviewedId, ReviewRating.KNOW.storageKey, 1_700_000_600_000L),
        )
        recordingDao.record(
            event = ReviewEventEntity(
                externalUuid = "event-plain",
                lexemeId = reviewedId,
                initialRating = ReviewRating.KNOW.storageKey,
                finalRating = ReviewRating.KNOW.storageKey,
                wasRerated = false,
                detailOpened = true,
                occurredAt = LAST_REVIEWED_AT,
                responseTimeMs = 2_400L,
                schedulerVersion = SCHEDULER_VERSION,
            ),
            state = state(reviewedId, ReviewRating.KNOW.storageKey, LAST_DUE_AT),
        )

        // No state row on purpose: the history of this lexeme must still export.
        recordingDao.insertEvent(
            ReviewEventEntity(
                externalUuid = "event-forget",
                lexemeId = eventsOnlyId,
                initialRating = ReviewRating.FORGET.storageKey,
                finalRating = ReviewRating.FORGET.storageKey,
                wasRerated = false,
                detailOpened = false,
                occurredAt = 1_700_000_350_000L,
                responseTimeMs = 0L,
                schedulerVersion = SCHEDULER_VERSION,
            ),
        )
    }

    private fun state(lexemeId: Long, lastRating: String, dueAt: Long) = ReviewStateEntity(
        lexemeId = lexemeId,
        lastRating = lastRating,
        lastReviewedAt = LAST_REVIEWED_AT,
        dueAt = dueAt,
        reviewCount = 0,
        updatedAt = LAST_REVIEWED_AT,
    )

    private companion object {
        const val REVIEWED_UUID = "lexeme-en-sake"
        const val EVENTS_ONLY_UUID = "lexeme-ja-sake"
        const val UNTOUCHED_UUID = "lexeme-en-linger"
        const val SCHEDULER_VERSION = "fsrs-v1"
        const val LAST_REVIEWED_AT = 1_700_000_400_000L
        const val LAST_DUE_AT = 1_700_000_700_000L

        /** A lexeme id no row uses: the parent a damaged database points at. */
        const val ORPHAN_LEXEME_ID = 999_999L
    }
}
