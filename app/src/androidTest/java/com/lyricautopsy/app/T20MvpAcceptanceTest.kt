package com.lyricautopsy.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import com.lyricautopsy.app.review.PLACEHOLDER_SCHEDULER_VERSION
import com.lyricautopsy.app.review.ReviewEventWriterImpl
import com.lyricautopsy.app.review.ReviewFinalResult
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.review.SimpleReviewSchedulePolicy
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T20 MVP acceptance: the four approved fictional songs from the prototype
 * draft (`docs/init/prototype-draft.md`) drive the whole offline core loop on a
 * real in-memory Room database — import the lines, extract lexemes, read the
 * review home counts, search the library and confirm judgements — with no
 * network at all.
 *
 * The songs are the acceptance fixture because they cover the cases the spec
 * calls out: `linger` shared by two English songs, the Japanese head form `残る`
 * behind the surface `残って`, and a song mixing Japanese and English lines.
 * Grammar Pack cases are exercised by the grammar contract suite; the last test
 * pins the "no cloud dependency" promise at the package level.
 */
@RunWith(AndroidJUnit4::class)
class T20MvpAcceptanceTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var extraction: LexemeExtractionService
    private lateinit var reviews: ReviewRepositoryImpl
    private lateinit var search: SearchRepositoryImpl
    private lateinit var writer: ReviewEventWriterImpl

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        extraction = LexemeExtractionService(
            lexemeDao = database.lexemeDao(),
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        )
        reviews = ReviewRepositoryImpl(database.lexemeDao())
        search = SearchRepositoryImpl(database.searchDao())
        writer = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = SimpleReviewSchedulePolicy(),
            now = { NOW },
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun theFourApprovedSongsCompleteTheEnglishAndJapaneseCoreLoop() = runBlocking {
        val songs = seedApprovedSongs()
        songs.trackIds.values.forEach { trackId ->
            extraction.extractTrack(
                trackId,
                requireNotNull(database.trackLyricStateDao().activeVersionUuid(trackId)),
                now = NOW,
            )
        }

        // "linger" is one review unit shared by two English songs and the mixed
        // song: one lexeme, three lines, three different songs.
        val linger = database.lexemeDao().findLexeme("en", "linger")!!
        assertEquals("linger", linger.normalizedForm)
        assertEquals(
            1,
            database.lexemeDao().lexemes()
                .count { it.language == "en" && it.normalizedForm == "linger" },
        )
        val lingerHits = database.lexemeDao().occurrences()
            .filter { it.lexemeId == linger.lexemeId }
        assertEquals(3, lingerHits.size)
        assertEquals(3, lingerHits.map { it.lyricLineId }.distinct().size)
        assertEquals(
            setOf(MIDNIGHT_STATIC, PAPER_SATELLITES, MIXED_SONG),
            songs.titlesOf(lingerHits.map { it.lyricLineId }),
        )

        // 残っている is shown by its head form 残る, and two Japanese songs share
        // that one unit.
        val nokoru = database.lexemeDao().findLexeme("ja", "残る")!!
        assertEquals("のこる", nokoru.reading)
        val nokoruHits = database.lexemeDao().occurrences()
            .filter { it.lexemeId == nokoru.lexemeId }
        assertEquals(2, nokoruHits.size)
        assertEquals(
            setOf(RAINY_FILM, MIXED_SONG),
            songs.titlesOf(nokoruHits.map { it.lyricLineId }),
        )
        assertTrue(nokoruHits.all { it.surface.startsWith("残って") })

        // The mixed song keeps both languages apart: each occurrence carries the
        // language of the line it came from, not the song's primary language.
        val mixedLineIds = songs.lineIds.getValue(MIXED_SONG)
        assertEquals("en", lingerHits.single { it.lyricLineId in mixedLineIds }.language)
        assertEquals("ja", nokoruHits.single { it.lyricLineId in mixedLineIds }.language)

        // English rows carry IPA and never a kana reading; Japanese rows the
        // reverse and never borrow the English pronunciation field.
        assertNotNull(linger.ipa)
        assertNull(linger.reading)
        assertNull(nokoru.ipa)
        assertNotNull(nokoru.reading)
        val lexemes = database.lexemeDao().lexemes()
        assertTrue(lexemes.filter { it.language == "en" }.all { it.reading == null })
        assertTrue(lexemes.filter { it.language == "ja" }.all { it.ipa == null })

        // Every approved song reached the local library.
        assertEquals(4, database.trackDao().observeLibrary().first().size)

        // Review home, before any review: every lexeme is new and none is due.
        val summaries = reviews.observeLanguageSummaries(now = NOW).first()
        val englishSummary = summaries.single { it.tag == "en" }
        val japaneseSummary = summaries.single { it.tag == "ja" }
        assertTrue(englishSummary.newCount > 0)
        assertTrue(japaneseSummary.newCount > 0)
        assertEquals(0, englishSummary.due)
        assertEquals(0, japaneseSummary.due)

        // Search finds the lexeme and its lyric lines for both languages, and the
        // kana reading finds the Japanese head form.
        val lingerResults = search.search("linger").first()
        assertTrue(
            lingerResults.any {
                it.kind == SearchResultKind.LEXEME && it.title.contains("linger")
            },
        )
        assertEquals(3, lingerResults.count { it.kind == SearchResultKind.LYRIC_LINE })

        val sokuResults = search.search("残って").first()
        assertTrue(
            sokuResults.any {
                it.kind == SearchResultKind.LEXEME && it.title.contains("残る")
            },
        )
        assertEquals(2, sokuResults.count { it.kind == SearchResultKind.LYRIC_LINE })

        assertTrue(
            search.search("残る").first().any {
                it.kind == SearchResultKind.LEXEME && it.title.contains("残る")
            },
        )
    }

    @Test
    fun theThreeRatingFlowRecordsExactlyOneEventAndStatePerLexeme() = runBlocking {
        val songs = seedApprovedSongs()
        songs.trackIds.values.forEach { trackId ->
            extraction.extractTrack(
                trackId,
                requireNotNull(database.trackLyricStateDao().activeVersionUuid(trackId)),
                now = NOW,
            )
        }

        // Extraction and preview only build the vocabulary: nothing is reviewed
        // and no state exists yet.
        assertTrue(database.reviewEventDao().events().isEmpty())
        assertTrue(database.reviewStateDao().states().isEmpty())

        assertEquals(
            listOf("认识", "模糊", "忘记"),
            ReviewRating.entries.map { it.label },
        )

        val linger = database.lexemeDao().findLexeme("en", "linger")!!
        writer.record(
            ReviewFinalResult(
                lexemeId = linger.lexemeId,
                initialRating = ReviewRating.FUZZY,
                finalRating = ReviewRating.FORGET,
                responseTimeMs = 1_200L,
            ),
            detailOpened = true,
            occurredAt = NOW,
        )

        val events = database.reviewEventDao().eventsForLexeme(linger.lexemeId)
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("FUZZY", event.initialRating)
        assertEquals("FORGET", event.finalRating)
        assertTrue(event.wasRerated)
        assertTrue(event.detailOpened)
        assertEquals(1_200L, event.responseTimeMs)
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, event.schedulerVersion)
        assertEquals(NOW, event.occurredAt)

        val firstState = database.reviewStateDao().stateFor(linger.lexemeId)!!
        assertEquals("FORGET", firstState.lastRating)
        assertEquals(1, firstState.reviewCount)
        assertEquals(NOW, firstState.lastReviewedAt)
        assertEquals(NOW + DAY_MS, firstState.dueAt)

        // A second confirmation appends a second event and updates the same state
        // row instead of creating a second one.
        writer.record(
            ReviewFinalResult(
                lexemeId = linger.lexemeId,
                initialRating = ReviewRating.KNOW,
                finalRating = ReviewRating.KNOW,
            ),
            detailOpened = true,
            occurredAt = NOW + 1_000L,
        )

        assertEquals(2, database.reviewEventDao().eventsForLexeme(linger.lexemeId).size)
        val secondState = database.reviewStateDao().stateFor(linger.lexemeId)!!
        assertEquals(2, secondState.reviewCount)
        assertEquals("KNOW", secondState.lastRating)
        assertEquals(NOW + 1_000L + WEEK_MS, secondState.dueAt)

        // The Japanese head form is reviewed once, even though it occurs in two
        // songs: states are per lexeme, not per occurrence.
        val nokoru = database.lexemeDao().findLexeme("ja", "残る")!!
        writer.record(
            ReviewFinalResult(
                lexemeId = nokoru.lexemeId,
                initialRating = ReviewRating.FORGET,
                finalRating = ReviewRating.FORGET,
            ),
            detailOpened = false,
            occurredAt = NOW,
        )

        assertEquals(1, database.reviewEventDao().eventsForLexeme(nokoru.lexemeId).size)
        assertNotNull(database.reviewStateDao().stateFor(nokoru.lexemeId))
        assertEquals(2, database.reviewStateDao().states().size)
    }

    @Test
    @Suppress("DEPRECATION")
    fun theAppDeclaresNoNetworkPermission() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions?.toList().orEmpty()

        // The core loop is fully local, so the package must not ask for network.
        assertFalse(requested.contains(Manifest.permission.INTERNET))
        assertFalse(requested.contains(Manifest.permission.ACCESS_NETWORK_STATE))
    }

    /**
     * Seeds the four approved songs and returns where they landed, so an
     * occurrence's line can be mapped back to the song it came from.
     */
    private suspend fun seedApprovedSongs(): ApprovedSongs {
        val midnight = seedSong(
            title = MIDNIGHT_STATIC,
            primaryLanguage = "en",
            lines = listOf("Every memory seems to linger in the dark." to "en"),
        )
        val satellites = seedSong(
            title = PAPER_SATELLITES,
            primaryLanguage = "en",
            lines = listOf("Let the last note linger after you are gone." to "en"),
        )
        val rainyFilm = seedSong(
            title = RAINY_FILM,
            primaryLanguage = "ja",
            lines = listOf("君の声がまだ心に残っている。" to "ja"),
        )
        val letter = seedSong(
            title = MIXED_SONG,
            primaryLanguage = "ja",
            lines = listOf(
                "昨日の約束が胸に残っている。" to "ja",
                "I still linger in the silence." to "en",
            ),
        )
        return ApprovedSongs(
            trackIds = mapOf(
                MIDNIGHT_STATIC to midnight.first,
                PAPER_SATELLITES to satellites.first,
                RAINY_FILM to rainyFilm.first,
                MIXED_SONG to letter.first,
            ),
            lineIds = mapOf(
                MIDNIGHT_STATIC to midnight.second,
                PAPER_SATELLITES to satellites.second,
                RAINY_FILM to rainyFilm.second,
                MIXED_SONG to letter.second,
            ),
        )
    }

    private suspend fun seedSong(
        title: String,
        primaryLanguage: String,
        lines: List<Pair<String, String>>,
    ): Pair<Long, List<Long>> {
        val trackDao = database.trackDao()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "t20-uuid-$title",
                title = title,
                artist = "Approved Fixture",
                durationMs = 225_000L,
                primaryLanguage = primaryLanguage,
                sourceFingerprint = "t20-fingerprint-$title",
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            lines.mapIndexed { index, (text, language) ->
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = index + 1,
                    rawStartTimeMs = 1_000L * (index + 1),
                    rawEndTimeMs = null,
                    rawLineNumber = index + 1,
                    rawText = text,
                    startTimeMs = 1_000L * (index + 1),
                    endTimeMs = 1_000L * (index + 2),
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
        val lineIds = trackDao.observeLyricLines(trackId).first().map { it.lyricLineId }
        return trackId to lineIds
    }

    /** Seeded ids of the four approved songs, keyed by title. */
    private class ApprovedSongs(
        val trackIds: Map<String, Long>,
        val lineIds: Map<String, List<Long>>,
    ) {
        /** The song titles that own [lineIds], so shared lexemes can be proven. */
        fun titlesOf(lineIds: List<Long>): Set<String> = lineIds.mapTo(mutableSetOf()) { lineId ->
            this.lineIds.entries.single { (_, ids) -> lineId in ids }.key
        }
    }

    private companion object {
        /** Fixed clock for the whole acceptance run. */
        const val NOW = 1_700_000_100_000L

        const val MIDNIGHT_STATIC = "Midnight Static"
        const val PAPER_SATELLITES = "Paper Satellites"
        const val RAINY_FILM = "雨上がりのフィルム"
        const val MIXED_SONG = "午前四時の手紙"

        /** `SimpleReviewSchedulePolicy` intervals, restated so drift is visible. */
        const val DAY_MS = 86_400_000L
        const val WEEK_MS = 604_800_000L
    }
}
