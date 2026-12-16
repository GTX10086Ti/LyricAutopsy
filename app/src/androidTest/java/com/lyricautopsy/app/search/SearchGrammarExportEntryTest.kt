package com.lyricautopsy.app.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Search opens a saved song by local ID; the app resolves its stable request identity. */
@RunWith(AndroidJUnit4::class)
class SearchGrammarExportEntryTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun searchResultOpensSavedSongAndItsGrammarRequestUsesResolvedIdentity() {
        var captured: String? = null
        composeRule.setContent {
            MaterialTheme {
                LyricAutopsyApp(
                    contentProvider = object : BaselineContentProvider {
                        override fun summary(destination: PrimaryDestination) = "本地歌曲"
                    },
                    audioImportDraftFactory = AudioImportDraftFactory(EmptyAudioEnvironment),
                    lrcImportInteractor = LrcImportInteractor(EmptyLrcEnvironment),
                    trackImporter = object : TrackImporter {
                        override fun createBundle(
                            audioDraft: AudioImportDraft,
                            lrcFileName: String?,
                            lrcResult: LrcParseResult,
                        ): TrackBundle = error("Not used by this navigation test")
                    },
                    trackImportRepository = EmptyTrackImportRepository,
                    lyricLineDataSource = SavedSongLines,
                    searchRepository = object : SearchRepository {
                        override fun search(query: String): Flow<List<SearchResult>> = flowOf(
                            listOf(
                                SearchResult(
                                    kind = SearchResultKind.LYRIC_LINE,
                                    title = LYRICS,
                                    detail = "Saved song · 歌词",
                                    trackId = TRACK_ID,
                                    lyricLineId = LINE_ID,
                                ),
                            ),
                        )
                    },
                    trackLibraryDataSource = SavedSongLibrary,
                    grammarPackSink = { captured = it },
                )
            }
        }

        composeRule.onNodeWithTag("open_search").performClick()
        composeRule.onNodeWithTag("search_query").performTextInput("lyric")
        composeRule.onNodeWithTag("search_open_lyric_line_$LINE_ID").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("current_lyric_text")
            .assertIsDisplayed()
            .assertTextEquals(LYRICS)
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_export_grammar").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithTag("grammar_pack_export").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("grammar_pack_export")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }

        val request = captured.orEmpty()
        assertTrue(request.contains("\"trackExternalUuid\":\"$TRACK_UUID\""))
        assertTrue(request.contains("\"trackFingerprint\":\"$FINGERPRINT\""))
        assertTrue(request.contains(LYRICS))
        assertFalse(request.contains("externalUuid is missing"))
        assertNotNull(captured)
    }

    private object SavedSongLibrary : TrackLibraryDataSource {
        private val song = LibraryTrack(
            trackId = TRACK_ID,
            externalUuid = TRACK_UUID,
            title = "Saved song title",
            artist = "Saved artist",
            durationMs = 20_000L,
            primaryLanguage = "en",
            sourceFingerprint = FINGERPRINT,
        )

        override suspend fun findByExternalUuid(externalUuid: String): TrackEntity? = null
        override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity? = null
        override suspend fun persistIfAbsent(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
            version: com.lyricautopsy.app.data.LyricVersionEntity?,
        ): TrackPersistOutcome = error("Not used by this navigation test")
        override suspend fun insertTrackWithMediaSource(
            track: TrackEntity,
            mediaSource: MediaSourceEntity,
            lyricLines: List<LyricLineEntity>,
        ): Long = error("Not used by this navigation test")
        override fun observeLibrary(): Flow<List<LibraryTrack>> = flowOf(listOf(song))
        override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity> = emptyList()
        override suspend fun updateMediaSource(mediaSource: MediaSourceEntity) = Unit
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = flowOf(null)
    }

    private object SavedSongLines : LyricLineDataSource {
        private val line = LyricLineEntity(
            lyricLineId = LINE_ID,
            trackId = TRACK_ID,
            versionUuid = TRACK_UUID,
            lineOrder = 1,
            rawStartTimeMs = 0L,
            rawEndTimeMs = null,
            rawLineNumber = 1,
            rawText = LYRICS,
            startTimeMs = 0L,
            endTimeMs = 1_000L,
            timingSource = "DERIVED",
            normalizedText = LYRICS,
            language = "en",
            inlineTimingMs = null,
            validityState = "VALID",
            lineKey = "en|$LYRICS|1",
        )

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> =
            flowOf(listOf(line).filter { it.trackId == trackId })

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            observeLyricLines(trackId).map { rows ->
                rows.map { LyricLineContext(current = it, previous = null, next = null) }
            }
    }

    private object EmptyTrackImportRepository : TrackImportRepository {
        override val library: Flow<List<LibraryTrack>> = flowOf(emptyList())
        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult = error("Not used by this navigation test")
        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)
        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null
        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()
        override suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft): TrackRelinkResult =
            error("Not used by this navigation test")
    }

    private object EmptyAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String) = true
    }

    private object EmptyLrcEnvironment : LrcImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun readText(uriString: String) = ""
    }

    private companion object {
        const val TRACK_ID = 71L
        const val LINE_ID = 711L
        const val TRACK_UUID = "11111111-2222-3333-4444-555555555555"
        const val FINGERPRINT = "saved-song-fingerprint"
        const val LYRICS = "The saved song lyric"
    }
}
