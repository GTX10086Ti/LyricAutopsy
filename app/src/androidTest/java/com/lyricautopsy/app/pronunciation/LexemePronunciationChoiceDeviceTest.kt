package com.lyricautopsy.app.pronunciation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 19 on real Room, files and the song-card reader: chooser visibility,
 * bottom-sheet preview without starring, explicit star persistence and
 * same-headword isolation.
 */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationChoiceDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private var persistentDatabaseName: String? = null
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
  private lateinit var preferences: RoomLexemePronunciationPreferences
    private var trackId: Long = 0L
    private val lexemeIds = mutableMapOf<String, Long>()
    private val player = RecordingPlayer()
    private val playback = RecordingPlaybackController()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private val wav = PronunciationPackFixtures.wavBytes(durationMs = 200)
    private val pronunciation by lazy {
        DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(
                database.pronunciationPackDao(),
                environment,
            ),
            player = player,
        )
    }

    @Before
    fun seed() {
        val token = System.nanoTime().toString()
        rootDir = File(context.filesDir, "ticket19-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket19-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        preferences = RoomLexemePronunciationPreferences(
            database = database,
            pronunciationDao = database.pronunciationPackDao(),
            lexemeDao = lexemeDao,
        )
        runBlocking { seedLibrary() }
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        persistentDatabaseName?.let { name ->
            context.deleteDatabase(name)
            persistentDatabaseName = null
        }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    @Test
    fun chooserAppearsOnlyWhenTwoOrMoreRecordingsExist() {
        setScreen()
        openLexemeMode()
        waitForSpeaker("残る")
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_${id("残る")}")
                .fetchSemanticsNodes()
                .size,
        )

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").assertIsDisplayed()

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生A")}"))
        waitForSpeaker("生A")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生A")}").assertIsDisplayed()
    }

    @Test
    fun openingChooserDoesNotAutoplayAndPreviewDoesNotChangeStar() = runBlocking {
        setScreen()
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")
        assertTrue(player.played.isEmpty())

        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_sheet").assertIsDisplayed()
        assertTrue(player.played.isEmpty())

        val maleUuid = "rec-sho-male"
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_preview_$maleUuid").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_男声.wav"), player.played.map { it.name })

        val starred = database.pronunciationPackDao().candidateRowsForLexeme(
            "ja",
            "生",
            id("生B"),
        ).any { it.recordingUuid == maleUuid && it.preferred }
        assertFalse("preview must not star", starred)
    }

    @Test
    fun starSpeakerAndUnstarRestoreNormalOrder() = runBlocking {
        setScreen()
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")

        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").performClick()
        val maleUuid = "rec-sho-male"
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_$maleUuid").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_close").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_speaker_${id("生B")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_男声.wav"), player.played.map { it.name })

        player.played.clear()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_$maleUuid").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_speaker_${id("生B")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_女声.wav"), player.played.map { it.name })
    }

    @Test
    fun starringDoesNotChangeWrittenReadingOrLeakAcrossSameHeadwordPeers() = runBlocking {
        setScreen()
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")

        val readingBefore = lexemeDao.lexemeById(id("生B"))?.reading
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_rec-sho-male").performClick()
        composeRule.waitForIdle()
        assertEquals(readingBefore, lexemeDao.lexemeById(id("生B"))?.reading)

        val peerPreferred = database.pronunciationPackDao().candidateRowsForLexeme(
            "ja",
            "生",
            id("生A"),
        ).any { it.preferred }
        assertFalse("peer must not inherit the star", peerPreferred)

        player.played.clear()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生A")}"))
        waitForSpeaker("生A")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生A")}").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_star_rec-sei-male").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_speaker_${id("生A")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_せい_男声.wav"), player.played.takeLast(1).map { it.name })

        player.played.clear()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        composeRule.onNodeWithTag("lexeme_speaker_${id("生B")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_男声.wav"), player.played.map { it.name })
    }

    @Test
    fun starPersistsAcrossDatabaseReopenAndPlayback() = runBlocking {
        val dbName = "ticket19-star-persist-${System.nanoTime()}"
        persistentDatabaseName = dbName
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        preferences = RoomLexemePronunciationPreferences(
            database = database,
            pronunciationDao = database.pronunciationPackDao(),
            lexemeDao = lexemeDao,
        )
        seedLibrary()

        var result = preferences.setPreferred(owner("生B"), "rec-sho-male")
        assertTrue(result is PreferenceMutationResult.Updated)
        database.close()

        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        preferences = RoomLexemePronunciationPreferences(
            database = database,
            pronunciationDao = database.pronunciationPackDao(),
            lexemeDao = lexemeDao,
        )
        val targetId = requireNotNull(database.pronunciationPackDao().targetIdForLexeme(id("生B")))
        val link = requireNotNull(
            database.pronunciationPackDao().linkForTarget(targetId, "rec-sho-male"),
        )
        assertEquals(1, link.preferred)
        assertEquals(RoomLexemePronunciationPreferences.KIND_AUTO_STAR, link.kind)
        assertEquals(0, database.pronunciationPackDao().countOrphanAutoStars(targetId))

        setScreen()
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")
        composeRule.onNodeWithTag("lexeme_speaker_${id("生B")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_男声.wav"), player.played.map { it.name })

        result = preferences.clearPreferred(owner("生B"), "rec-sho-male")
        assertTrue(result is PreferenceMutationResult.Updated)
        player.played.clear()
        composeRule.onNodeWithTag("lexeme_speaker_${id("生B")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }
        assertEquals(listOf("生_しょう_女声.wav"), player.played.map { it.name })
    }

    @Test
    fun switchingStarsRemovesPriorAutoStarWithoutOrphans() = runBlocking {
        preferences.setPreferred(owner("生B"), "rec-sho-male")
        val targetId = requireNotNull(database.pronunciationPackDao().targetIdForLexeme(id("生B")))
        preferences.setPreferred(owner("生B"), "rec-sho-female")
        val dao = database.pronunciationPackDao()
        assertNull(dao.linkForTarget(targetId, "rec-sho-male"))
        val female = requireNotNull(dao.linkForTarget(targetId, "rec-sho-female"))
        assertEquals(RoomLexemePronunciationPreferences.KIND_AUTO_STAR, female.kind)
        assertEquals(1, female.preferred)
        assertEquals(0, dao.countOrphanAutoStars(targetId))
    }

    @Test
    fun starringDoesNotAddReviewState() = runBlocking {
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = id("生B"),
                lastRating = "FUZZY",
                dueAt = 1_700_000_000_000L,
                lastReviewedAt = 1_699_999_000_000L,
                reviewCount = 3,
                updatedAt = 1_699_999_000_000L,
            ),
        )
        assertEquals(1, database.reviewStateDao().count())
        preferences.setPreferred(owner("生B"), "rec-sho-male")
        assertEquals(1, database.reviewStateDao().count())
        assertEquals(3, requireNotNull(database.reviewStateDao().stateFor(id("生B"))).reviewCount)
    }

    @Test
    fun detailManagePronunciationIsReachable() {
        var openedOwner: LexemePronunciationOwner? = null
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = id("生B"),
                    dao = lexemeDao,
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    lexemePronunciation = pronunciation,
                    onOpenPronunciationManagement = { owner, _ -> openedOwner = owner },
                    close = {},
                )
            }
        }
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation").performClick()
        assertEquals(owner("生B"), openedOwner)
    }

    private fun owner(key: String) = LexemePronunciationOwner(
        lexemeId = id(key),
        language = "ja",
        normalizedForm = "生",
        reading = if (key == "生B") "しょう" else "せい",
    )

    private fun setScreen() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "残る歌",
                        artist = "青葉 航",
                        primaryLanguage = "ja",
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = playback,
                    lexemeDataSource = lexemeDao,
                    lexemePronunciation = pronunciation,
                    lexemePronunciationPreferences = preferences,
                )
            }
        }
    }

    private fun openLexemeMode() {
        composeRule.onNodeWithTag("lyric_study_body").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_browser").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForSpeaker(headword: String) {
        val tag = "lexeme_speaker_${id(headword)}"
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForMissing(headword: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(
                hasTestTag("lexeme_speaker_${id(headword)}"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun id(key: String): Long = requireNotNull(lexemeIds[key])

    private suspend fun seedLibrary() {
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-t19-song",
                title = "残る歌",
                artist = "青葉 航",
                durationMs = 218_000L,
                primaryLanguage = "ja",
                sourceFingerprint = "fingerprint-t19",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                line(1, "君の声がまだ心に残っている。"),
                line(2, "残る声"),
                line(3, "生と生"),
            ),
        )
        val lines = trackDao.observeLyricLines(trackId).first()
        fun lineId(order: Int) = lines.single { it.lineOrder == order }.lyricLineId
        lexemeIds["生A"] = lexemeDao.insertLexeme(
            lexeme("生A", "生", "せい", recognitionDefault = 1),
        )
        lexemeIds["生B"] = lexemeDao.insertLexeme(
            lexeme("生B", "生", "しょう", recognitionDefault = null),
        )
        lexemeIds["残る"] = lexemeDao.insertLexeme(
            lexeme("残る", "残る", "のこる", recognitionDefault = 1),
        )
        lexemeDao.insertOccurrences(
            listOf(
                occurrence(id("生A"), lineId(3), "生", 0, 1),
                occurrence(id("生B"), lineId(3), "生", 2, 3),
                occurrence(id("残る"), lineId(1), "残って", 8, 11),
            ),
        )
        seedPacks()
    }

    private suspend fun seedPacks() {
        val dao = database.pronunciationPackDao()
        dao.insertPack(
            PronunciationPackEntity(
                packUuid = PACK_UUID,
                language = "ja",
                packageId = "ja-core",
                version = "1.0.0",
                displayName = "日语基础发音",
                enabled = true,
                priority = 0,
                generation = GENERATION,
            ),
        )
        dao.insertRecordings(
            listOf(
                recording("rec-nokoru", "残る", "のこる", "标准音", 0, "残る_のこる.wav"),
                recording("rec-sei-female", "生", "せい", "女声", 0, "生_せい_女声.wav"),
                recording("rec-sei-male", "生", "せい", "男声", 1, "生_せい_男声.wav"),
                recording("rec-sho-female", "生", "しょう", "女声", 0, "生_しょう_女声.wav"),
                recording("rec-sho-male", "生", "しょう", "男声", 1, "生_しょう_男声.wav"),
            ),
        )
    }

    private fun recording(
        uuid: String,
        form: String,
        readingKey: String,
        label: String,
        sourceOrder: Int,
        fileName: String,
    ): PronunciationRecordingEntity {
        val relativePath = "packs/ja/$GENERATION/$fileName"
        writeAudio(relativePath)
        return PronunciationRecordingEntity(
            recordingUuid = uuid,
            packUuid = PACK_UUID,
            sourceId = uuid,
            normalizedForm = form,
            readingKey = readingKey,
            label = label,
            sourceOrder = sourceOrder,
            contentSha256 = "sha-$uuid",
            byteSize = wav.size.toLong(),
            durationMs = 200L,
            relativePath = relativePath,
        )
    }

    private fun writeAudio(relativePath: String) {
        val file = File(rootDir, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(wav)
    }

    private fun line(order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 6_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 6_000L,
        endTimeMs = order * 6_000L + 5_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun occurrence(
        lexemeId: Long,
        lineId: Long,
        surface: String,
        start: Int,
        end: Int,
    ) = OccurrenceEntity(
        lexemeId = lexemeId,
        lyricLineId = lineId,
        language = "ja",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        contextualMeaning = null,
        provenance = null,
        createdAt = 1_700_000_000_000L,
    )

    private fun lexeme(
        key: String,
        form: String,
        reading: String,
        recognitionDefault: Int?,
    ) = LexemeEntity(
        externalUuid = "uuid-t19-$key",
        language = "ja",
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = "名词",
        ipa = null,
        reading = reading,
        baseMeaning = "meaning $key",
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = 1_700_000_000_000L,
        recognitionDefault = recognitionDefault,
    )

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var listener: LexemePronunciationPlayerListener? = null
        private var preparedFile: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            this.listener = listener
            preparedFile = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += preparedFile ?: return false
            return true
        }

        override fun stop() {
            listener = null
            preparedFile = null
        }
    }

    private class RecordingPlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val PACK_UUID = "pack-t19-ja"
        const val GENERATION = "gen-t19"

        fun healthySource() = MediaSourceEntity(
            mediaSourceId = 1L,
            trackId = 7L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://media/t19-song",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
    }
}