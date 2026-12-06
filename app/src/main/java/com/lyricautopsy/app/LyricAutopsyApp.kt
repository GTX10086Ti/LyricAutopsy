package com.lyricautopsy.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.SongLearningScreen
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.trackbundle.TrackImporter

@Composable
fun LyricAutopsyApp(
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
) {
    var selectedDestination by rememberSaveable {
        mutableStateOf(PrimaryDestination.SongLearning)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                PrimaryDestination.entries.forEach { destination ->
                    TextButton(
                        onClick = { selectedDestination = destination },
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
        DestinationScreen(
            destination = selectedDestination,
            contentProvider = contentProvider,
            audioImportDraftFactory = audioImportDraftFactory,
            lrcImportInteractor = lrcImportInteractor,
            trackImporter = trackImporter,
            trackImportRepository = trackImportRepository,
            languagePackRepository = languagePackRepository,
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .padding(24.dp),
        )
    }
}

@Composable
private fun DestinationScreen(
    destination: PrimaryDestination,
    contentProvider: BaselineContentProvider,
    audioImportDraftFactory: AudioImportDraftFactory,
    lrcImportInteractor: LrcImportInteractor,
    trackImporter: TrackImporter,
    trackImportRepository: TrackImportRepository,
    languagePackRepository: LanguagePackRepository? = null,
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
            )
        } else {
            Text(
                text = contentProvider.summary(destination),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}
