package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 11 / Database §§2, 5–6: every active read joins `track_lyric_state`
 * before ordering, counting and neighbor selection; extraction writes are
 * guarded by the exact (Song, version) target; a missing state never falls
 * back to the newest version.
 */
@RunWith(AndroidJUnit4::class)
class ActiveVersionReadingTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun activeOnlyReadsFollowTheActiveVersionForLinesOrderAndNeighbors() = runBlocking {
        val song = seedTwoVersionSong()

        // Version A is active first.
        val linesA = trackDao.observeLyricLines(song.trackId).first()
        assertEquals(listOf("Hold me close", "Never let go", "In the dark"), linesA.map { it.normalizedText })
        assertEquals(listOf("en", "en", "en"), linesA.map { it.language })
        assertEquals(listOf(1_000L, 5_000L, 9_000L), linesA.map { it.startTimeMs })
        assertTrue(linesA.all { it.versionUuid == song.versionA })
        assertEquals(listOf("key-1", "key-2", "key-3"), linesA.map { it.lineKey })
        val contextsA = trackDao.observeLyricLineContexts(song.trackId).first()
        assertEquals(listOf("Hold me close", "Never let go", "In the dark"), contextsA.map { it.current.normalizedText })
        assertNull(contextsA.first().previous)
        assertEquals("In the dark", contextsA[1].next?.normalizedText)
        assertTrue(contextsA.all { it.previous?.versionUuid in setOf(null, song.versionA) })
        assertTrue(contextsA.all { it.next?.versionUuid in setOf(null, song.versionA) })

