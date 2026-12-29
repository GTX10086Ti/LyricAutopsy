package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.library.LocalPronunciationAvailabilityEpoch
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 21: management screen exposes share and empty states for visual checks. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationManagementScreenDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var root: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PersonalPronunciationRepository
    private lateinit var pronunciation: DefaultLexemePronunciation
    private var lexemeId = 0L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        root = File(context.cacheDir, "ticket21-ui-${UUID.randomUUID()}").apply { mkdirs() }
        externalDir = File(context.cacheDir, "ticket21-ui-ext-${UUID.randomUUID()}").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(database.pronunciationPackDao(), environment),
            player = StubLexemePronunciationPlayer,
        )
        runBlocking {
            lexemeId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = UUID.randomUUID().toString(),
                    language = "ja",
                    normalizedForm = "声",
                    displayForm = "声",
                    partOfSpeech = "noun",
                    ipa = null,
                    reading = "こえ",
                    baseMeaning = "voice",
                    meaningSource = "DICTIONARY",
                    createdAt = 1L,
                ),
            )
        }
    }

    @After
    fun tearDown() {
        database.close()
        root.deleteRecursively()
        externalDir.deleteRecursively()
    }

    @Test
    fun detailSpeakerRefreshesWhenPersonalAttachmentsChange() = runBlocking {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        var managementOwner by mutableStateOf<LexemePronunciationOwner?>(null)
        var availabilityEpoch by mutableIntStateOf(0)
        val owner = LexemePronunciationOwner(lexemeId, "ja", "声", "こえ")
        composeRule.setContent {
            CompositionLocalProvider(LocalPronunciationAvailabilityEpoch provides availabilityEpoch) {
                MaterialTheme {
                    LexemeLookup(
                        id = lexemeId,
                        dao = database.lexemeDao(),
                        lyrics = null,
                        media = null,
                        playback = null,
                        userContentRepository = null,
                        lexemePronunciation = pronunciation,
                        onOpenPronunciationManagement = { o, _ -> managementOwner = o },
                        close = {},
                    )
                    managementOwner?.let { openOwner ->
                        Dialog(
                            onDismissRequest = {
                                managementOwner = null
                                availabilityEpoch += 1
                            },
                            properties = DialogProperties(usePlatformDefaultWidth = false),
                        ) {
                            Surface(modifier = Modifier.fillMaxSize()) {
                                LexemePronunciationManagementScreen(
                                    owner = openOwner,
                                    displayForm = "声",
                                    effectiveReading = openOwner.reading,
                                    repository = repository,
                                    pronunciation = pronunciation,
                                    preferences = null,
                                    resolveDisplayName = { Uri.parse(it).lastPathSegment ?: "x" },
                                    onOpenPronunciationLibrary = {},
                                    onBack = {
                                        managementOwner = null
                                        availabilityEpoch += 1
                                    },
                                    onPersonalAttachmentsChanged = { availabilityEpoch += 1 },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("lexeme_speaker_$lexemeId") and hasText("暂无发音"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_manage_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }
        fun fileUri(name: String): String {
            val file = File(externalDir, name)
            file.writeBytes(mp3)
            return Uri.fromFile(file).toString()
        }
        repository.importFromUris(owner, "声", listOf(fileUri("a.mp3"), fileUri("b.mp3"))) {
            Uri.parse(it).lastPathSegment ?: "x"
        }
        composeRule.runOnIdle { availabilityEpoch += 1 }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("lexeme_speaker_$lexemeId") and hasText("朗读"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$lexemeId").assertIsDisplayed()
        repository.loadManagementState(owner, "声", "こえ").attachments.forEach { row ->
            repository.unlink(owner, row.recordingUuid)
        }
        composeRule.runOnIdle { availabilityEpoch += 1 }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasTestTag("lexeme_speaker_$lexemeId") and hasText("暂无发音"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$lexemeId")
                .fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_back").performClick()
        composeRule.runOnIdle { availabilityEpoch += 1 }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("lexeme_speaker_$lexemeId") and hasText("暂无发音"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$lexemeId")
                .fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun detailManagePronunciationOpensManagementScreen() {
        var managementOwner by mutableStateOf<LexemePronunciationOwner?>(null)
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
                    onOpenPronunciationManagement = { owner, _ -> managementOwner = owner },
                    close = {},
                )
                val owner = managementOwner
                if (owner != null) {
                    Dialog(
                        onDismissRequest = { managementOwner = null },
                        properties = DialogProperties(usePlatformDefaultWidth = false),
                    ) {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            LexemePronunciationManagementScreen(
                                owner = owner,
                                displayForm = "声",
                                effectiveReading = owner.reading,
                                repository = repository,
                                pronunciation = null,
                                preferences = null,
                                resolveDisplayName = { UriName(it) },
                                onOpenPronunciationLibrary = {},
                                onBack = { managementOwner = null },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_manage_screen")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_screen").assertIsDisplayed()
    }

    @Test
    fun managementDialogRendersAboveLexemeLookup() {
        composeRule.setContent {
            MaterialTheme {
                val owner = LexemePronunciationOwner(
                    lexemeId = lexemeId,
                    language = "ja",
                    normalizedForm = "声",
                    reading = "こえ",
                )
                LexemeLookup(
                    id = lexemeId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = null,
                    close = {},
                )
                Dialog(
                    onDismissRequest = {},
                    properties = DialogProperties(usePlatformDefaultWidth = false),
                ) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        LexemePronunciationManagementScreen(
                            owner = owner,
                            displayForm = "声",
                            effectiveReading = "こえ",
                            repository = repository,
                            pronunciation = null,
                            preferences = null,
                            resolveDisplayName = { UriName(it) },
                            onOpenPronunciationLibrary = {},
                            onBack = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_title").assertIsDisplayed()
    }

    @Test
    fun emptyManagementScreenShowsShareAction() {
        val owner = LexemePronunciationOwner(
            lexemeId = lexemeId,
            language = "ja",
            normalizedForm = "声",
            reading = "こえ",
        )
        composeRule.setContent {
            MaterialTheme {
                LexemePronunciationManagementScreen(
                    owner = owner,
                    displayForm = "声",
                    effectiveReading = "こえ",
                    repository = repository,
                    pronunciation = null,
                    preferences = null,
                    resolveDisplayName = { UriName(it) },
                    onOpenPronunciationLibrary = {},
                    onBack = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share_empty").assertIsDisplayed()
    }

    @Test
    fun sharePickerListsRecordingFromAnotherEntry() = runBlocking {
        val bytes = PronunciationPackFixtures.mp3Bytes()
        val recordingUuid = UUID.randomUUID().toString()
        val relativePath = "personal/$recordingUuid.mp3"
        File(root, relativePath).apply { parentFile?.mkdirs() }.writeBytes(bytes)
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = recordingUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "共享源",
                    sourceOrder = 0,
                    contentSha256 = PronunciationPackFixtures.sha256(bytes),
                    byteSize = bytes.size.toLong(),
                    durationMs = 200L,
                    relativePath = relativePath,
                ),
            ),
        )
        val otherId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = UUID.randomUUID().toString(),
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "remain",
                meaningSource = "DICTIONARY",
                createdAt = 2L,
            ),
        )
        repository.shareExistingRecording(
            LexemePronunciationOwner(otherId, "ja", "残る", "のこる"),
            "残る",
            recordingUuid,
        )
        val owner = LexemePronunciationOwner(lexemeId, "ja", "声", "こえ")
        composeRule.setContent {
            MaterialTheme {
                LexemePronunciationManagementScreen(
                    owner = owner,
                    displayForm = "声",
                    effectiveReading = "こえ",
                    repository = repository,
                    pronunciation = null,
                    preferences = null,
                    resolveDisplayName = { UriName(it) },
                    onOpenPronunciationLibrary = {},
                    onBack = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share_pick_$recordingUuid").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_share_pick_$recordingUuid").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_manage_row_$recordingUuid")
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun UriName(uri: String): String = uri.substringAfterLast('/')
}

private object StubLexemePronunciationPlayer : LexemePronunciationPlayer {
    override fun prepare(file: File, listener: LexemePronunciationPlayerListener) = Unit

    override fun arm(): Boolean = false

    override fun start(): Boolean = false

    override fun stop() = Unit
}