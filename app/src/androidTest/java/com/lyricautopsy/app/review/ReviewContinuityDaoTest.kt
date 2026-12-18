package com.lyricautopsy.app.review

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewEventDao
import com.lyricautopsy.app.data.ReviewStateDao
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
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
 * Ticket 12 AC2/AC3 on a real Room database.
 *
 * Two Songs own occurrences of one shared Lexeme; Song B's example exists only
 * in its inactive version. With Song A's active version, only A's active context
 * is a review example (with its active neighbors and contextual sense). After a
 * note/tag/override edit and one recorded rating, switching Song A to a version
 * without the word removes every active context and returns it exactly when
 * switched back — while Review Events, Review States, counts, overrides, tags
 * and schedule remain byte-for-byte unchanged.
 *
 * A second scenario puts the shared Lexeme in both Songs' active versions:
 * both contexts are review examples in stable Song/line order, switching Song B
 * to a version without the word leaves only Song A active (B's occurrence
 * becomes inactive-only), and switching B back restores both original contexts
 * and B's neighbors without touching any learner or schedule record.
 */
@RunWith(AndroidJUnit4::class)
class ReviewContinuityDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var eventDao: ReviewEventDao
    private lateinit var reviewStateDao: ReviewStateDao
    private lateinit var repository: ReviewRepositoryImpl
    private lateinit var userRepository: UserContentRepository
    private lateinit var writer: ReviewEventWriterImpl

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
        userContentDao = database.userContentDao()
        eventDao = database.reviewEventDao()
        reviewStateDao = database.reviewStateDao()
        repository = ReviewRepositoryImpl(lexemeDao)
        userRepository = UserContentRepositoryImpl(userContentDao, lexemeDao)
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
    fun sharedLexemeKeepsScheduleUserContentAndOnlyActiveContextsAcrossSwitch() = runBlocking {
        val songA = seedTrack("song-a")
        val activeVersionA = requireNotNull(stateDao.activeVersionUuid(songA))
        val alternateVersionA = versionDao.createVersion(
            trackId = songA,
            displayName = "Version A2",
            fileName = "a2.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            songA,
            activeVersionA,
            listOf(
                line(songA, "a-key-1", 1, "First line", 1_000L),
                line(songA, "a-key-2", 2, "Every lingers here", 2_000L),
                line(songA, "a-key-3", 3, "Third line", 3_000L),
            ),
        )
        trackDao.insertLyricLinesForVersion(
            songA,
            alternateVersionA,
            listOf(
                line(songA, "a2-key-1", 1, "No shared word", 1_500L),
                line(songA, "a2-key-2", 2, "Nor here", 2_500L),
            ),
        )

        val songB = seedTrack("song-b")
        val activeVersionB = requireNotNull(stateDao.activeVersionUuid(songB))
        val inactiveVersionB = versionDao.createVersion(
            trackId = songB,
            displayName = "Version B old",
            fileName = "b-old.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            songB,
            activeVersionB,
            listOf(line(songB, "b-key-1", 1, "Song B active line", 1_000L)),
        )
        trackDao.insertLyricLinesForVersion(
            songB,
            inactiveVersionB,
            listOf(line(songB, "b-old-key-1", 1, "Inactive example linger", 1_000L)),
        )

        val linesA = lexemeDao.lyricLinesForVersion(songA, activeVersionA)
        val activeLineId = linesA[1].lyricLineId
        val inactiveLineB = lexemeDao.lyricLinesForVersion(songB, inactiveVersionB).single()
        val lexemeId = insertLexeme("continuity-linger")
        assertTrue(lexemeId > 0L)
        val occurrenceIds = lexemeDao.insertOccurrences(
            listOf(
                occurrence(
                    lexemeId = lexemeId,
                    lyricLineId = activeLineId,
                    surface = "lingers",
                    lineText = "Every lingers here",
                    contextualMeaning = "此处指久久不散",
                ),
                occurrence(
                    lexemeId = lexemeId,
                    lyricLineId = inactiveLineB.lyricLineId,
                    surface = "linger",
                    lineText = "Inactive example linger",
                    contextualMeaning = "旧歌里的语境",
                ),
            ),
        )
        val activeOccurrenceId = occurrenceIds.first()

        // Active neighbors come from A's active lines only (T11 snapshot rule).
        val neighbors = trackDao.observeLyricLineContexts(songA).first()
        assertEquals(
            listOf("First line", "Every lingers here", "Third line"),
            neighbors.map { it.current.normalizedText },
        )
        assertEquals(activeVersionA, neighbors[1].current.versionUuid)
        assertEquals("First line", neighbors[1].previous?.normalizedText)
        assertEquals("Third line", neighbors[1].next?.normalizedText)
        assertTrue(trackDao.observeLyricLines(songA).first().all { it.versionUuid == activeVersionA })

        // Review shows exactly one active context; B's inactive-only example
        // is never a review example (nor a clue-free recall hint).
        val originalContext = repository.observeLexemeContexts(lexemeId, "en").first().single()
        assertEquals(activeOccurrenceId, originalContext.occurrenceId)
        assertEquals(songA, originalContext.trackId)
        assertEquals(activeLineId, originalContext.lyricLineId)
        assertEquals("Every lingers here", originalContext.lineText)
        assertEquals(activeVersionA, originalContext.versionUuid)
        assertEquals("lingers", originalContext.surface)
        assertEquals("此处指久久不散", originalContext.contextualSense())
        assertEquals("逗留；萦绕", originalContext.dictionaryGloss())
        assertFalse(originalContext.lineText == "Inactive example linger")

        // A global Lexeme stays in the review queue/counts even though its only
        // other Song example is inactive.
        assertEquals(
            ReviewLanguageSummary("en", due = 0, newCount = 1, inScope = 1),
            repository.observeLanguageSummaries(NOW).first().single { it.tag == "en" },
        )
        assertTrue(repository.observeLexemeEntries().first().any { it.lexemeId == lexemeId })

        // Learner content: note edit, tag, meaning override.
        userRepository.setNote(lexemeId, "副歌里出现")
        userRepository.addTag(lexemeId, "  Chorus ")
        userRepository.setOverride(lexemeId, UserOverrideField.MEANING, "我记住的释义")
        assertEquals("副歌里出现", userRepository.observeContent(lexemeId).first()!!.note)
        assertEquals(listOf("chorus"), userRepository.observeTags(lexemeId).first())

        // Rate once.
        writer.record(
            ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = true,
            occurredAt = NOW,
        )
        val dueAt = NOW + SEVEN_DAYS_MS
        val eventsBefore = eventDao.events()
        val statesBefore = reviewStateDao.states()
        val contentsBefore = userContentDao.contents()
        val tagsBefore = userContentDao.tags()
        val lexemeTagsBefore = userContentDao.lexemeTags()
        val overridesBefore = userContentDao.overrides()
        val summariesBefore = repository.observeLanguageSummaries(dueAt).first()
        assertEquals(1, eventsBefore.size)
        assertEquals("KNOW", eventsBefore.single().finalRating)
        assertEquals(NOW, eventsBefore.single().occurredAt)
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, eventsBefore.single().schedulerVersion)
        assertEquals(1, statesBefore.size)
        assertEquals(dueAt, statesBefore.single().dueAt)
        assertEquals(1, statesBefore.single().reviewCount)
        assertEquals(
            ReviewLanguageSummary("en", due = 1, newCount = 0, inScope = 1),
            summariesBefore.single { it.tag == "en" },
        )

        // Switch Song A to a version without the word: every active context disappears.
        assertEquals(1, stateDao.activate(songA, activeVersionA, alternateVersionA))
        val alternateNeighbors = trackDao.observeLyricLineContexts(songA).first()
        assertEquals(
            listOf("No shared word", "Nor here"),
            alternateNeighbors.map { it.current.normalizedText },
        )
        assertTrue(alternateNeighbors.all { it.current.versionUuid == alternateVersionA })
        assertEquals("No shared word", alternateNeighbors[1].previous?.normalizedText)
        assertTrue(
            "Inactive-only examples must not keep a review context alive",
            repository.observeLexemeContexts(lexemeId, "en").first().isEmpty(),
        )

        // Queue/counts and every learner record are untouched by the switch.
        assertTrue(repository.observeLexemeEntries().first().any { it.lexemeId == lexemeId })
        assertEquals(summariesBefore, repository.observeLanguageSummaries(dueAt).first())
        assertEquals(eventsBefore, eventDao.events())
        assertEquals(statesBefore, reviewStateDao.states())
        assertEquals(contentsBefore, userContentDao.contents())
        assertEquals(tagsBefore, userContentDao.tags())
        assertEquals(lexemeTagsBefore, userContentDao.lexemeTags())
        assertEquals(overridesBefore, userContentDao.overrides())
        assertEquals("副歌里出现", userRepository.observeContent(lexemeId).first()!!.note)
        assertEquals(listOf("chorus"), userRepository.observeTags(lexemeId).first())
        assertEquals(
            "我记住的释义",
            userRepository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
        )
        assertEquals(Familiarity.UNKNOWN, userRepository.observeContent(lexemeId).first()!!.familiarity)

        // Returning to A returns the original example exactly, and still leaves
        // the recorded schedule, counts and user content unchanged.
        assertEquals(1, stateDao.activate(songA, alternateVersionA, activeVersionA))
        val returned = repository.observeLexemeContexts(lexemeId, "en").first().single()
        assertEquals(originalContext, returned)
        assertEquals("此处指久久不散", returned.contextualSense())
        assertEquals("逗留；萦绕", returned.dictionaryGloss())
        assertEquals(eventsBefore, eventDao.events())
        assertEquals(statesBefore, reviewStateDao.states())
        assertEquals(contentsBefore, userContentDao.contents())
        assertEquals(tagsBefore, userContentDao.tags())
        assertEquals(lexemeTagsBefore, userContentDao.lexemeTags())
        assertEquals(overridesBefore, userContentDao.overrides())
        assertEquals(summariesBefore, repository.observeLanguageSummaries(dueAt).first())
    }

    @Test
    fun twoActiveSongsStayReviewableAndSwitchingOneBackRestoresItsOriginalContext() = runBlocking {
        val songA = seedTrack("song-a-both")
        val activeVersionA = requireNotNull(stateDao.activeVersionUuid(songA))
        trackDao.insertLyricLinesForVersion(
            songA,
            activeVersionA,
            listOf(
                line(songA, "a-key-1", 1, "A first line", 1_000L),
                line(songA, "a-key-2", 2, "A lingers here", 2_000L),
                line(songA, "a-key-3", 3, "A last line", 3_000L),
            ),
        )

        val songB = seedTrack("song-b-both")
        val activeVersionB = requireNotNull(stateDao.activeVersionUuid(songB))
        val alternateVersionB = versionDao.createVersion(
            trackId = songB,
            displayName = "Version B2",
            fileName = "b2.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            songB,
            activeVersionB,
            listOf(
                line(songB, "b-key-1", 1, "B first line", 1_000L),
                line(songB, "b-key-2", 2, "B lingers there", 2_000L),
                line(songB, "b-key-3", 3, "B last line", 3_000L),
            ),
        )
        trackDao.insertLyricLinesForVersion(
            songB,
            alternateVersionB,
            listOf(line(songB, "b2-key-1", 1, "B alternate line", 1_500L)),
        )

        val lexemeId = insertLexeme("continuity-both-active")
        val lineA = lexemeDao.lyricLinesForVersion(songA, activeVersionA)[1]
        val lineB = lexemeDao.lyricLinesForVersion(songB, activeVersionB)[1]
        val occurrenceIds = lexemeDao.insertOccurrences(
            listOf(
                occurrence(
                    lexemeId = lexemeId,
                    lyricLineId = lineA.lyricLineId,
                    surface = "lingers",
                    lineText = "A lingers here",
                    contextualMeaning = "A 的语境义",
                ),
                occurrence(
                    lexemeId = lexemeId,
                    lyricLineId = lineB.lyricLineId,
                    surface = "lingers",
                    lineText = "B lingers there",
                    contextualMeaning = "B 的语境义",
                ),
            ),
        )
        val occurrenceAId = occurrenceIds[0]
        val occurrenceBId = occurrenceIds[1]

        // Each Song's active neighbors come only from its own active version.
        val neighborsA = trackDao.observeLyricLineContexts(songA).first()
        assertEquals(
            listOf("A first line", "A lingers here", "A last line"),
            neighborsA.map { it.current.normalizedText },
        )
        assertEquals("A first line", neighborsA[1].previous?.normalizedText)
        assertEquals("A last line", neighborsA[1].next?.normalizedText)
        assertTrue(neighborsA.all { it.current.versionUuid == activeVersionA })

        val neighborsB = trackDao.observeLyricLineContexts(songB).first()
        assertEquals(
            listOf("B first line", "B lingers there", "B last line"),
            neighborsB.map { it.current.normalizedText },
        )
        assertEquals("B first line", neighborsB[1].previous?.normalizedText)
        assertEquals("B last line", neighborsB[1].next?.normalizedText)
        assertTrue(neighborsB.all { it.current.versionUuid == activeVersionB })

        // Both active occurrences are review contexts, in stable Song/line order.
        val initialContexts = repository.observeLexemeContexts(lexemeId, "en").first()
        assertEquals(2, initialContexts.size)
        assertEquals(listOf(songA, songB), initialContexts.map { it.trackId })
        assertEquals(initialContexts, orderReviewContexts(initialContexts, "en"))
        val contextA = initialContexts[0]
        val contextB = initialContexts[1]
        assertEquals(occurrenceAId, contextA.occurrenceId)
        assertEquals(lineA.lyricLineId, contextA.lyricLineId)
        assertEquals(activeVersionA, contextA.versionUuid)
        assertEquals("A lingers here", contextA.lineText)
        assertEquals("A 的语境义", contextA.contextualSense())
        assertEquals("B 的语境义", contextB.contextualSense())
        assertEquals(occurrenceBId, contextB.occurrenceId)
        assertEquals(lineB.lyricLineId, contextB.lyricLineId)
        assertEquals(activeVersionB, contextB.versionUuid)
        assertEquals("B lingers there", contextB.lineText)
        assertEquals("逗留；萦绕", contextB.dictionaryGloss())
        assertEquals(
            ReviewLanguageSummary("en", due = 0, newCount = 1, inScope = 1),
            repository.observeLanguageSummaries(NOW).first().single { it.tag == "en" },
        )

        // Learner content and one rating, then snapshot everything that must survive switches.
        userRepository.setNote(lexemeId, "两首歌里都出现")
        userRepository.addTag(lexemeId, "  Chorus ")
        userRepository.setOverride(lexemeId, UserOverrideField.MEANING, "我记住的释义")
        writer.record(
            ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = true,
            occurredAt = NOW,
        )
        val dueAt = NOW + SEVEN_DAYS_MS
        val eventsBefore = eventDao.events()
        val statesBefore = reviewStateDao.states()
        val contentsBefore = userContentDao.contents()
        val tagsBefore = userContentDao.tags()
        val lexemeTagsBefore = userContentDao.lexemeTags()
        val overridesBefore = userContentDao.overrides()
        val summariesNowBefore = repository.observeLanguageSummaries(NOW).first()
        val summariesDueBefore = repository.observeLanguageSummaries(dueAt).first()
        assertEquals(1, eventsBefore.size)
        assertEquals(1, statesBefore.size)
        assertEquals(dueAt, statesBefore.single().dueAt)
        assertEquals(
            ReviewLanguageSummary("en", due = 1, newCount = 0, inScope = 1),
            summariesDueBefore.single { it.tag == "en" },
        )

        // Switch B to a version without the word: B's occurrence becomes inactive-only.
        assertEquals(1, stateDao.activate(songB, activeVersionB, alternateVersionB))
        val switchedNeighborsB = trackDao.observeLyricLineContexts(songB).first()
        assertEquals(
            listOf("B alternate line"),
            switchedNeighborsB.map { it.current.normalizedText },
        )
        assertTrue(switchedNeighborsB.all { it.current.versionUuid == alternateVersionB })
        val afterSwitchB = repository.observeLexemeContexts(lexemeId, "en").first()
        assertEquals(listOf(contextA), afterSwitchB)
        assertTrue(afterSwitchB.none { it.trackId == songB })
        assertEquals(eventsBefore, eventDao.events())
        assertEquals(statesBefore, reviewStateDao.states())
        assertEquals(contentsBefore, userContentDao.contents())
        assertEquals(tagsBefore, userContentDao.tags())
        assertEquals(lexemeTagsBefore, userContentDao.lexemeTags())
        assertEquals(overridesBefore, userContentDao.overrides())
        assertEquals(summariesNowBefore, repository.observeLanguageSummaries(NOW).first())
        assertEquals(summariesDueBefore, repository.observeLanguageSummaries(dueAt).first())

        // Switching B back restores both active contexts and B's original neighbors/sense.
        assertEquals(1, stateDao.activate(songB, alternateVersionB, activeVersionB))
        val restoredNeighborsB = trackDao.observeLyricLineContexts(songB).first()
        assertEquals(neighborsB, restoredNeighborsB)
        assertEquals("B first line", restoredNeighborsB[1].previous?.normalizedText)
        assertEquals("B last line", restoredNeighborsB[1].next?.normalizedText)
        val restoredContexts = repository.observeLexemeContexts(lexemeId, "en").first()
        assertEquals(initialContexts, restoredContexts)
        assertEquals(contextB, restoredContexts[1])
        assertEquals("B 的语境义", restoredContexts[1].contextualSense())
        assertEquals("逗留；萦绕", restoredContexts[1].dictionaryGloss())
        assertEquals(eventsBefore, eventDao.events())
        assertEquals(statesBefore, reviewStateDao.states())
        assertEquals(contentsBefore, userContentDao.contents())
        assertEquals(tagsBefore, userContentDao.tags())
        assertEquals(lexemeTagsBefore, userContentDao.lexemeTags())
        assertEquals(overridesBefore, userContentDao.overrides())
        assertEquals(summariesNowBefore, repository.observeLanguageSummaries(NOW).first())
        assertEquals(summariesDueBefore, repository.observeLanguageSummaries(dueAt).first())
    }

    // --- fixtures -----------------------------------------------------------

    private suspend fun seedTrack(prefix: String): Long = trackDao.insertTrack(
        TrackEntity(
            externalUuid = "$prefix-${System.nanoTime()}",
            title = "Title $prefix",
            artist = null,
            durationMs = 20_000L,
            primaryLanguage = "en",
            isMixedLanguage = false,
            sourceFingerprint = "$prefix-fp-${System.nanoTime()}",
            createdAt = NOW,
        ),
    )

    private fun line(
        trackId: Long,
        key: String,
        order: Int,
        text: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private suspend fun insertLexeme(externalUuid: String): Long = lexemeDao.insertLexeme(
        LexemeEntity(
            externalUuid = externalUuid,
            language = "en",
            normalizedForm = "linger",
            displayForm = "linger",
            partOfSpeech = "verb",
            ipa = "/ˈlɪŋɡə/",
            reading = null,
            baseMeaning = "逗留；萦绕",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = NOW,
        ),
    )

    private fun occurrence(
        lexemeId: Long,
        lyricLineId: Long,
        surface: String,
        lineText: String,
        contextualMeaning: String,
    ) = OccurrenceEntity(
        lexemeId = lexemeId,
        lyricLineId = lyricLineId,
        language = "en",
        surface = surface,
        utf16Start = lineText.indexOf(surface),
        utf16End = lineText.indexOf(surface) + surface.length,
        contextualMeaning = contextualMeaning,
        provenance = LexemeProvenance.GENERATED.storageKey,
        createdAt = NOW,
    )

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1_000L
    }
}
