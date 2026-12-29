package com.lyricautopsy.app.pronunciation

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.MainActivity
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
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 19: pronunciation choice surfaces through the real Hilt [MainActivity]
 * shell with app-managed `filesDir/pronunciation` and the production Room DB.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket19ShellDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var lexemeDao: LexemeDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    private val context: Context =
        InstrumentationRegistry.getInstrumentation().targetContext

    private val lexemeIds = mutableMapOf<String, Long>()
    private var trackId = 0L
  private val token = UUID.randomUUID().toString()
    private val wav = PronunciationPackFixtures.wavBytes(durationMs = 200)

    @Before
    fun prepare() {
        hiltRule.inject()
        runBlocking { seedLibrary() }
    }

    @After
    fun cleanup() {
        if (trackId != 0L) {
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM tracks WHERE id = ?",
                arrayOf(trackId),
            )
        }
        File(context.filesDir, "pronunciation/packs/ja/t19-shell-$token").deleteRecursively()
    }

    @Test
    fun mainActivityLexemeModeShowsChooserMissingAndManageDetailPath() {
        runBlocking {
        openTrackDetail()
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_browser").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("残る")}"))
        waitForSpeaker("残る")
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_${id("残る")}")
                .fetchSemanticsNodes().size,
        )

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_${id("生B")}"))
        waitForSpeaker("生B")
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}").assertIsDisplayed()

        composeRule.onNodeWithTag("lexeme_open_detail_${id("生B")}").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_detail_manage_pronunciation")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_manage_pronunciation")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_back").performScrollTo().performClick()

        composeRule.onNodeWithTag("lexeme_pronunciation_choose_${id("生B")}")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_manage").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_close").performClick()
        }
    }

    private fun openTrackDetail() {
        composeRule.onNodeWithTag("destination_SongLearning").performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("open_track_$trackId").fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("open_track_$trackId").performScrollTo()
        composeRule.onNodeWithTag("open_track_$trackId").performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForSpeaker(headword: String) {
        val tag = "lexeme_speaker_${id(headword)}"
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun id(key: String) = requireNotNull(lexemeIds[key])

    private suspend fun seedLibrary() {
        val now = 1_700_000_000_000L
        trackId = trackDao.insertTrackWithMediaSource(
            track = TrackEntity(
                externalUuid = "uuid-t19-shell-$token",
                title = "残る歌",
                artist = "青葉 航",
                durationMs = 218_000L,
                primaryLanguage = "ja",
                sourceFingerprint = "fingerprint-t19-shell",
                createdAt = now,
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "file:///dev/null/t19-shell",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = now,
            ),
            lyricLines = listOf(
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
        val dao = database.pronunciationPackDao()
        val generation = "t19-shell-$token"
        dao.insertPack(
            PronunciationPackEntity(
                packUuid = "pack-t19-shell-$token",
                language = "ja",
                packageId = "ja-core",
                version = "1.0.0",
                displayName = "日语基础发音",
                enabled = true,
                priority = 0,
                generation = generation,
            ),
        )
        dao.insertRecordings(
            listOf(
                recording("rec-nokoru", "残る", "のこる", "标准音", 0, "残る_のこる.wav", generation),
                recording("rec-sei-female", "生", "せい", "女声", 0, "生_せい_女声.wav", generation),
                recording("rec-sei-male", "生", "せい", "男声", 1, "生_せい_男声.wav", generation),
                recording("rec-sho-female", "生", "しょう", "女声", 0, "生_しょう_女声.wav", generation),
                recording("rec-sho-male", "生", "しょう", "男声", 1, "生_しょう_男声.wav", generation),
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
        generation: String,
    ): PronunciationRecordingEntity {
        val relativePath = "packs/ja/$generation/$fileName"
        writeAudio(relativePath)
        return PronunciationRecordingEntity(
            recordingUuid = uuid,
            packUuid = "pack-t19-shell-$token",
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
        val file = File(File(context.filesDir, "pronunciation"), relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(wav)
    }

    private fun line(order: Int, text: String) = LyricLineEntity(
        trackId = 0L,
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
        externalUuid = "uuid-t19-shell-$key-$token",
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

    private companion object {
        const val TIMEOUT_MS = 15_000L
    }
}