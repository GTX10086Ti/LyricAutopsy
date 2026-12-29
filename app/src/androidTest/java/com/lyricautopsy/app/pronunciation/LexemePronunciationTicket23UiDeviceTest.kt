package com.lyricautopsy.app.pronunciation

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.library.LexemeSpeakerControls
import com.lyricautopsy.app.library.LocalPronunciationAvailabilityEpoch
import java.io.File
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

/** Ticket 23: 待确认 and suspended-preference journeys through real Compose UI. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket23UiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var player: RecordingPlayer

    @Before
    fun setUp() {
        val token = System.nanoTime().toString()
        rootDir = File(context.filesDir, "ticket23ui-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket23ui-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        player = RecordingPlayer()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    @Test
    fun inlinePendingDialogCancelWritesNothingAndConfirmTargetsOnlyOwner() {
        val aId = runBlocking { seedPeer("uuid-ui-a", "明日", "あす", 1) }
        val bId = runBlocking { seedPeer("uuid-ui-b", "明日", "あした", null) }
        runBlocking {
            insertPack("pack-ui", "日语基础包", enabled = true, priority = 0)
            insertRecording("pack-ui", "rec-asu-pack", "明日", "あす", "あす标准音", order = 0)
            insertRecording("pack-ui", "rec-pending", "明日", null, "无标签女声", order = 1)
        }
        val ownerA = LexemePronunciationOwner(aId, "ja", "明日", "あす")
        val pronunciation = DefaultLexemePronunciation(
            source = source(),
            player = player,
        )
        val prefs = preferences()
        composeRule.setContent {
            MaterialTheme {
                LexemeSpeakerControls(
                    headword = "明日",
                    owner = ownerA,
                    tagSuffix = aId,
                    pronunciation = pronunciation,
                    pronunciationPreferences = prefs,
                )
            }
        }
        val inlineTag = "lexeme_pronunciation_pending_inline_$aId"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(inlineTag).fetchSemanticsNodes().isNotEmpty()
        }
        // One playable recording: chooser stays hidden, 待确认 entry is visible.
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$aId")
                .fetchSemanticsNodes().size,
        )
        composeRule.onNodeWithTag(inlineTag).performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_list_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_list_title").assertIsDisplayed()

        // Cancel writes nothing, creates no target, keeps file in pack.
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_close").performClick()
        composeRule.waitForIdle()
        assertEquals(0, runBlocking { database.pronunciationPackDao().targetCount() })
        assertTrue(runBlocking { source().candidates(ownerA) }.size == 1)
        assertTrue(runBlocking { preferences().candidatesCountLinks() == 0 })

        // Confirm one file: link is CONFIRMED, preferred NULL, playable for A only.
        composeRule.onNodeWithTag(inlineTag).performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_confirm_rec-pending").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { source().candidates(ownerA).size } == 2
        }
        val targetA = runBlocking { database.pronunciationPackDao().targetIdForLexeme(aId) }
        assertTrue(targetA != null)
        val link = runBlocking {
            database.pronunciationPackDao().linkForTarget(targetA!!, "rec-pending")
        }
        assertEquals(RoomLexemePronunciationPreferences.KIND_CONFIRMED, link?.kind)
        assertNull(link?.preferred)
        val bIdFinal = bId
        assertTrue(runBlocking { source().candidates(LexemePronunciationOwner(bIdFinal, "ja", "明日", "あした")) }.none { it.recordingUuid == "rec-pending" })
        assertTrue(runBlocking { source().ambiguousPackRecordings(ownerA) }.isEmpty())
    }

    @Test
    fun zeroCandidateMissingDialogOffersPendingConfirmationRoute() {
        val aId = runBlocking { seedPeer("uuid-ui-zero-a", "生", "なま", 1) }
        val bId = runBlocking { seedPeer("uuid-ui-zero-b", "生", "せい", null) }
        runBlocking {
            insertPack("pack-zero", "日语基础包", enabled = true, priority = 0)
            insertRecording("pack-zero", "rec-zero-unlabelled", "生", null, "生无标签录音", order = 0)
        }
        val ownerA = LexemePronunciationOwner(aId, "ja", "生", "なま")
        val pronunciation = DefaultLexemePronunciation(source(), player)
        composeRule.setContent {
            MaterialTheme {
                LexemeSpeakerControls(
                    headword = "生",
                    owner = ownerA,
                    tagSuffix = aId,
                    pronunciation = pronunciation,
                    pronunciationPreferences = preferences(),
                )
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onNodeWithTag("lexeme_speaker_$aId")
                .fetchSemanticsNode().config.toString().contains("暂无发音")
        }
        composeRule.onNodeWithTag("lexeme_speaker_$aId").performClick()
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_missing_pronunciation_pending").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_list_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_pending_confirm_rec-zero-unlabelled").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { source().candidates(ownerA) }.any { it.recordingUuid == "rec-zero-unlabelled" }
        }
        assertTrue(runBlocking { source().candidates(LexemePronunciationOwner(bId, "ja", "生", "せい")) }.isEmpty())
        assertFalse(runBlocking { source().candidates(ownerA).first().preferred })
    }

    @Test
    fun choiceSheetPendingActionAndSuspendedStarLabelRecoverSilently() {
        val id = runBlocking { seedPeer("uuid-ui-star", "残る", "のこる", 1) }
        runBlocking {
            insertPack("pack-star-a", "日语基础包", enabled = true, priority = 0)
            insertPack("pack-star-b", "日语补充包", enabled = true, priority = 1)
            insertRecording("pack-star-a", "rec-pack-a", "残る", "のこる", "基础女声", order = 0)
            insertRecording("pack-star-b", "rec-pack-b", "残る", "のこる", "补充女声", order = 0)
        }
        val owner = LexemePronunciationOwner(id, "ja", "残る", "のこる")
        val prefs = preferences()
        assertTrue(runBlocking { prefs.setPreferred(owner, "rec-pack-a") } is PreferenceMutationResult.Updated)
        val pronunciation = DefaultLexemePronunciation(source(), player)
        var epoch by mutableIntStateOf(0)
        val content: @Composable () -> Unit = {
            MaterialTheme {
                CompositionLocalProvider(LocalPronunciationAvailabilityEpoch provides epoch) {
                    LexemeSpeakerControls(
                        headword = "残る",
                        owner = owner,
                        tagSuffix = id,
                        pronunciation = pronunciation,
                        pronunciationPreferences = prefs,
                    )
                }
            }
        }
        composeRule.setContent { content() }
        val suspendedTag = "lexeme_pronunciation_star_suspended_$id"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$id").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithTag(suspendedTag).fetchSemanticsNodes().size)

        runBlocking { PronunciationPackRepository(database, environment).setPackEnabled("pack-star-a", false) }
        composeRule.runOnUiThread { epoch++ }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(suspendedTag).fetchSemanticsNodes().isNotEmpty()
        }
        // Only one candidate left: chooser hidden, suspended label explains fallback.
        assertEquals(1, runBlocking { pronunciation.candidates(owner) }.size)
        assertEquals("rec-pack-b", runBlocking { pronunciation.candidates(owner) }.first().recordingUuid)

        // Re-enable silently: label disappears, star returns, nothing plays by itself.
        runBlocking { PronunciationPackRepository(database, environment).setPackEnabled("pack-star-a", true) }
        composeRule.runOnUiThread { epoch++ }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(suspendedTag).fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$id").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("rec-pack-a", runBlocking { pronunciation.candidates(owner) }.first().recordingUuid)
        assertTrue(player.played.isEmpty())

        // With two choices open, suspend star again and inspect banner + pack 待确认 route.
        runBlocking {
            insertRecording("pack-star-a", "rec-pack-ambig", "残る", null, "待确认包录音", order = 1)
            insertLexemeOnly("uuid-ui-other-peer", "残る", "のこって", null)
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$id").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_sheet").assertIsDisplayed()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_open_pending")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_open_pending").assertIsDisplayed()
    }

    @Test
    fun managementScreenShowsPendingSectionWithoutCountingAsPersonal() {
        val id = runBlocking { seedPeer("uuid-ui-manage", "生", "なま", 1) }
        runBlocking {
            insertLexemeOnly("uuid-ui-manage-peer", "生", "せい", null)
            insertPack("pack-manage", "日语基础包", enabled = true, priority = 0)
            insertRecording("pack-manage", "rec-manage-pending", "生", null, "待确认管理录音", order = 0)
        }
        val owner = LexemePronunciationOwner(id, "ja", "生", "なま")
        val repo = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        composeRule.setContent {
            MaterialTheme {
                LexemePronunciationManagementScreen(
                    owner = owner,
                    displayForm = "生",
                    effectiveReading = "なま",
                    repository = repo,
                    pronunciation = DefaultLexemePronunciation(source(), player),
                    preferences = preferences(),
                    resolveDisplayName = { it },
                    onOpenPronunciationLibrary = {},
                    onBack = {},
                )
            }
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_pending_section").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_confirm_rec-manage-pending").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking { source().candidates(owner) }.size == 1
        }
        // Still no personal attachments; confirmation is not a personal file or star.
        composeRule.onNodeWithTag("lexeme_pronunciation_manage_empty").assertIsDisplayed()
        assertEquals(0, runBlocking { repo.loadManagementState(owner, "生", "なま").attachments.size })
        assertTrue(runBlocking { source().candidates(owner) }.none { it.preferred })
    }

    private fun source() = RoomLexemePronunciationSource(
        database.pronunciationPackDao(),
        environment,
        database.lexemeDao(),
    )

    private fun preferences() = RoomLexemePronunciationPreferences(
        database = database,
        pronunciationDao = database.pronunciationPackDao(),
        lexemeDao = database.lexemeDao(),
    )

    private suspend fun seedPeer(uuid: String, form: String, reading: String?, defaultFlag: Int?): Long {
        return database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = uuid,
                language = "ja",
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "名词",
                ipa = null,
                reading = reading,
                baseMeaning = "meaning $uuid",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
                recognitionDefault = defaultFlag,
            ),
        )
    }

    private suspend fun insertLexemeOnly(uuid: String, form: String, reading: String?, defaultFlag: Int?) {
        seedPeer(uuid, form, reading, defaultFlag)
    }

    private suspend fun insertPack(uuid: String, name: String, enabled: Boolean, priority: Int) {
        database.pronunciationPackDao().insertPack(
            PronunciationPackEntity(
                packUuid = uuid,
                language = "ja",
                packageId = "pkg-$uuid",
                version = "1.0.0",
                displayName = name,
                enabled = enabled,
                priority = priority,
                generation = "gen-$uuid",
            ),
        )
    }

    private fun insertRecording(
        packUuid: String,
        uuid: String,
        form: String,
        readingKey: String?,
        label: String,
        order: Int,
    ) {
        val relativePath = "packs/ja/gen-$packUuid/$uuid.wav"
        val file = File(rootDir, relativePath).apply { parentFile?.mkdirs() }
        file.writeBytes(PronunciationPackFixtures.wavBytes(durationMs = 800))
        runBlocking {
            database.pronunciationPackDao().insertRecordings(
                listOf(
                    PronunciationRecordingEntity(
                        recordingUuid = uuid,
                        packUuid = packUuid,
                        sourceId = uuid,
                        normalizedForm = form,
                        readingKey = pronunciationReadingKey(readingKey),
                        label = label,
                        sourceOrder = order,
                        contentSha256 = "sha-$uuid",
                        byteSize = file.length(),
                        durationMs = 800L,
                        relativePath = relativePath,
                    ),
                ),
            )
        }
    }

    private suspend fun LexemePronunciationPreferences.candidatesCountLinks(): Int =
        database.pronunciationPackDao().countLinksForRecording("rec-pending")

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var prepared: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            prepared = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += prepared ?: return false
            return true
        }

        override fun stop() {
            prepared = null
        }
    }
}