        // Seed learning records while A is active.
        val sharedEn = lexeme("en", "linger")
        lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionA,
            listOf(
                write(sharedEn, listOf(linesA[1].lyricLineId, linesA[2].lyricLineId)),
                write(lexeme("en", "hold"), listOf(linesA[0].lyricLineId), start = 0),
            ),
        )

        // Switch through the guarded transaction; B has the same line keys but
        // different order, language and timing.
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))

        val linesB = trackDao.observeLyricLines(song.trackId).first()
        assertEquals(listOf("抱紧我", "别放手", "黑暗中"), linesB.map { it.normalizedText })
        assertEquals(listOf("ja", "ja", "ja"), linesB.map { it.language })
        assertEquals(listOf(2_000L, 3_000L, 7_000L), linesB.map { it.startTimeMs })
        assertTrue(linesB.all { it.versionUuid == song.versionB })
        // Same line keys exist in both versions; only the active version's rows surface.
        assertEquals(listOf("key-1", "key-2", "key-3"), linesB.map { it.lineKey })
        val contextsB = trackDao.observeLyricLineContexts(song.trackId).first()
        assertEquals(listOf("抱紧我", "别放手", "黑暗中"), contextsB.map { it.current.normalizedText })
        assertEquals("黑暗中", contextsB[1].next?.normalizedText)
        assertTrue((listOfNotNull(contextsB[0].next, contextsB[1].next)).all { it.versionUuid == song.versionB })

        // The old version's occurrences stay in the table but active-only reads
        // never surface them. Seed B while B is active.
        val sharedJa = lexeme("ja", "残る")
        lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionB,
            listOf(
                write(sharedJa, listOf(linesB[1].lyricLineId, linesB[2].lyricLineId)),
                write(lexeme("ja", "抱く"), listOf(linesB[0].lyricLineId)),
            ),
        )
        assertEquals(6, lexemeDao.occurrences().size)

        val projectionB = lexemeDao.observeTrackLexemes(song.trackId).first()
        assertEquals(listOf("ja", "ja", "ja"), projectionB.map { it.language })
        assertEquals(listOf(1, 2, 3), projectionB.map { it.lineOrder })
        assertTrue(projectionB.all { it.versionUuid == song.versionB })
        // Ordered by active lineOrder: line 1 (抱く), then lines 2 and 3 (残る).
        assertEquals(listOf("抱く", "残る", "残る"), projectionB.map { it.normalizedForm })

        // Per-line projection also carries the owning version tag, non-blank.
        val lineProjectionB = lexemeDao.observeLineLexemes(linesB[1].lyricLineId).first()
        assertTrue(lineProjectionB.isNotEmpty())
        assertTrue(lineProjectionB.all { it.versionUuid.isNotBlank() })
        assertTrue(lineProjectionB.all { it.versionUuid == song.versionB })

        // Switching back to A restores exactly A's lines, neighbors, timing and occurrences.
        assertEquals(1, stateDao.activate(song.trackId, song.versionB, song.versionA))
        val projectionA = lexemeDao.observeTrackLexemes(song.trackId).first()
        assertEquals(listOf("en", "en", "en"), projectionA.map { it.language })
        assertEquals(listOf(1, 2, 3), projectionA.map { it.lineOrder })
        assertEquals(3, projectionA.size)
        assertTrue(projectionA.all { it.versionUuid == song.versionA })
        val lineProjectionA = lexemeDao.observeLineLexemes(linesA[1].lyricLineId).first()
        assertTrue(lineProjectionA.isNotEmpty())
        assertTrue(lineProjectionA.all { it.versionUuid.isNotBlank() })
        assertTrue(lineProjectionA.all { it.versionUuid == song.versionA })
        assertEquals(
            listOf("Hold me close", "Never let go", "In the dark"),
            trackDao.observeLyricLines(song.trackId).first().map { it.normalizedText },
        )
    }

    @Test
    fun activeOnlyContextsFilterInactiveVersionsAcrossSongs() = runBlocking {
        val songOne = seedTwoVersionSong()
        val linesA = lexemeDao.lyricLinesForVersion(songOne.trackId, songOne.versionA)
        lexemeDao.upsertLexemesForVersion(
            songOne.trackId,
            songOne.versionA,
            listOf(write(lexeme("en", "linger"), listOf(linesA[0].lyricLineId))),
        )
        // Second Song: both versions are English with the same shared Lexeme.
        val songTwo = seedTwoVersionSong(prefix = "song-two", secondLanguage = "en")
        val twoA = lexemeDao.lyricLinesForVersion(songTwo.trackId, songTwo.versionA)
        val shared = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        lexemeDao.upsertLexemesForVersion(
            songTwo.trackId,
            songTwo.versionA,
            listOf(write(shared, listOf(twoA[0].lyricLineId))),
        )
        assertEquals(1, stateDao.activate(songTwo.trackId, songTwo.versionA, songTwo.versionB))
        val twoB = lexemeDao.lyricLinesForVersion(songTwo.trackId, songTwo.versionB)
        lexemeDao.upsertLexemesForVersion(
            songTwo.trackId,
            songTwo.versionB,
            listOf(write(shared, listOf(twoB[1].lyricLineId))),
        )

        // Song 1 active A (en), Song 2 active B (en): only active occurrences appear.
        val contexts = lexemeDao.observeLexemeContexts(shared.lexemeId, "en").first()
        assertEquals(listOf(songOne.trackId, songTwo.trackId), contexts.map { it.trackId })
        assertEquals(listOf(songOne.versionA, songTwo.versionB), contexts.map { it.versionUuid })
        assertTrue(contexts.none { it.lyricLineId == twoA[0].lyricLineId })

        // Switch Song 2 back to A: the B context disappears, A's appears.
        assertEquals(1, stateDao.activate(songTwo.trackId, songTwo.versionB, songTwo.versionA))
        val afterSwitch = lexemeDao.observeLexemeContexts(shared.lexemeId, "en").first()
        assertEquals(listOf(songOne.versionA, songTwo.versionA), afterSwitch.map { it.versionUuid })
        assertTrue(afterSwitch.none { it.lyricLineId == twoB[1].lyricLineId })
    }

    @Test
    fun librarySummaryIsTaggedWithActiveVersionAndUpdatesInSameTransaction() = runBlocking {
        val song = seedTwoVersionSong()

        var summary = trackDao.observeLibrary().first().single { it.trackId == song.trackId }
        assertEquals(song.versionA, summary.activeVersionUuid)
        assertEquals("en", summary.primaryLanguage)

        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        summary = trackDao.observeLibrary().first().single { it.trackId == song.trackId }
        assertEquals(song.versionB, summary.activeVersionUuid)
        // Language projection travels with the active version in the same write.
        assertEquals("ja", summary.primaryLanguage)
        assertTrue(summary.isMixedLanguage)
    }

    @Test
    fun missingStateIsNeverBackfilledFromTheNewestVersion() = runBlocking {
        val song = seedTwoVersionSong()
        val linesA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionA,
            listOf(write(lexeme("en", "linger"), listOf(linesA[0].lyricLineId))),
        )
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        val shared = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionB,
            listOf(write(shared, listOf(linesB[0].lyricLineId))),
        )

        // Integrity violation simulated directly: no state row.
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM track_lyric_state WHERE trackId = ${song.trackId}",
        )

        assertTrue(trackDao.observeLyricLines(song.trackId).first().isEmpty())
        assertTrue(trackDao.observeLyricLineContexts(song.trackId).first().isEmpty())
        assertTrue(lexemeDao.observeTrackLexemes(song.trackId).first().isEmpty())
        assertTrue(lexemeDao.observeLexemeContexts(shared.lexemeId, "en").first().isEmpty())
        assertNull(trackDao.observeLibrary().first().single { it.trackId == song.trackId }.activeVersionUuid)
        // No fallback to the newest version (B was created later than A).
        assertTrue(lexemeDao.occurrences().isNotEmpty())
    }

    @Test
    fun versionGuardedWritesRejectInactiveForeignAndDeletedTargetsWithoutPartialRows() = runBlocking {
        val song = seedTwoVersionSong()
        val linesA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        val target = lexeme("en", "linger")

        // Target B while A is active -> rejected, not even a lexeme row.
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.VERSION_NOT_ACTIVE),
            lexemeDao.upsertLexemesForVersion(
                song.trackId,
                song.versionB,
                listOf(write(target, listOf(linesB[0].lyricLineId))),
            ),
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())

        // Target A (active) with a B line -> rejected by line ownership.
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.LINE_NOT_IN_VERSION),
            lexemeDao.upsertLexemesForVersion(
                song.trackId,
                song.versionA,
                listOf(write(target, listOf(linesB[0].lyricLineId))),
            ),
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())

        // Foreign Song/version pair is rejected as inactive for this Song.
        val other = seedTwoVersionSong(prefix = "other")
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.VERSION_NOT_ACTIVE),
            lexemeDao.upsertLexemesForVersion(
                song.trackId,
                other.versionA,
                listOf(write(target, listOf(linesA[0].lyricLineId))),
            ),
        )

        // Valid active target writes; repeating it is idempotent.
        val first = lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionA,
            listOf(write(target, listOf(linesA[0].lyricLineId))),
        )
        assertEquals(LexemeWriteOutcome.Written(1), first)
        val repeat = lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionA,
            listOf(write(lexeme("en", "linger", uuid = "another-uuid"), listOf(linesA[0].lyricLineId))),
        )
        assertEquals(LexemeWriteOutcome.Written(0), repeat)
        assertEquals(1, lexemeDao.occurrences().size)

        // Supersede A, then delete it: late writes against the deleted version
        // cannot create rows.
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        assertEquals(1, versionDao.deleteInactive(song.trackId, song.versionA))
        val linesAfterDelete = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        assertTrue(linesAfterDelete.isEmpty())
        assertEquals(
            LexemeWriteOutcome.Rejected(LexemeWriteRejectionReason.VERSION_NOT_ACTIVE),
            lexemeDao.upsertLexemesForVersion(
                song.trackId,
                song.versionA,
                listOf(write(lexeme("en", "late"), listOf(linesA[1].lyricLineId))),
            ),
        )
        // Deleting A cascaded only its lines/occurrences; the shared lexeme stays.
        assertEquals(0, lexemeDao.occurrences().size)
        assertEquals(1, lexemeDao.lexemes().size)
    }

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )

    private suspend fun seedTwoVersionSong(
        prefix: String = "song",
        secondLanguage: String = "ja",
    ): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$prefix-uuid-$stamp",
                title = "Bilingual $prefix",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "$prefix-fingerprint-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = secondLanguage,
            isMixedLanguage = secondLanguage != "en",
            createdAt = 2_000L,
        ).versionUuid

        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(
                line(trackId, versionA, key = "key-1", order = 1, text = "Hold me close", language = "en", start = 1_000L),
                line(trackId, versionA, key = "key-2", order = 2, text = "Never let go", language = "en", start = 5_000L),
                line(trackId, versionA, key = "key-3", order = 3, text = "In the dark", language = "en", start = 9_000L),
            ),
        )
        val secondTexts = if (secondLanguage == "ja") {
            listOf("抱紧我", "别放手", "黑暗中")
        } else {
            listOf("Hold me close again", "Never let go again", "In the dark again")
        }
        // Deliberately the same line keys as version A (equal keys across versions).
        val secondKeys = listOf("key-1", "key-2", "key-3")
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            secondTexts.mapIndexed { index, text ->
                line(
                    trackId,
                    versionB,
                    key = secondKeys[index],
                    order = index + 1,
                    text = text,
                    language = secondLanguage,
                    start = listOf(2_000L, 3_000L, 7_000L)[index],
                )
            },
        )
        return SongFixture(trackId = trackId, versionA = versionA, versionB = versionB)
    }

    private fun line(
        trackId: Long,
        versionUuid: String,
        key: String,
        order: Int,
        text: String,
        language: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$start]$text",
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private fun lexeme(
        language: String,
        form: String,
        uuid: String = "lexeme-$language-$form-${System.nanoTime()}",
    ) = LexemeEntity(
        externalUuid = uuid,
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = "noun",
        ipa = null,
        baseMeaning = null,
        meaningSource = null,
        createdAt = 1_700_000_000_000L,
    )

    private fun write(
        lexeme: LexemeEntity,
        lineIds: List<Long>,
        start: Int = 0,
    ) = LexemeWrite(
        lexeme = lexeme,
        occurrences = lineIds.map { lineId ->
            OccurrenceEntity(
                lexemeId = 0L,
                lyricLineId = lineId,
                language = lexeme.language,
                surface = lexeme.normalizedForm,
                utf16Start = start,
                utf16End = start + 1,
                contextualMeaning = null,
                provenance = null,
                createdAt = 1_700_000_000_000L,
            )
        },
    )
}
