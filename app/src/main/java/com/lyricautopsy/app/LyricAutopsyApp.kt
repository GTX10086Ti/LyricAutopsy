package com.lyricautopsy.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.SongLearningScreen
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.usercontent.UserContentRepository

@Composable
fun LyricAutopsyApp(
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
    lyricLineDataSource: LyricLineDataSource? = null,
    trackMediaSourceDataSource: TrackMediaSourceDataSource? = null,
    playbackController: PlaybackController? = null,
    lexemeDataSource: LexemeDataSource? = null,
    lexemeExtractionService: LexemeExtraction? = null,
    userContentRepository: UserContentRepository? = null,
) {
    var selectedDestination by rememberSaveable {
        mutableStateOf(PrimaryDestination.SongLearning)
    }
    // Simple local state instead of a navigation library: trackId 0 = library list.
    var openTrack by rememberSaveable(stateSaver = TrackDetailIdentitySaver) {
        mutableStateOf(TrackDetailIdentity(trackId = 0L))
    }
    var unavailableMessage by rememberSaveable { mutableStateOf<String?>(null) }
    val detailOpen = openTrack.trackId != 0L
    val detailDataSource = lyricLineDataSource

    fun closeDetail() {
        openTrack = TrackDetailIdentity(trackId = 0L)
    }

    // System back leaves the detail screen instead of finishing the activity.
    BackHandler(enabled = detailOpen) { closeDetail() }

    Scaffold(
        bottomBar = {
            NavigationBar {
                PrimaryDestination.entries.forEach { destination ->
                    TextButton(
                        onClick = {
                            // Switching a bottom tab always leaves the detail screen.
                            closeDetail()
                            selectedDestination = destination
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("destination_${destination.name}"),
                    ) {
                        Text(
                            text = destination.label,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
        ) {
            val message = unavailableMessage
            if (message != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("track_detail_unavailable"),
                    )
                    TextButton(onClick = { unavailableMessage = null }) {
                        Text("知道了")
                    }
                }
            }
            if (detailOpen && detailDataSource != null) {
                TrackDetailScreen(
                    track = openTrack,
                    lyricLineDataSource = detailDataSource,
                    onBack = { closeDetail() },
                    mediaSourceDataSource = trackMediaSourceDataSource,
                    playback = playbackController,
                    lexemeDataSource = lexemeDataSource,
                    lexemeExtraction = lexemeExtractionService,
                    userContentRepository = userContentRepository,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .padding(24.dp),
                )
            } else {
                DestinationScreen(
                    destination = selectedDestination,
                    contentProvider = contentProvider,
                    audioImportDraftFactory = audioImportDraftFactory,
                    lrcImportInteractor = lrcImportInteractor,
                    trackImporter = trackImporter,
                    trackImportRepository = trackImportRepository,
                    languagePackRepository = languagePackRepository,
                    onOpenTrack = { track ->
                        if (detailDataSource == null) {
                            // Never fail silently: say why the detail screen cannot open.
                            unavailableMessage =
                                "无法打开逐句浏览：歌词数据层不可用，请重新导入该歌曲后重试。"
                        } else {
                            unavailableMessage = null
                            openTrack = TrackDetailIdentity(
                                trackId = track.trackId,
                                title = track.title,
                                artist = track.artist,
                                trackDurationMs = track.durationMs,
                            )
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .padding(24.dp),
                )
            }
        }
    }
}

/** Keeps the open-detail header data across process recreation without a nav graph. */
private val TrackDetailIdentitySaver: Saver<TrackDetailIdentity, Any> = listSaver(
    save = {
        listOf(it.trackId, it.title, it.artist, it.trackDurationMs)
    },
    restore = {
        TrackDetailIdentity(
            trackId = it[0] as Long,
            title = it[1] as String?,
            artist = it[2] as String?,
            trackDurationMs = it[3] as Long?,
        )
    },
)

@Composable
private fun DestinationScreen(
    destination: PrimaryDestination,
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
    onOpenTrack: (LibraryTrack) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = destination.label,
            style = MaterialTheme.typography.headlineLarge,
        )
        if (destination == PrimaryDestination.SongLearning) {
            SongLearningScreen(
                contentProvider = contentProvider,
                audioImportDraftFactory = audioImportDraftFactory,
                lrcImportInteractor = lrcImportInteractor,
                trackImporter = trackImporter,
                trackImportRepository = trackImportRepository,
                languagePackRepository = languagePackRepository,
                onOpenTrack = onOpenTrack,
            )
        } else {
            Text(
                text = contentProvider.summary(destination),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
