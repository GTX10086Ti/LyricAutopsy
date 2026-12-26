package com.lyricautopsy.app.search

import androidx.room.Room
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsDisplayed
import com.lyricautopsy.app.library.LexemeLookup
import org.junit.Rule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Cold-start on the full-suite device run can exceed 10s before first content. */
private const val COMPOSE_COLD_START_TIMEOUT_MS = 30_000L

/**
 * Ticket 12 AC1 at the Room search seam: every search query (line hits, nested
 * first-hit lexeme projections, the surface OR branch and user notes/tags) reads
 * only each Song's active lyric version, before ordering/limits. Inactive
 * versions never contribute a line, snippet, surface match or navigation target.
 * Global headwords, readings, glosses, overrides, notes and tags stay searchable
 * even when their Lexeme has no active occurrence (the `0` sentinel).
 */
@RunWith(AndroidJUnit4::class)
class SearchActiveVersionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun lookupRetainsMeaningWhenTheLastExampleBecomesInactive() {
        val song = runBlocking { seedTwoVersionSong("lookup", "Every lingered lingered") }
        val id = runBlocking {
            val line = trackDao.observeLyricLines(song.trackId).first()[1]
            lexemeDao.upsertLexemesForVersion(
                song.trackId, song.versionA,
                listOf(LexemeWrite(lexeme("linger", "逗留"), listOf(
                    occurrence(0, line.lyricLineId, "lingered", 6),
                    occurrence(0, line.lyricLineId, "lingered", 15),
                ))),
            )
            requireNotNull(lexemeDao.findLexeme("en", "linger")).lexemeId
        }
        val seededContexts = runBlocking { lexemeDao.observeLexemeContexts(id, "en").first() }
        assertEquals("contexts before UI", 2, seededContexts.size)
        compose.setContent {
            LexemeLookup(id, lexemeDao, trackDao, null, null, null) {}
        }
        fun awaitText(text: String) {
            compose.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        }
        awaitText("歌词语境（2 处）")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("第 16 字", substring = true))
        compose.onNodeWithText("第 16 字", substring = true).performScrollTo().performClick()
        awaitText("当前句")
        compose.onNodeWithTag("current_lyric_text").assertTextContains("Every lingered lingered")
        runBlocking { stateDao.activate(song.trackId, song.versionA, song.versionB) }
        awaitText("暂无歌词语境")
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("逗留", substring = true))
        // The meaning appears in the summary and the built-in alternatives card;
        // assert the summary card by its stable tag instead of an ambiguous text match.
        compose.onNodeWithTag("lexeme_detail_meaning")
            .assertIsDisplayed()
            .assertTextContains("逗留", substring = true)
        compose.onNodeWithText("Every lingered lingered", substring = true).assertDoesNotExist()
    }

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var searchDao: SearchDao
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao
    private lateinit var userContentDao: UserContentDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        searchDao = database.searchDao()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
        userContentDao = database.userContentDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun lyricLineHitsOnlyMatchActiveNormalizedOriginals() = runBlocking {
        val song = seedTwoVersionSong("search-lines")
        val activeLines = trackDao.observeLyricLines(song.trackId).first()
        assertEquals(2, activeLines.size)
        assertEquals(listOf("Hold me close", "Every lingered here"), activeLines.map { it.normalizedText })

        val activeHit = searchDao.observeLyricLineHits(pattern("hold me")).first().single()
        assertEquals(song.trackId, activeHit.trackId)
        assertEquals(activeLines.first().lyricLineId, activeHit.lyricLineId)
        assertEquals("Hold me close", activeHit.text)

        // Bilingual raw text and the secondary translation row are never searched.
        assertTrue(searchDao.observeLyricLineHits(pattern("抱紧我")).first().isEmpty())
        // The inactive version's normalized original is not a live line hit.
        assertTrue(searchDao.observeLyricLineHits(pattern("Let me go")).first().isEmpty())

        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        val inactiveNow = searchDao.observeLyricLineHits(pattern("hold me")).first()
        assertTrue(inactiveNow.isEmpty())
        val bHit = searchDao.observeLyricLineHits(pattern("let me go")).first().single()
        assertEquals(song.versionB, trackDao.observeLyricLines(song.trackId).first()
            .single { it.lyricLineId == bHit.lyricLineId }.versionUuid)
    }

    @Test
    fun lexemeFirstHitAndSurfaceBranchUseOnlyActiveOccurrences() = runBlocking {
        val song = seedTwoVersionSong("search-lexeme")
        val linesA = trackDao.observeLyricLines(song.trackId).first()
        val activeOccurrenceLine = linesA[1]
        // Active occurrence sits on line 2 ("Every lingered here").
        val linger = lexeme("linger", "逗留；萦绕")
        lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionA,
            listOf(write(linger, activeOccurrenceLine.lyricLineId, "lingered", start = 6)),
        )
        val lingerId = requireNotNull(lexemeDao.findLexeme("en", "linger")).lexemeId

        // Inactive occurrence on line 1 would be the first hit if inactive
        // versions leaked; its unique surface must also never match.
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        lexemeDao.insertOccurrences(
            listOf(
                occurrence(
                    lexemeId = lingerId,
                    lineId = linesB.first().lyricLineId,
                    surface = "lingersold",
                    start = 0,
                ),
            ),
        )

        val lemmaHit = searchDao.observeLexemeHits(pattern("linger"), folded("linger"))
            .first().single { it.lexemeId == lingerId }
        assertEquals(song.trackId, lemmaHit.trackId)
        assertEquals(activeOccurrenceLine.lyricLineId, lemmaHit.lyricLineId)
        assertEquals("lingered", lemmaHit.surface)

        // The active surface OR branch matches...
        val activeSurface = searchDao.observeLexemeHits(pattern("lingered"), folded("lingered"))
            .first().single { it.lexemeId == lingerId }
        assertEquals("lingered", activeSurface.surface)
        // ...while an inactive-only surface matches nothing at all.
        assertTrue(
            searchDao.observeLexemeHits(pattern("lingersold"), folded("lingersold"))
                .first().none { it.lexemeId == lingerId },
        )

        // Switch to B: the same active-first-hit rule follows the new version.
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        val switched = searchDao.observeLexemeHits(pattern("linger"), folded("linger"))
            .first().single { it.lexemeId == lingerId }
        assertEquals(linesB.first().lyricLineId, switched.lyricLineId)
        assertEquals("lingersold", switched.surface)
    }

    @Test
    fun globalHeadwordsReadingsGlossesAndOverridesStaySearchableWithoutActiveOccurrence() = runBlocking {
        val song = seedTwoVersionSong("search-global")
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        val vanish = LexemeEntity(
            externalUuid = "vanish-global-uuid",
            language = "ja",
            normalizedForm = "消える",
            displayForm = "消える",
            partOfSpeech = "動詞",
            ipa = null,
            reading = "きえる",
            baseMeaning = "消失",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = NOW,
        )
        // Its only occurrence is in the Song's inactive version.
        lexemeDao.insertLexeme(vanish)
        val vanishId = requireNotNull(lexemeDao.findLexeme("ja", "消える")).lexemeId
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = vanishId,
                    lyricLineId = linesB.first().lyricLineId,
                    language = "ja",
                    surface = "消えた",
                    utf16Start = 0,
                    utf16End = 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        assertTrue(lexemeDao.observeLexemeContexts(vanishId, "ja").first().isEmpty())

        // The inactive-only surface is excluded from the OR branch.
        assertTrue(
            searchDao.observeLexemeHits(pattern("消えた"), folded("消えた"))
                .first().none { it.lexemeId == vanishId },
        )

        // Headword, reading (hiragana and folded katakana) and dictionary gloss
        // still find the global Lexeme, with the no-context sentinels.
        listOf("消える", "きえる", "キエル", "消失").forEach { query ->
            val hit = searchDao.observeLexemeHits(pattern(query), folded(query))
                .first().single { it.lexemeId == vanishId }
            assertEquals("query=$query", 0L, hit.trackId)
            assertEquals("query=$query", 0L, hit.lyricLineId)
            assertEquals("query=$query", "", hit.surface)
            assertEquals("消える", hit.lemma)
            assertEquals("きえる", hit.reading)
        }

        // A learner override is searchable and displayed without touching the dictionary gloss.
        userContentDao.upsertOverride(
            UserOverrideEntity(
                lexemeId = vanishId,
                field = UserOverrideField.MEANING.storageKey,
                value = "我记住的消逝",
                updatedAt = NOW,
            ),
        )
        val overrideHit = searchDao.observeLexemeHits(pattern("我记住的消逝"), folded("我记住的消逝"))
            .first().single { it.lexemeId == vanishId }
        assertEquals("我记住的消逝", overrideHit.meaning)
        assertEquals(0L, overrideHit.trackId)
        assertTrue(
            searchDao.observeLexemeHits(pattern("消失"), folded("消失"))
                .first().any { it.lexemeId == vanishId && it.meaning == "我记住的消逝" },
        )
        assertEquals("消失", lexemeDao.findLexeme("ja", "消える")!!.baseMeaning)
    }

    @Test
    fun userNotesAndTagsStaySearchableWithoutActiveOccurrence() = runBlocking {
        val song = seedTwoVersionSong("search-user")
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        val lexeme = lexeme("linger", "逗留")
        lexemeDao.insertLexeme(lexeme)
        val lexemeId = requireNotNull(lexemeDao.findLexeme("en", "linger")).lexemeId
        // Only an inactive occurrence exists.
        lexemeDao.insertOccurrences(
            listOf(occurrence(lexemeId, linesB.first().lyricLineId, "linger", start = 0)),
        )
        userContentDao.upsertContent(
            UserLexemeContentEntity(
                lexemeId = lexemeId,
                note = "副歌里出现",
                familiarity = Familiarity.LEARNING.storageKey,
                hidden = false,
                updatedAt = NOW,
            ),
        )
        userContentDao.attachTag(lexemeId, "副歌", NOW)

        val hits = searchDao.observeUserContentHits(pattern("副歌")).first()
        assertEquals(2, hits.size)
        assertEquals(setOf(0, 1), hits.map { it.isTag }.toSet())
        assertTrue(hits.all { it.lexemeId == lexemeId })
        assertTrue(hits.all { it.lemma == "linger" })
        assertTrue(hits.all { it.trackId == 0L })
        assertTrue(hits.all { it.lyricLineId == 0L })
        assertEquals(setOf("副歌里出现", "副歌"), hits.map { it.content }.toSet())
        assertTrue(hits.single { it.isTag == 1 }.tagId != null)

        // The same note also remains findable from the note-only pattern; raw
        // bilingual text or a translation still never matches a lyric line hit.
        assertTrue(searchDao.observeLyricLineHits(pattern("抱紧我")).first().isEmpty())
        assertTrue(searchDao.observeUserContentHits(pattern("不存在的笔记")).first().isEmpty())
    }

    @Test
    fun combinedRepositoryReturnsGlobalNoContextHitAndNeverTargetsInactiveSurface() = runBlocking {
        val song = seedTwoVersionSong("search-repo")
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        val lexemeId = seedLexemeWithSurface(
            lexeme("depart", "离开"),
            lineId = linesB.first().lyricLineId,
            surface = "departed",
        )
        val repository = SearchRepositoryImpl(searchDao)

        val globalHit = repository.search("depart").first().single { it.kind == SearchResultKind.LEXEME }
        assertEquals(lexemeId, globalHit.lexemeId)
        assertEquals(0L, globalHit.trackId)
        assertNull(globalHit.lyricLineId)
        assertEquals("离开", globalHit.detail)
        assertEquals(SearchOpenTarget.NoCurrentContext, searchOpenTarget(globalHit))

        assertTrue(
            repository.search("departed").first().none {
                it.kind == SearchResultKind.LEXEME && it.lexemeId == lexemeId
            },
        )
    }

    // --- fixtures -----------------------------------------------------------

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )

    private suspend fun seedTwoVersionSong(prefix: String, second: String = "Every lingered here"): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$prefix-song-$stamp",
                title = "Search $prefix",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "$prefix-fingerprint-$stamp",
                createdAt = NOW,
            ),
        )
        val versionA = requireNotNull(stateDao.activeVersionUuid(trackId))
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(
                line(
                    trackId,
                    key = "key-1",
                    order = 1,
                    normalized = "Hold me close",
                    rawText = "Hold me close 抱紧我",
                    translation = "抱紧我",
                    start = 1_000L,
                ),
                line(
                    trackId,
                    key = "key-2",
                    order = 2,
                    normalized = second,
                    rawText = second,
                    start = 3_000L,
                ),
            ),
        )
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Inactive $prefix",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(
                line(
                    trackId,
                    key = "key-1",
                    order = 1,
                    normalized = "Let me go",
                    rawText = "Let me go 让我走",
                    translation = "让我走",
                    start = 2_000L,
                ),
            ),
        )
        return SongFixture(trackId, versionA, versionB)
    }

    private fun line(
        trackId: Long,
        key: String,
        order: Int,
        normalized: String,
        rawText: String,
        translation: String? = null,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = rawText,
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = normalized,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
        translationText = translation,
    )

    private fun lexeme(form: String, meaning: String?, uuid: String = "uuid-$form-${System.nanoTime()}") =
        LexemeEntity(
            externalUuid = uuid,
            language = "en",
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "verb",
            ipa = null,
            reading = null,
            baseMeaning = meaning,
            meaningSource = if (meaning != null) LexemeProvenance.DICTIONARY.storageKey else null,
            createdAt = NOW,
        )

    private fun write(
        lexeme: LexemeEntity,
        lineId: Long,
        surface: String,
        start: Int,
    ) = LexemeWrite(
        lexeme = lexeme,
        occurrences = listOf(
            occurrence(lexemeId = 0L, lineId = lineId, surface = surface, start = start),
        ),
    )

    private fun occurrence(
        lexemeId: Long,
        lineId: Long,
        surface: String,
        start: Int,
    ) = OccurrenceEntity(
        lexemeId = lexemeId,
        lyricLineId = lineId,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = start + surface.length,
        contextualMeaning = null,
        provenance = null,
        createdAt = NOW,
    )

    private suspend fun seedLexemeWithSurface(
        lexeme: LexemeEntity,
        lineId: Long,
        surface: String,
    ): Long {
        lexemeDao.insertLexeme(lexeme)
        val id = requireNotNull(lexemeDao.findLexeme(lexeme.language, lexeme.normalizedForm)).lexemeId
        lexemeDao.insertOccurrences(listOf(occurrence(id, lineId, surface, start = 0)))
        return id
    }

    private fun pattern(query: String) = likePattern(normalizeSearchQuery(query))

    private fun folded(query: String) =
        likePattern(foldKatakanaToHiragana(normalizeSearchQuery(query)))

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
