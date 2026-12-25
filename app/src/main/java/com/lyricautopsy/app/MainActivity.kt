package com.lyricautopsy.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.grammar.RoomGrammarPackStateSource
import com.lyricautopsy.app.interop.AnkiCsvExportSource
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LibraryLexemeBackfill
import com.lyricautopsy.app.library.LyricVersionManagementSource
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.migration.MigrationExportUiController
import com.lyricautopsy.app.migration.MigrationImportUiController
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackSessionEntry
import com.lyricautopsy.app.playback.PlaybackSessionEntryPoint
import com.lyricautopsy.app.playback.PlaybackSessionService
import com.lyricautopsy.app.review.ReviewEventWriter
import com.lyricautopsy.app.review.ReviewRepository
import com.lyricautopsy.app.search.SearchRepository
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var baselineContentProvider: BaselineContentProvider

    @Inject
    lateinit var audioImportDraftFactory: AudioImportDraftFactory

    @Inject
    lateinit var lrcImportInteractor: LrcImportInteractor

    @Inject
    lateinit var trackImporter: TrackImporter

    @Inject
    lateinit var trackImportRepository: TrackImportRepository

    @Inject
    lateinit var languagePackRepository: LanguagePackRepository

    @Inject
    lateinit var lyricLineDataSource: LyricLineDataSource

    @Inject
    lateinit var trackMediaSourceDataSource: TrackMediaSourceDataSource

    @Inject
    lateinit var trackLibraryDataSource: TrackLibraryDataSource

    @Inject
    lateinit var playbackController: PlaybackController

    @Inject
    lateinit var lexemeDataSource: LexemeDataSource

    @Inject
    lateinit var lexemeExtractionService: LexemeExtraction

    @Inject
    lateinit var userContentRepository: UserContentRepository

    @Inject
    lateinit var searchRepository: SearchRepository

    @Inject
    lateinit var reviewRepository: ReviewRepository

    @Inject
    lateinit var libraryLexemeBackfill: LibraryLexemeBackfill

    @Inject
    lateinit var reviewEventWriter: ReviewEventWriter

    @Inject
    lateinit var applicationScope: CoroutineScope

    @Inject
    lateinit var grammarPackDao: GrammarPackDao

    /** Ticket 13: same Room database, for one-transaction hint-control actions. */
    @Inject
    lateinit var database: LyricAutopsyDatabase

    /** Ticket 09: the same Room clip store is used by song detail and review. */
    @Inject
    lateinit var practiceClipDao: PracticeClipDao

    /** Ticket 10: the single per-Song visibility row; no new persistence layer. */
    @Inject
    lateinit var trackLyricStateDao: TrackLyricStateDao

    /** T18: read-only interop export source over the same Room database. */
    @Inject
    lateinit var interopExportSource: AnkiCsvExportSource

    /** T16.9: whole-library migration export with preview, progress and cancel. */
    @Inject
    lateinit var migrationExportController: MigrationExportUiController

    /** T17: migration import with a verified preview and explicit merge/replace. */
    @Inject
    lateinit var migrationImportController: MigrationImportUiController

    /**
     * T15: the override layer's DAO. The hint list marks hidden points by reading
     * this table, and hide/restore writes only here, so a pack's own rows stay
     * the import's byte-for-byte.
     */
    @Inject
    lateinit var userContentDao: UserContentDao

    /** Ticket 03: app-private route memory, separate from Room and grants. */
    @Inject
    lateinit var importRoutePreferencesStore: ImportRoutePreferencesStore

    /** Ticket 06: last successfully saved lyric split rule and literal separator. */
    @Inject
    lateinit var lyricImportPreferencesStore: LyricImportPreferencesStore

    /** Ticket 18: read + rename source for 歌词管理 over the same Room database. */
    @Inject
    lateinit var lyricVersionManagementSource: LyricVersionManagementSource

    /** Ticket 05: read-only vocabulary file loader for the import preview. */
    @Inject
    lateinit var vocabularyImportInteractor: com.lyricautopsy.app.vocabulary.VocabularyImportInteractor

    /**
     * T14.10: built from the two read seams the app already injects, so the
     * grammar state needs no new Hilt binding and no screen-level query.
     */
    private val grammarPackStateSource: RoomGrammarPackStateSource by lazy {
        RoomGrammarPackStateSource(grammarPackDao, lyricLineDataSource)
    }

    /**
     * Ticket 06: song and line requested by a tap on the media notification.
     * Compose state on the main thread so a cold start ([onCreate]) and a tap
     * while the activity already exists ([onNewIntent]) reach the same reader
     * entry; the app clears it once consumed.
     */
    private var playbackEntryRequest by mutableStateOf<PlaybackSessionEntryPoint?>(null)

    /**
     * Ticket 04: Android 13+ notification permission requested on launch,
     * before background playback is ever relied on. Denial stays non-blocking.
     */
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        // Ticket 06: a fresh launch carries the notification's song and line;
        // a restored activity already kept its own reader state in rememberSaveable.
        if (savedInstanceState == null) {
            playbackEntryRequest = PlaybackSessionEntry.parse(intent)
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    LyricAutopsyApp(
                        baselineContentProvider,
                        audioImportDraftFactory,
                        lrcImportInteractor,
                        trackImporter,
                        trackImportRepository,
                        languagePackRepository,
                        lyricLineDataSource,
                        trackMediaSourceDataSource,
                        playbackController,
                        lexemeDataSource,
                        lexemeExtractionService,
                        userContentRepository,
                        searchRepository,
                        reviewRepository,
                        libraryLexemeBackfill,
                        reviewEventWriter,
                        applicationScope,
                        grammarPackDao,
                        grammarPackStateSource,
                        userContentDao,
                        interopExportSource,
                        migrationExportController,
                        migrationImportController,
                        trackLibraryDataSource,
                        practiceClipDao = practiceClipDao,
                        trackLyricStateDao = trackLyricStateDao,
                        importRoutePreferencesStore = importRoutePreferencesStore,
                        lyricImportPreferencesStore = lyricImportPreferencesStore,
                        database = database,
                        lyricVersionManagementSource = lyricVersionManagementSource,
                        vocabularyImportInteractor = vocabularyImportInteractor,
                        playbackEntryRequest = playbackEntryRequest,
                        onPlaybackEntryConsumed = { playbackEntryRequest = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Ticket 06: singleTop delivers a tap on the notification here while the
        // app is already alive; open the song and line the notification shows.
        // The launch intent is left untouched: the request travels through the
        // Compose state below, and the original launch identity stays stable.
        PlaybackSessionEntry.parse(intent)?.let { playbackEntryRequest = it }
    }

    override fun onStart() {
        super.onStart()
        // Ticket 04: the session service is a thin shell around the singleton
        // coordinator; starting it is idempotent and Media3 posts no
        // notification until audio is actually playing.
        PlaybackSessionService.start(this)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
