package com.lyricautopsy.app.pronunciation

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 17 on a real database and real private audio files: a 残る card under
 * the lyric 残って plays のこる once from a collapsed and an expanded card,
 * never toggles it, and a card with no playable file says 暂无发音 instead of
 * starting anything.
 *
 * Only the platform decoder is replaced ([LexemePronunciationPlayer]): the
 * source, the Room queries, the managed paths and the file checks are the
 * production ones, so "recheck at tap time" is exercised end to end.
 *
 * A 生 pair with the same spelling but different readings, a personal
 * attachment, a disabled pack, a repeated headword and a missing translation
 * keep the fixture honest about layout A.
 */
@RunWith(AndroidJUnit4::class)
class SongCardPronunciationDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private var trackId: Long = 0L
    private val lexemeIds = mutableMapOf<String, Long>()
    private val player = RecordingPlayer()
    private val playback = RecordingPlaybackController()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private val wav = PronunciationPackFixtures.wavBytes(durationMs = 200)
    /** Stable across recompositions, exactly like the app's remembered instance. */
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
        rootDir = File(context.filesDir, "ticket17-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket17-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        runBlocking { seedLibrary() }
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    @Test
    fun compactCardShowsHeadwordReadingGlossAndABelabelledSpeaker() {
        setScreen()
        openLexemeMode()
        waitForCard(id("残る"))
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("残る")}"))

        val card = composeRule.onNodeWithTag("lexeme_card_${id("残る")}")
        card.assert(hasText("残る"))
        card.assert(hasText("のこる", substring = true))
        card.assert(hasText("释义：留下；残留", substring = true))
        val speaker = composeRule.onNodeWithTag("lexeme_speaker_${id("残る")}")
        speaker.assertIsDisplayed()
        speaker.assert(
            androidx.compose.ui.test.hasContentDescription("朗读词头「残る」 读音 のこる"),
        )
    }

    @Test
    fun speakerPlaysTheMatchingRecordingOnceFromACollapsedCardWithoutOpeningIt() {
        val opened = mutableListOf<Long>()
        setScreen(onLookup = { opened += it.lexemeId })
        openLexemeMode()
        waitForSpeakerReady("残る")

        composeRule.onNodeWithTag("lexeme_speaker_${id("残る")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }

        assertEquals(listOf("残る_のこる.wav"), player.played.map { it.name })
        // The speaker is its own control: the card neither opened nor expanded.
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(0)
        assertTrue(opened.isEmpty())

        composeRule.onNodeWithTag("lexeme_speaker_${id("残る")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.size == 2 }
        assertEquals(2, player.played.size)
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(0)
    }

    @Test
    fun speakerPlaysOnceFromAnExpandedCardWithoutCollapsingIt() {
        setScreen()
        openLexemeMode()
        waitForCard(id("残る"))
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("残る")}"))
        composeRule.onNodeWithTag("lexeme_card_${id("残る")}").performClick()
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(1)

        waitForSpeakerReady("残る")
        composeRule.onNodeWithTag("lexeme_speaker_${id("残る")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }

        assertEquals(listOf("残る_のこる.wav"), player.played.map { it.name })
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(1)
    }

    @Test
    fun openingAndExpandingTheCardStaySilent() {
        setScreen()
        openLexemeMode()
        waitForCard(id("残る"))
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("残る")}"))
        composeRule.onNodeWithTag("lexeme_card_${id("残る")}").performClick()
        waitForSpeakerReady("残る")

        assertTrue(player.played.isEmpty())
        assertEquals(0, playback.pauses)
        assertEquals(0, playback.previews)
    }

    @Test
    fun cardsFollowFirstAppearanceWithSeparateIdentitiesAndOneCardPerRepeat() {
        setScreen()
        openLexemeMode()
        waitForCard(id("残る"))

        // Insertion order was 生/生/残る/声; the song's own order is 声, 残る then
        // the two distinct 生 identities, which never merge even though the
        // spelling is identical.
        assertEquals(
            listOf(
                "lexeme_card_${id("声")}",
                "lexeme_card_${id("残る")}",
                "lexeme_card_${id("生A")}",
                "lexeme_card_${id("生B")}",
            ),
            renderedCardTags(),
        )
        composeRule.onNodeWithTag("lexeme_browser_summary")
            .assert(hasText("按首次出现", substring = true))
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("残る")}"))
        composeRule.onNodeWithTag("lexeme_card_${id("残る")}")
            .assert(hasText("在这首歌出现 2 次", substring = true))
        // Two 生 identities are two rows with their own written reading.
        composeRule.onNodeWithTag("lexeme_card_${id("生A")}")
            .assert(hasText("せい", substring = true))
        composeRule.onNodeWithTag("lexeme_card_${id("生B")}")
            .assert(hasText("しょう", substring = true))
    }

    @Test
    fun personalAttachmentPlaysBeforeInstalledPacks() {
        setScreen()
        openLexemeMode()
        waitForSpeakerReady("声")

        composeRule.onNodeWithTag("lexeme_speaker_${id("声")}").performClick()
        composeRule.waitUntil(TIMEOUT_MS) { player.played.isNotEmpty() }

        assertEquals(listOf("声_我的录音.wav"), player.played.map { it.name })
    }

    @Test
    fun withoutPlayableAudioTheCardExplainsBothRoutesAndChangesNothing() {
        val lexemesBefore = runBlocking { lexemeDao.lexemes() }
        val occurrencesBefore = runBlocking { lexemeDao.occurrences() }
        val importedRoutes = mutableListOf<String>()
        val libraryRoutes = mutableListOf<String>()
        setScreen(
            onImportPersonal = { owner, _ -> importedRoutes += owner.language },
            onOpenLibrary = { libraryRoutes += it },
        )
        openLexemeMode()
        waitForMissingAudio("生A")

        composeRule.onNodeWithTag("lexeme_speaker_${id("生A")}")
            .assert(hasText("暂无发音"))
            .performClick()

        composeRule.onNodeWithTag("lexeme_missing_pronunciation_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_title")
            .assert(hasText("暂无发音"))
        // No audio, no network and no song change: the learner picks a route.
        assertTrue(player.played.isEmpty())
        assertEquals(0, playback.pauses)
        assertEquals(0, playback.previews)

        composeRule.onNodeWithTag("lexeme_missing_pronunciation_import").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("ja"), importedRoutes)
        // The reader is still on the same cards: the route is the caller's job.
        assertTrue(libraryRoutes.isEmpty())
        assertTrue(player.played.isEmpty())
        assertEquals(lexemesBefore, runBlocking { lexemeDao.lexemes() })
        assertEquals(occurrencesBefore, runBlocking { lexemeDao.occurrences() })

        val permissions = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions
            .orEmpty()
        assertFalse(
            "missing audio must never need the network",
            permissions.any { it == Manifest.permission.INTERNET },
        )
    }

    @Test
    fun theMissingAudioSheetOffersLibraryManagementToo() {
        val managementOwners = mutableListOf<LexemePronunciationOwner>()
        setScreen(
            onOpenManagement = { owner, _ -> managementOwners += owner },
        )
        openLexemeMode()
        waitForMissingAudio("生A")

        composeRule.onNodeWithTag("lexeme_speaker_${id("生A")}").performClick()
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_manage").performClick()
        composeRule.waitForIdle()

        assertEquals(1, managementOwners.size)
        assertTrue(player.played.isEmpty())
    }

    private fun setScreen(
        onImportPersonal: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
        onOpenManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
        onOpenLibrary: (String) -> Unit = {},
        onLookup: ((com.lyricautopsy.app.library.LexemeLookupTarget) -> Unit)? = null,
    ) {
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
                    onLookup = onLookup,
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = playback,
                    lexemeDataSource = lexemeDao,
                    lexemePronunciation = pronunciation,
                    onOpenPersonalPronunciationImport = onImportPersonal,
                    onOpenPronunciationManagement = onOpenManagement,
                    onOpenPronunciationLibrary = onOpenLibrary,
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

    private fun waitForCard(lexemeId: Long) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_card_$lexemeId")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    /** Availability resolves asynchronously; a speaker with no files says so. */
    private fun waitForSpeakerReady(headword: String) {
        val tag = "lexeme_speaker_${id(headword)}"
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(tag) and hasText("朗读"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun waitForMissingAudio(headword: String) {
        val tag = "lexeme_speaker_${id(headword)}"
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(tag) and hasText("暂无发音"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun renderedCardTags(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher("lexeme card") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)
                    ?.startsWith("lexeme_card_") == true
            },
        )
        .fetchSemanticsNodes()
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    private fun id(key: String): Long = requireNotNull(lexemeIds[key]) { "missing $key" }

    private suspend fun seedLibrary() {
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-t17-song",
                title = "残る歌",
                artist = "青葉 航",
                durationMs = 218_000L,
                primaryLanguage = "ja",
                sourceFingerprint = "fingerprint-t17",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                // No translation on the first line: layout A must simply omit it.
                line(order = 1, text = "君の声がまだ心に残っている。"),
                line(order = 2, text = "残る声"),
                line(order = 3, text = "生と生"),
            ),
        )
        val lines = trackDao.observeLyricLines(trackId).first()
        require(lines.size == 3) { "seed: expected 3 lyric lines, got ${lines.size}" }
        fun lineId(order: Int) = lines.single { it.lineOrder == order }.lyricLineId
        // Inserted in an order that is not the song's order on purpose: the card
        // list must follow the lyrics, not the row ids. The two 生 entries are
        // distinct learning identities with the same spelling (T04 peer rules),
        // so they are inserted as a default plus a peer, then linked by hand.
        lexemeIds["生A"] = lexemeDao.insertLexeme(
            lexeme("生A", "生", "せい", "生命", "名词", recognitionDefault = 1),
        )
        lexemeIds["生B"] = lexemeDao.insertLexeme(
            lexeme("生B", "生", "しょう", "接尾词", "接尾", recognitionDefault = null),
        )
        lexemeIds["残る"] = lexemeDao.insertLexeme(
            lexeme("残る", "残る", "のこる", "留下；残留", "动词", recognitionDefault = 1),
        )
        lexemeIds["声"] = lexemeDao.insertLexeme(
            lexeme("声", "声", "こえ", "声音", "名词", recognitionDefault = 1),
        )
        lexemeDao.insertOccurrences(
            listOf(
                occurrence(id("生A"), lineId(3), "生", 0, 1),
                occurrence(id("生B"), lineId(3), "生", 2, 3),
                occurrence(id("残る"), lineId(1), "残って", 8, 11),
                occurrence(id("残る"), lineId(2), "残る", 0, 2),
                occurrence(id("声"), lineId(1), "声", 2, 3),
                occurrence(id("声"), lineId(2), "声", 2, 3),
            ),
        )
        seedPacks()
        seedPersonalAttachment(
            lexemeId = id("声"),
            relativePath = "personal/声_我的录音.wav",
            label = "我的录音",
        )
    }

    private fun seedPacks() {
        val dao = database.pronunciationPackDao()
        runBlocking {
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
                    // Two voices for one reading: the first in source order plays
                    // until Ticket 19 adds the chooser.
                    recording("rec-sho-female", "生", "しょう", "女声", 0, "生_しょう_女声.wav"),
                    recording("rec-sho-male", "生", "しょう", "男声", 1, "生_しょう_男声.wav"),
                ),
            )
            // A disabled pack keeps its rows and its file, but is never a candidate.
            dao.insertPack(
                PronunciationPackEntity(
                    packUuid = DISABLED_PACK_UUID,
                    language = "ja",
                    packageId = "ja-old",
                    version = "0.9.0",
                    displayName = "日语旧发音",
                    enabled = false,
                    priority = 1,
                    generation = "gen-old",
                ),
            )
            dao.insertRecordings(
                listOf(
                    recording(
                        uuid = "rec-disabled",
                        form = "残る",
                        readingKey = "のこる",
                        label = "旧标准音",
                        sourceOrder = 0,
                        fileName = "残る_旧标准音.wav",
                        packUuid = DISABLED_PACK_UUID,
                        generation = "gen-old",
                    ),
                ),
            )
        }
    }

    private fun recording(
        uuid: String,
        form: String,
        readingKey: String,
        label: String,
        sourceOrder: Int,
        fileName: String,
        packUuid: String = PACK_UUID,
        generation: String = GENERATION,
    ): PronunciationRecordingEntity {
        val relativePath = "packs/ja/$generation/$fileName"
        writeAudio(relativePath)
        return PronunciationRecordingEntity(
            recordingUuid = uuid,
            packUuid = packUuid,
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

    /** Ticket 21 owns the writer; the read path is what this ticket verifies. */
    private fun seedPersonalAttachment(lexemeId: Long, relativePath: String, label: String) {
        writeAudio(relativePath)
        val db = database.openHelper.writableDatabase
        db.execSQL(
            "INSERT INTO pronunciation_recordings (recordingUuid, packUuid, sourceId, " +
                "normalizedForm, readingKey, label, sourceOrder, contentSha256, byteSize, " +
                "durationMs, relativePath) VALUES ('personal-声', NULL, NULL, '声', 'こえ', ?, " +
                "0, 'sha-personal', 100, 200, ?)",
            arrayOf(label, relativePath),
        )
        db.execSQL(
            "INSERT INTO pronunciation_targets (lexemeId, dictionarySource, language, " +
                "normalizedForm, displayForm, flagged, readingNote) " +
                "VALUES (?, NULL, 'ja', '声', '声', 0, NULL)",
            arrayOf(lexemeId),
        )
        val targetId = db.query(
            "SELECT id FROM pronunciation_targets WHERE lexemeId = ?",
            arrayOf(lexemeId),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }
        db.execSQL(
            "INSERT INTO pronunciation_links (targetId, recordingUuid, kind, customLabel, " +
                "sortOrder, preferred) VALUES (?, 'personal-声', 'PERSONAL', NULL, 0, NULL)",
            arrayOf(targetId),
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
        meaning: String,
        partOfSpeech: String,
        recognitionDefault: Int?,
    ) = LexemeEntity(
        externalUuid = "uuid-t17-$key",
        language = "ja",
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = partOfSpeech,
        ipa = null,
        reading = reading,
        baseMeaning = meaning,
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = 1_700_000_000_000L,
        recognitionDefault = recognitionDefault,
    )

    /**
     * Ticket 18: the decoder seam. This double is ready immediately, exactly
     * like a tiny managed file on a warm decoder; the prepared file is what
     * [start] actually sounds, so a tap that never reaches playback is visible.
     */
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
        var pauses = 0
        var previews = 0

        override fun playTrack(trackId: Long, uri: String) = Unit

        override fun pauseMain() {
            pauses += 1
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previews += 1
        }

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

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val PACK_UUID = "pack-t17-ja"
        const val DISABLED_PACK_UUID = "pack-t17-old"
        const val GENERATION = "gen-t17"

        fun healthySource() = MediaSourceEntity(
            mediaSourceId = 1L,
            trackId = 7L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://media/t17-song",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
    }
}
