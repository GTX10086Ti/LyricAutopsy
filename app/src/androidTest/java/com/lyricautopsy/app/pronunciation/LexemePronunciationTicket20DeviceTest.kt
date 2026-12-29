package com.lyricautopsy.app.pronunciation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.library.dictionaryPronunciationTagSuffix
import com.lyricautopsy.app.library.lexemePronunciationOwner
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.review.ReviewDetailScreen
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.ReviewRecallScreen
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 20: pronunciation on search, detail and revealed answers. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket20DeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var pronunciation: DefaultLexemePronunciation
    private lateinit var preferences: RoomLexemePronunciationPreferences
    private val gatePlayer = GatePlayer()
    private val token = UUID.randomUUID().toString()
    private val wav = PronunciationPackFixtures.wavBytes(durationMs = 200)
    private var lexemeId = 0L

    @Before
    fun setUp() {
        val root = File(context.cacheDir, "t20-pron-$token")
        root.mkdirs()
        environment = AndroidPronunciationPackEnvironment(context, root)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(database.pronunciationPackDao(), environment),
            player = gatePlayer,
        )
        preferences = RoomLexemePronunciationPreferences(
            database,
            database.pronunciationPackDao(),
            database.lexemeDao(),
        )
        runBlocking { seedPronunciationPack() }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun searchSpeakerTapDoesNotNavigate() = runBlocking {
        seedDictionaryWord("habit", "/ˈhæbɪt/", "习惯")
        lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t20-$token",
                language = "en",
                normalizedForm = "habit",
                displayForm = "habit",
                partOfSpeech = "noun",
                ipa = "/ˈhæbɪt/",
                reading = null,
                baseMeaning = "习惯",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        var opened = 0
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(database.searchDao()),
                    onOpenResult = { opened++ },
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                )
            }
        }
        composeRule.onNodeWithTag("search_query").performTextInput("habit")
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").performClick()
        assertEquals(0, opened)
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_close").performClick()
        composeRule.onNodeWithTag("search_open_lexeme_$lexemeId").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun learnedDetailShowsSpeakerAndChooser() {
        runBlocking {
            lexemeId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-t20-detail-$token",
                    language = "ja",
                    normalizedForm = "生",
                    displayForm = "生",
                    partOfSpeech = "名词",
                    ipa = null,
                    reading = "せい",
                    baseMeaning = "生的",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1L,
                    recognitionDefault = 1,
                ),
            )
        }
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = lexemeId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                    close = {},
                )
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").assertIsDisplayed()
    }

    @Test
    fun revealedReviewAnswerShowsSpeakerWithoutContexts() {
        runBlocking {
            lexemeId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-t20-review-$token",
                    language = "ja",
                    normalizedForm = "生",
                    displayForm = "生",
                    partOfSpeech = "名词",
                    ipa = null,
                    reading = "なま",
                    baseMeaning = "生的",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1L,
                    recognitionDefault = 1,
                ),
            )
        }
        val entries = listOf(
            ReviewLexemeEntry(
                lexemeId = lexemeId,
                languageTag = "ja",
                normalizedForm = "生",
            ),
        )
        val record = runBlocking { database.lexemeDao().lexemeById(lexemeId) }
        val queue = ReviewQueueState(
            languageTag = "ja",
            mode = ReviewQueueMode.SINGLE,
            orderedLexemeIds = listOf(lexemeId),
        )
        composeRule.setContent {
            MaterialTheme {
                ReviewDetailScreen(
                    queue = queue,
                    entries = entries,
                    rating = ReviewRating.KNOW,
                    lexemeId = lexemeId,
                    onExit = {},
                    onRerate = {},
                    onNext = {},
                    contextsFlow = flowOf(emptyList()),
                    lexemeRecordFlow = flowOf(record),
                    importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                )
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("review_detail_answer").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_contexts_empty").assertIsDisplayed()
    }

    @Test
    fun recallBeforeRevealLeaksNoSpeakerChooserOrAnswerSemantics() {
        val entries = listOf(
            ReviewLexemeEntry(
                lexemeId = 42L,
                languageTag = "ja",
                normalizedForm = "生",
                recallCue = "生的还是生的",
            ),
        )
        val queue = ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "ja")
        composeRule.setContent {
            MaterialTheme {
                ReviewRecallScreen(queue = queue, entries = entries, onExit = {}, onSelectRating = { _, _ -> })
            }
        }
        composeRule.onNodeWithTag("review_recall_lexeme").assertIsDisplayed()
        val forbidden = listOf(
            "朗读", "暂无发音", "选择发音", "释义", "读音", "试听", "管理发音", "揭晓",
        )
        forbidden.forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .let { assertTrue("$token leaked on recall", it.isEmpty()) }
        }
        composeRule.onAllNodes(hasTestTag("lexeme_speaker_42"), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .let { assertTrue("speaker control leaked before reveal", it.isEmpty()) }
        val readable = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { readable += it.text }
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { readable += it }
            node.children.forEach(::collect)
        }
        collect(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertFalse(readable.any { it.contains("朗读词头") })
        assertFalse(readable.any { it.contains("释义：") })
    }

    @Test
    fun dictionaryOnlySearchSpeakerPlaysPackAudioWithoutEnrolling() {
        runBlocking {
            seedDictionaryEntry("ja", "生", "生", "なま", "生的")
            val owner = lexemePronunciationOwner(0L, "ja", "生", "なま")
            assertTrue(pronunciation.candidates(owner).isNotEmpty())
            val lexemeCountBefore = database.lexemeDao().lexemes().size
            val reviewBefore = database.reviewStateDao().states().size
            val played = pronunciation.play(owner)
            assertTrue(played is PronunciationPlayResult.Played)
            assertEquals(lexemeCountBefore, database.lexemeDao().lexemes().size)
            assertEquals(reviewBefore, database.reviewStateDao().states().size)
            assertTrue(gatePlayer.lastPrepared?.name?.contains("生_なま") == true)
            gatePlayer.resetCounts()
        }
        val suffix = dictionaryPronunciationTagSuffix("ja", "生")
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(database.searchDao()),
                    onOpenResult = {},
                    lexemePronunciation = pronunciation,
                )
            }
        }
        composeRule.onNodeWithTag("search_query").performTextInput("生")
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$suffix").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_speaker_$suffix").performClick()
        composeRule.waitUntil(15_000) {
            gatePlayer.startCount > 0 ||
                pronunciation.state.value is LexemePronunciationState.Speaking
        }
    }

    @Test
    fun dictionaryOnlyDetailShowsManagePronunciationAndSpeaker() {
        runBlocking { seedDictionaryEntry("ja", "生", "生", "なま", "生的") }
        val suffix = dictionaryPronunciationTagSuffix("ja", "生")
        var openedOwner: LexemePronunciationOwner? = null
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    language = "ja",
                    normalizedForm = "生",
                    displayForm = "生",
                    dao = database.lexemeDao(),
                    onBack = {},
                    lexemePronunciation = pronunciation,
                    onOpenPronunciationManagement = { owner, _ -> openedOwner = owner },
                )
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$suffix").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation").performClick()
        assertEquals(
            lexemePronunciationOwner(
                lexemeId = 0L,
                language = "ja",
                normalizedForm = "生",
                reading = "なま",
            ),
            openedOwner,
        )
    }

    @Test
    fun advancingToAnotherCardWhilePreparingCancelsTheEarlierRequest() {
        val idNama = runBlocking {
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t20-nama-$token",
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        }
        val idSei = runBlocking {
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t20-sei-$token",
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "せい",
                baseMeaning = "生命",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 2L,
                recognitionDefault = null,
            ),
        )
        }
        val entries = listOf(
            ReviewLexemeEntry(idNama, "ja", "生"),
            ReviewLexemeEntry(idSei, "ja", "生"),
        )
        val queue = ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "ja")
        gatePlayer.holdReady = true
        val currentLexemeId = mutableLongStateOf(idNama)
        composeRule.setContent {
            MaterialTheme {
                val boundLexemeId = currentLexemeId.longValue
                var record by remember(boundLexemeId) { mutableStateOf<LexemeEntity?>(null) }
                LaunchedEffect(boundLexemeId) {
                    record = database.lexemeDao().lexemeById(boundLexemeId)
                }
                val lexemeRecord = record
                if (lexemeRecord != null) {
                    ReviewDetailScreen(
                        queue = queue,
                        entries = entries,
                        rating = ReviewRating.KNOW,
                        lexemeId = boundLexemeId,
                        onExit = {},
                        onRerate = {},
                        onNext = {},
                        contextsFlow = flowOf(emptyList()),
                        lexemeRecordFlow = flowOf(lexemeRecord),
                        importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                        lexemePronunciation = pronunciation,
                        lexemePronunciationPreferences = preferences,
                    )
                }
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("review_detail_answer").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$idNama").performClick()
        composeRule.waitUntil(15_000) {
            pronunciation.state.value is LexemePronunciationState.Preparing
        }
        currentLexemeId.longValue = idSei
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("lexeme_speaker_$idSei").fetchSemanticsNodes().isNotEmpty()
        }
        gatePlayer.releaseReady()
        composeRule.waitForIdle()
        Thread.sleep(200L)
        assertEquals(0, gatePlayer.startCount)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
    }

    @Test
    fun previewAnotherVoiceInChooserDoesNotWritePreferred() {
        runBlocking {
        lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t20-preview-$token",
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "せい",
                baseMeaning = "生的",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        preferences.setPreferred(
            lexemePronunciationOwner(lexemeId, "ja", "生", "せい"),
            "rec-sei-f",
        )
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = lexemeId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                    close = {},
                )
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$lexemeId").fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_preview_rec-sei-m").performClick()
        composeRule.waitUntil(15_000) { gatePlayer.startCount == 1 }
        val targetId = database.pronunciationPackDao().targetIdForLexeme(lexemeId)
        val starredLink = targetId?.let { database.pronunciationPackDao().linkForTarget(it, "rec-sei-f") }
        assertNotNull(starredLink)
        assertEquals(1, starredLink?.preferred)
        assertNull(targetId?.let { database.pronunciationPackDao().linkForTarget(it, "rec-sei-m") })
        }
    }

    @Test
    fun listeningOnDetailLeavesReviewStudyAndScheduleUntouched() {
        runBlocking {
        lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t20-study-$token",
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "名词",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        val dueAt = 9_000_000L
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = ReviewRating.FUZZY.storageKey,
                lastReviewedAt = 8_000_000L,
                dueAt = dueAt,
                reviewCount = 3,
                updatedAt = 8_000_000L,
            ),
        )
        database.studyScopeDao().upsertPreference(lexemeId, StudyPreference.FORCE.storageKey)
        val stateBefore = database.reviewStateDao().stateFor(lexemeId)
        val preferenceBefore = database.lexemeDeletionDao().studyPreference(lexemeId)
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = lexemeId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                    close = {},
                )
            }
        }
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("lexeme_speaker_$lexemeId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").performClick()
        composeRule.waitUntil(15_000) { gatePlayer.startCount > 0 }
        assertEquals(stateBefore, database.reviewStateDao().stateFor(lexemeId))
        assertEquals(preferenceBefore, database.lexemeDeletionDao().studyPreference(lexemeId))
        assertEquals(dueAt, database.reviewStateDao().stateFor(lexemeId)?.dueAt)
        }
    }

    @Test
    fun searchAndDetailPlayTheSamePreferredRecording() {
        runBlocking {
            lexemeId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-t20-pref-$token",
                    language = "ja",
                    normalizedForm = "生",
                    displayForm = "生",
                    partOfSpeech = "名词",
                    ipa = null,
                    reading = "せい",
                    baseMeaning = "生的",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1L,
                    recognitionDefault = 1,
                ),
            )
            val owner = lexemePronunciationOwner(lexemeId, "ja", "生", "せい")
            preferences.setPreferred(owner, "rec-sei-m")
            pronunciation.play(owner)
            val preferredFile = gatePlayer.lastPrepared?.name
            gatePlayer.resetCounts()
            pronunciation.play(owner)
            assertEquals(preferredFile, gatePlayer.lastPrepared?.name)
            assertNotNull(preferredFile)
            assertTrue(preferredFile!!.contains("生_せい_m"))
        }
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(database.searchDao()),
                    onOpenResult = {},
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                )
            }
        }
        composeRule.onNodeWithTag("search_query").performTextInput("生")
        composeRule.waitUntil(15_000) {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").assertIsDisplayed()
    }

    private suspend fun seedPronunciationPack() {
        val generation = "t20-$token"
        val dao = database.pronunciationPackDao()
        dao.insertPack(
            PronunciationPackEntity(
                packUuid = "pack-t20-$token",
                language = "ja",
                packageId = "ja-core",
                version = "1.0.0",
                displayName = "日语基础发音",
                enabled = true,
                priority = 0,
                generation = generation,
            ),
        )
        dao.insertPack(
            PronunciationPackEntity(
                packUuid = "pack-t20-en-$token",
                language = "en",
                packageId = "en-core",
                version = "1.0.0",
                displayName = "English core",
                enabled = true,
                priority = 0,
                generation = generation,
            ),
        )
        suspend fun rec(uuid: String, lang: String, form: String, reading: String?, file: String, pack: String) {
            val relativePath = "packs/$lang/$generation/$file"
            writeAudio(relativePath)
            dao.insertRecordings(
                listOf(
                    PronunciationRecordingEntity(
                        recordingUuid = uuid,
                        packUuid = pack,
                        sourceId = uuid,
                        normalizedForm = form,
                        readingKey = reading,
                        label = "label",
                        sourceOrder = 0,
                        contentSha256 = "sha-$uuid",
                        byteSize = wav.size.toLong(),
                        durationMs = 200L,
                        relativePath = relativePath,
                    ),
                ),
            )
        }
        rec("rec-nama", "ja", "生", "なま", "生_なま.wav", "pack-t20-$token")
        rec("rec-sei-f", "ja", "生", "せい", "生_せい_f.wav", "pack-t20-$token")
        rec("rec-sei-m", "ja", "生", "せい", "生_せい_m.wav", "pack-t20-$token")
        rec("rec-habit", "en", "habit", null, "habit.wav", "pack-t20-en-$token")
    }

    private suspend fun seedDictionaryWord(form: String, ipa: String, meaning: String) {
        seedDictionaryEntry("en", form, form, null, meaning, ipa = ipa)
    }

    private suspend fun seedDictionaryEntry(
        language: String,
        normalizedForm: String,
        displayForm: String,
        reading: String?,
        meaning: String,
        ipa: String? = null,
    ) {
        val dictDao = database.vocabularyDictionaryDao()
        dictDao.insertEntry(
            VocabularyEntryEntity(
                language = language,
                normalizedForm = normalizedForm,
                displayForm = displayForm,
                searchKey = vocabularySearchKey(language, normalizedForm),
            ),
        )
        dictDao.insertSenses(
            listOf(
                VocabularySenseEntity(
                    language = language,
                    normalizedForm = normalizedForm,
                    senseOrder = 0,
                    partOfSpeech = "noun",
                    meaning = meaning,
                    ipa = ipa,
                    reading = reading,
                ),
            ),
        )
    }

    private fun writeAudio(relativePath: String) {
        val file = File(environment.pronunciationRoot(), relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(wav)
    }

    private class GatePlayer : LexemePronunciationPlayer {
        var holdReady = false
        var startCount = 0
        var lastPrepared: File? = null
        private var pendingListener: LexemePronunciationPlayerListener? = null

        fun releaseReady() {
            pendingListener?.onReady()
            pendingListener = null
        }

        fun resetCounts() {
            startCount = 0
            lastPrepared = null
        }

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            lastPrepared = file
            if (holdReady) {
                pendingListener = listener
            } else {
                listener.onReady()
            }
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            startCount += 1
            return true
        }

        override fun stop() {
            pendingListener = null
        }
    }
}