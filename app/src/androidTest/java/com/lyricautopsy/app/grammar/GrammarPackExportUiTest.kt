package com.lyricautopsy.app.grammar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T13's export, driven through the real screen: the warning is on screen, the
 * button hands over a versioned request built from the song's own lines, and the
 * request is a local file — the screen has no network seam at all.
 *
 * The SAF picker cannot be driven from a test, so the screen accepts a sink that
 * receives the very same JSON the picker would write (`grammarPackSink`), and an
 * injected clock so `generatedAt` is assertable.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackExportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exportWarnsThatLyricsLeaveTheAppAndWritesAVersionedRequest() {
        var captured: String? = null
        setDetailContent(
            identity = fullIdentity(),
            sink = { captured = it },
        )

        scrollTo("grammar_pack_export_warning")
        composeRule.onNodeWithTag("grammar_pack_export_warning")
            .assertIsDisplayed()
            .assertTextContains("应用不会上传或调用任何 LLM", substring = true)
            .assertTextContains("可能被发送给外部模型", substring = true)
        scrollTo("grammar_pack_export")
        composeRule.onNodeWithTag("grammar_pack_export")
            .assertIsEnabled()
            .assertTextContains("导出语法请求")

        composeRule.onNodeWithTag("grammar_pack_export").performClick()
        // The request is built off the main thread (hashing every line), so the
        // hand-off is awaited rather than assumed to be synchronous.
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }
        composeRule.waitForIdle()

        assertNotNull("导出未生成 JSON", captured)
        val json = captured.orEmpty()
        listOf(
            "\"generator\"",
            "\"schemaVersion\"",
            "\"promptVersion\"",
            "\"lyricsFingerprint\"",
            "\"trackFingerprint\"",
            "\"primaryLanguage\"",
            "\"lineKey\"",
            "\"textHash\"",
            "\"language\"",
            "\"prompt\"",
        ).forEach { field ->
            assertTrue("请求文件缺少 $field", json.contains(field))
        }
        // Stable line keys, the track's real language and the injected time.
        assertTrue(json.contains("\"lineKey\":\"en|First line|1\""))
        assertTrue(json.contains("\"text\":\"First line\""))
        // The file names its generator, so an imported pack can record it.
        assertTrue(json.contains("\"generator\":{\"name\":\"LyricAutopsy\""))
        assertTrue(json.contains("\"generatedAt\":1234"))
        assertTrue(json.contains("\"primaryLanguage\":\"en\""))
        assertTrue(json.contains("\"trackExternalUuid\":\"$TRACK_UUID\""))
        // Ticket 13: the request is bound to the rendered lyric version.
        assertTrue(json.contains("\"versionUuid\":\"$VERSION\""))
        // Batches are labelled so a long song can be merged back.
        assertTrue(json.contains("\"index\":1"))
        assertTrue(json.contains("\"total\":1"))
        // The app itself never uploads: nothing in the file points anywhere.
        assertFalse(json.contains("http://"))
        assertFalse(json.contains("https://"))
        scrollTo("grammar_pack_export_status")
        composeRule.onNodeWithTag("grammar_pack_export_status").assertIsDisplayed()
    }

    @Test
    fun longSongIsHandedOverInBatchesOfTwenty() {
        var captured: String? = null
        setDetailContent(
            identity = fullIdentity(),
            lines = (1..25).map { index ->
                lyricLine(order = index, text = "Line $index", start = index * 1_000L)
            },
            sink = { captured = it },
        )

        scrollTo("grammar_pack_export")
        composeRule.onNodeWithTag("grammar_pack_export").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }
        composeRule.waitForIdle()

        assertNotNull("导出未生成 JSON", captured)
        val json = captured.orEmpty()
        assertTrue(json.contains("\"index\":2"))
        assertTrue(json.contains("\"total\":2"))
        // The status line states what was written, so the learner can tell.
        scrollTo("grammar_pack_export_status")
        composeRule.onNodeWithTag("grammar_pack_export_status")
            .assertTextContains("2 批 / 25 行歌词", substring = true)
    }

    @Test
    fun grammarRequestContainsOnlyTheSelectedSongsLyrics() {
        var captured: String? = null
        val firstSongLine = lyricLine(order = 1, text = "Selected song lyric", start = 1_000L)
        val otherSongLine = lyricLine(order = 1, text = "Other song lyric", start = 1_000L)
            .copy(trackId = 8L, lineKey = "en|Other song lyric|1")
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = fullIdentity(),
                    lyricLineDataSource = FakeLyricLineDataSource(listOf(firstSongLine, otherSongLine)),
                    onBack = {},
                    grammarPackSink = { captured = it },
                    now = { 1234L },
                )
            }
        }
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_grammar").performClick()
        composeRule.onNodeWithTag("grammar_pack_export").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }

        val json = captured.orEmpty()
        assertTrue(json.contains("Selected song lyric"))
        assertFalse(json.contains("Other song lyric"))
        assertTrue(json.contains("\"trackExternalUuid\":\"$TRACK_UUID\""))
        // Ticket 13: the request is bound to the rendered lyric version.
        assertTrue(json.contains("\"versionUuid\":\"$VERSION\""))
    }

    @Test
    fun exportIsDisabledWithAnExplicitReasonWhenTheTrackHasNoLibraryIdentity() {
        // Search/review entry points open a song by row id only.
        setDetailContent(identity = TrackDetailIdentity(trackId = 7L, title = "Midnight Static"))

        scrollTo("grammar_pack_export")
        composeRule.onNodeWithTag("grammar_pack_export").assertIsNotEnabled()
        scrollTo("grammar_pack_export_unavailable")
        composeRule.onNodeWithTag("grammar_pack_export_unavailable")
            .assertIsDisplayed()
            .assertTextContains("返回曲库重新打开歌曲", substring = true)
        // The warning stays visible even when the button is disabled: the
        // learner still learns that a request would contain the lyrics.
        scrollTo("grammar_pack_export_warning")
        composeRule.onNodeWithTag("grammar_pack_export_warning").assertIsDisplayed()
    }

    private fun setDetailContent(
        identity: TrackDetailIdentity,
        lines: List<LyricLineEntity> = threeLines(),
        sink: ((String) -> Unit)? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity,
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    grammarPackSink = sink,
                    now = { 1234L },
                )
            }
        }
        // The export controls live beside the user-content transfer controls,
        // which the song screen shows in lexeme mode.
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_grammar").performClick()
    }

    private fun fullIdentity() = TrackDetailIdentity(
        trackId = 7L,
        title = "Midnight Static",
        artist = "Paper Satellites",
        externalUuid = TRACK_UUID,
        sourceFingerprint = "source-fingerprint-a",
        primaryLanguage = "en",
    )

    private fun scrollTo(tag: String) {
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun threeLines(): List<LyricLineEntity> = listOf(
        lyricLine(order = 1, text = "First line", start = 1_000L),
        lyricLine(order = 2, text = "Second line", start = 3_000L),
        lyricLine(order = 3, text = "Third line", start = 5_500L),
    )

    private fun lyricLine(order: Int, text: String, start: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        versionUuid = VERSION,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = start + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private class FakeLyricLineDataSource(
        initialLines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val lines = MutableStateFlow(initialLines)

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> =
            lines.map { current -> current.filter { it.trackId == trackId } }

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { allLines ->
                val current = allLines.filter { it.trackId == trackId }
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private companion object {
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val VERSION = "11111111-2222-3333-4444-111111111111"
    }
}
