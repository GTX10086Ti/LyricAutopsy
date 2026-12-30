package com.lyricautopsy.app

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportMimeTypes
import com.lyricautopsy.app.audioimport.OpenAudioDocument
import com.lyricautopsy.app.audioimport.SongLearningScreen
import com.lyricautopsy.app.audioimport.UriGrantSnapshot
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.lyricimport.LyricImportPreferencesStore
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.grammar.RoomGrammarHintControlActions
import com.lyricautopsy.app.interop.AnkiCsvExportSource
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LanguagePackRepository
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.TrackLibraryDataSource
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.lexicon.BackfillResult
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LibraryLexemeBackfill
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentRepository
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.RoomOccurrenceReassignmentRepository
import com.lyricautopsy.app.lexicon.RoomReextractionPreviewSource
import com.lyricautopsy.app.library.AndroidPracticeWaveformLoader
import com.lyricautopsy.app.library.AndroidRecordingAccessProbe
import com.lyricautopsy.app.library.GrammarHintView
import com.lyricautopsy.app.library.LocalPronunciationAvailabilityEpoch
import com.lyricautopsy.app.library.LyricVersionManagementScreen
import com.lyricautopsy.app.library.LyricVersionManagementSource
import com.lyricautopsy.app.library.PracticeWaveformRepository
import com.lyricautopsy.app.library.ReextractionPreviewScreen
import com.lyricautopsy.app.library.RoomExternalAnnotationApplyGuard
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.library.fileWaveformEnvelopeStore
import com.lyricautopsy.app.library.sharedPreferencesWaveformRevisionStore
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.migration.MigrationExportControls
import com.lyricautopsy.app.migration.MigrationExportUiController
import com.lyricautopsy.app.migration.MigrationImportControls
import com.lyricautopsy.app.migration.MigrationImportUiController
import com.lyricautopsy.app.playback.BackgroundPlaybackAvailability
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackSessionEntryPoint
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.library.AndroidSelectionClipboard
import com.lyricautopsy.app.library.LocalSelectionClipboard
import com.lyricautopsy.app.library.LexemeCreationPersonalAudio
import com.lyricautopsy.app.pronunciation.PendingPronunciationRepository
import com.lyricautopsy.app.pronunciation.RoomPendingPronunciationBindingRepository
import com.lyricautopsy.app.pronunciation.PronunciationTasksScreen
import com.lyricautopsy.app.pronunciation.PRONUNCIATION_TASKS_TAB_ISSUES
import com.lyricautopsy.app.pronunciation.PRONUNCIATION_TASKS_TAB_PENDING
import com.lyricautopsy.app.pronunciation.RoomPendingPronunciationRepository
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.DefaultLexemePronunciation
import com.lyricautopsy.app.pronunciation.ExternalLinkLauncher
import com.lyricautopsy.app.pronunciation.MediaPlayerLexemePronunciationPlayer
import com.lyricautopsy.app.pronunciation.PronunciationLanguage
import com.lyricautopsy.app.pronunciation.PronunciationLibraryScreen
import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.PronunciationPackImportScreen
import com.lyricautopsy.app.pronunciation.PronunciationPackPicker
import com.lyricautopsy.app.pronunciation.LexemePronunciationManagementScreen
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.PersonalPronunciationRepository
import com.lyricautopsy.app.pronunciation.PronunciationPackRepository
import com.lyricautopsy.app.pronunciation.PronunciationResourceCatalog
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationSource
import com.lyricautopsy.app.review.REVIEW_EVENT_WRITE_ERROR_TEST_TAG
import com.lyricautopsy.app.review.ReviewEventWriter
import com.lyricautopsy.app.review.ReviewFinalResult
import com.lyricautopsy.app.review.ReviewHomeScreen
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewNotice
import com.lyricautopsy.app.review.ReviewRepository
import com.lyricautopsy.app.review.recordReviewEventOrNull
import com.lyricautopsy.app.study.LearningScopeRepository
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.study.StudyEligibilityRepository
import com.lyricautopsy.app.study.StudyPreferenceRepository
import com.lyricautopsy.app.search.SearchRepository
import com.lyricautopsy.app.search.SearchResult
import com.lyricautopsy.app.search.SearchOpenTarget
import com.lyricautopsy.app.search.SEARCH_NO_CURRENT_CONTEXT_MESSAGE
import com.lyricautopsy.app.search.searchOpenTarget
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.vocabulary.RoomVocabularyCombinedImportRepository
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.RoomVocabularyMembershipRepository
import com.lyricautopsy.app.ui.StudyStateBanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    searchRepository: SearchRepository? = null,
    reviewRepository: ReviewRepository? = null,
    libraryLexemeBackfill: LibraryLexemeBackfill? = null,
    // T11.6 production seam: every confirmed judgement is appended to the review
    // event history. A null writer (previews/tests) records nothing.
    reviewEventWriter: ReviewEventWriter? = null,
    // Application-level scope for the event write. Null falls back to the
    // composition scope so tests and previews still run without Hilt.
    applicationScope: CoroutineScope? = null,
    // T14.8: the production DAO is injected by MainActivity; tests/previews
    // leave it null and the detail screen keeps its neutral no-pack display.
    grammarPackDao: GrammarPackDao? = null,
    // T14.10: the state source is built from the same DAO plus the lyric data
    // source (MainActivity wires it), so both screens read one derivation.
    grammarPackStateSource: GrammarPackStateSource? = null,
    // T15: the learner's override reader/writer. MainActivity injects the same
    // DAO the user-content repository already uses; tests/previews leave it null
    // and the hint list stays empty and read-only.
    userContentDao: UserContentDao? = null,
    // T18: read-only whole-library interop export; null keeps tests/previews
    // on the explicit "unavailable" path instead of writing an empty file.
    interopExportSource: AnkiCsvExportSource? = null,
    // T16.9: whole-library backup controls; null keeps previews/tests free of
    // any file staging or export side effects.
    migrationExportController: MigrationExportUiController? = null,
    // T17: migration import; null leaves the import controls on the explicit
    // "unavailable" path for previews/tests, with no document or database work.
    migrationImportController: MigrationImportUiController? = null,
    trackLibraryDataSource: TrackLibraryDataSource? = null,
    /** Test seam for the same local Grammar Pack request handed to SAF. */
    grammarPackSink: ((String) -> Unit)? = null,
    /** Ticket 26: test sink capturing pending CSV export text instead of opening SAF. */
    pendingCsvExportSink: ((String) -> Unit)? = null,
    /** Ticket 09: one clip store for song detail and revealed review answers. */
    practiceClipDao: PracticeClipDao? = null,
    /** Ticket 03: last successful picker route per file kind (app-private prefs). */
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    /** Ticket 06: last successfully saved lyric split rule and literal separator. */
    lyricImportPreferencesStore: LyricImportPreferencesStore? = null,
    /** Ticket 10: song-scoped translation visibility; null keeps previews visible. */
    trackLyricStateDao: TrackLyricStateDao? = null,
    /**
     * Ticket 13: the same Room database behind the injected DAOs. Production
     * passes it so one hint action's ownership check, pack delete and marker
     * clear share a single transaction; null keeps previews/tests on fake DAOs.
     */
    database: LyricAutopsyDatabase? = null,
    /**
     * Ticket 18: read + rename source for 歌词管理. Null keeps previews/tests
     * without a navigation destination; production injects the Room source.
     */
    lyricVersionManagementSource: LyricVersionManagementSource? = null,
    /**
     * Ticket 05: reads a chosen CSV/TSV vocabulary file for read-only preview.
     * Null leaves 预览导入 unavailable in previews/tests.
     */
    vocabularyImportInteractor: com.lyricautopsy.app.vocabulary.VocabularyImportInteractor? = null,
    /**
     * Ticket 19: read-only re-extraction preview source. When null, production
     * and shell tests with a Room database build the default Room source; pure
     * previews without either keep the preview explicitly unavailable.
     */
    reextractionPreviewSource: ReextractionPreviewSource? = null,
    /**
     * Ticket 06: song and line carried by a tap on the media notification.
     * [MainActivity] parses the entry-point intent into this and clears it
     * through [onPlaybackEntryConsumed] once the reader opened the passage.
     */
    playbackEntryRequest: PlaybackSessionEntryPoint? = null,
    onPlaybackEntryConsumed: () -> Unit = {},
    /** Ticket 11: optional resource catalog; shipped default has no published links. */
    pronunciationResourceCatalog: PronunciationResourceCatalog = PronunciationResourceCatalog.default(),
    /** Ticket 11: external browser launcher seam; null uses the Android ACTION_VIEW launcher. */
    pronunciationLinkLauncher: ExternalLinkLauncher? = null,
    /** Ticket 12: local ZIP environment seam; null uses Android private storage and SAF. */
    pronunciationPackEnvironment: PronunciationPackEnvironment? = null,
    /** Ticket 12: injectable picker seam; null launches the Android SAF document picker. */
    pronunciationPackPicker: PronunciationPackPicker? = null,
) {
    // Ticket 22 / P17, P19: one preparation seam for the whole app. Song detail,
    // a lexeme context and a revealed review answer all prepare the same
    // recording here, so switching context reuses the envelope. The revision
    // store is the local SharedPreferences counter a relink bumps, and the
    // probe rechecks access before any prepared peak is reused (P20).
    // Ticket 23 / P19: the envelope store keeps prepared peaks across a process
    // restart in the private cache, so reopening an accessible recording is a
    // cache hit instead of a full decode.
    val applicationContext = LocalContext.current.applicationContext
    val practiceWaveformRepository = remember(applicationContext) {
        PracticeWaveformRepository(
            loader = AndroidPracticeWaveformLoader(applicationContext),
            revisions = sharedPreferencesWaveformRevisionStore(applicationContext),
            probe = AndroidRecordingAccessProbe(applicationContext),
            store = fileWaveformEnvelopeStore(applicationContext),
        )
    }
    var selectedDestination by rememberSaveable {
        mutableStateOf(PrimaryDestination.SongLearning)
    }
    // Simple local state instead of a navigation library: trackId 0 = library list.
    var openTrack by rememberSaveable(stateSaver = TrackDetailIdentitySaver) {
        mutableStateOf(TrackDetailIdentity(trackId = 0L))
    }
    // Ticket 18: 歌词管理 is its own full-screen surface above Song details
    // (or directly from a library row). trackId 0 = closed; closing returns to
    // whichever surface opened it without touching the reader or playback.
    var managedTrack by rememberSaveable(stateSaver = TrackDetailIdentitySaver) {
        mutableStateOf(TrackDetailIdentity(trackId = 0L))
    }
    // Ticket 19: read-only re-extraction preview overlay for the open Song's
    // active version. trackId 0 = closed; cancel/back returns to the reader
    // without writing any table.
    var reextractionPreviewTrackId by rememberSaveable { mutableLongStateOf(0L) }
    var reextractionPreviewVersionUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var unavailableMessage by rememberSaveable { mutableStateOf<String?>(null) }
    // Search is a local overlay over both destinations; it hides any open detail
    // while it is on screen and closes first on system back.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // Explains a global search hit that has no active Song context to open.
    var searchNotice by rememberSaveable { mutableStateOf<String?>(null) }
    // Ticket 12: dictionary-only 词条详情 keyed by K, over the still-composed
    // search screen so Back restores its query and list position.
    var dictionaryLookupLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    var dictionaryLookupForm by rememberSaveable { mutableStateOf<String?>(null) }
    var dictionaryLookupDisplay by rememberSaveable { mutableStateOf<String?>(null) }
    var dataSheetOpen by rememberSaveable { mutableStateOf(false) }
    var vocabularyManagementOpen by rememberSaveable { mutableStateOf(false) }
    var vocabularyManagementStartWithImport by rememberSaveable { mutableStateOf(false) }
    var vocabularyManagementInitialLanguage by rememberSaveable { mutableStateOf("en") }
    var pronunciationLibraryOpen by rememberSaveable { mutableStateOf(false) }
    var pronunciationTasksOpen by rememberSaveable { mutableStateOf(false) }
    var pronunciationTasksInitialTab by rememberSaveable { mutableStateOf(PRONUNCIATION_TASKS_TAB_ISSUES) }
    var pronunciationPackImportOpen by rememberSaveable { mutableStateOf(false) }
    var pronunciationLibraryFocusLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    var pronunciationManagementLexemeId by rememberSaveable { mutableLongStateOf(-1L) }
    var pronunciationManagementLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    var pronunciationManagementForm by rememberSaveable { mutableStateOf<String?>(null) }
    var pronunciationManagementReading by rememberSaveable { mutableStateOf<String?>(null) }
    var pronunciationManagementDisplay by rememberSaveable { mutableStateOf<String?>(null) }
    var pronunciationManagementPickFiles by rememberSaveable { mutableStateOf(false) }
    var pronunciationAvailabilityEpoch by remember { mutableIntStateOf(0) }
    val packEnvironment = pronunciationPackEnvironment ?: remember(applicationContext) {
        AndroidPronunciationPackEnvironment(applicationContext)
    }
    val packRepository = remember(database, packEnvironment) {
        database?.let { db -> PronunciationPackRepository(db, packEnvironment) }
    }
    val personalPronunciationRepository = remember(database, packEnvironment, applicationContext) {
        database?.let { db ->
            PersonalPronunciationRepository(
                database = db,
                dao = db.pronunciationPackDao(),
                lexemeDao = db.lexemeDao(),
                environment = packEnvironment,
                context = applicationContext,
            )
        }
    }
    fun openLexemePronunciationManagement(
        owner: com.lyricautopsy.app.pronunciation.LexemePronunciationOwner,
        displayForm: String,
        requestAddFiles: Boolean,
    ) {
        pronunciationManagementLexemeId = owner.lexemeId
        pronunciationManagementLanguage = owner.language
        pronunciationManagementForm = owner.normalizedForm
        pronunciationManagementReading = owner.reading
        pronunciationManagementDisplay = displayForm
        pronunciationManagementPickFiles = requestAddFiles
    }
    fun notifyPronunciationAttachmentsChanged() {
        pronunciationAvailabilityEpoch++
    }
    fun closeLexemePronunciationManagement() {
        pronunciationManagementLexemeId = -1L
        pronunciationManagementLanguage = null
        pronunciationManagementForm = null
        pronunciationManagementReading = null
        pronunciationManagementDisplay = null
        pronunciationManagementPickFiles = false
        notifyPronunciationAttachmentsChanged()
    }
    val pronunciationManagementOwner =
        pronunciationManagementLanguage?.let { language ->
            pronunciationManagementForm?.let { form ->
                com.lyricautopsy.app.pronunciation.LexemePronunciationOwner(
                    lexemeId = pronunciationManagementLexemeId.coerceAtLeast(0L),
                    language = language,
                    normalizedForm = form,
                    reading = pronunciationManagementReading,
                )
            }
        }
    // Ticket 17: song cards hear the headword from the same installed library.
    // The source re-reads the recording rows and the private file on every tap,
    // and the player decodes one local file; nothing here reaches the network.
    // Ticket 18: the same instance hands the song over to the recording and
    // watches the song's own playback so speech never overlaps it.
    val lexemePronunciation = remember(database, packEnvironment, playbackController) {
        database?.let { db ->
            DefaultLexemePronunciation(
                source = RoomLexemePronunciationSource(
                    db.pronunciationPackDao(),
                    packEnvironment,
                    db.lexemeDao(),
                ),
                player = MediaPlayerLexemePronunciationPlayer(applicationContext),
                playback = playbackController,
            )
        }
    }
    val lexemePronunciationPreferences = remember(database) {
        database?.let { db ->
            RoomLexemePronunciationPreferences(
                database = db,
                pronunciationDao = db.pronunciationPackDao(),
                lexemeDao = db.lexemeDao(),
            )
        }
    }
    val pronunciationFlagRepository = remember(database) {
        database?.let { db ->
            com.lyricautopsy.app.pronunciation.RoomPronunciationFlagRepository(
                database = db,
                pronunciationDao = db.pronunciationPackDao(),
                lexemeDao = db.lexemeDao(),
            )
        }
    }
    val pendingPronunciationRepository: PendingPronunciationRepository? = remember(database) {
        database?.let { db -> RoomPendingPronunciationRepository(db) }
    }
    // Ticket 27: atomic binding of personal audio to one pending request.
    val pendingBindingRepository = remember(database, packEnvironment, applicationContext) {
        database?.let { db ->
            RoomPendingPronunciationBindingRepository(
                database = db,
                personalAudio = LexemeCreationPersonalAudio(
                    context = applicationContext,
                    environment = packEnvironment,
                ),
            )
        }
    }
    DisposableEffect(lexemePronunciation) {
        onDispose { lexemePronunciation?.release() }
    }
    LaunchedEffect(packRepository) {
        if (packRepository != null) {
            runCatching { packRepository.cleanupUnreferencedFiles() }
        }
    }
    // Ticket 15: opening 发音库 also finishes an interrupted replacement, so a
    // retired generation left behind by a killed process is reclaimed.
    LaunchedEffect(pronunciationLibraryOpen, packRepository) {
        if (pronunciationLibraryOpen && packRepository != null) {
            runCatching { packRepository.cleanupUnreferencedFiles() }
        }
    }
    var topBarMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    var diagnosticsTracks by remember { mutableStateOf<List<LibraryTrack>>(emptyList()) }
    var diagnosticMediaSources by remember {
        mutableStateOf<Map<Long, List<MediaSourceEntity>>>(emptyMap())
    }
    var reviewSessionFocused by rememberSaveable { mutableStateOf(false) }
    var importFlowFocused by rememberSaveable { mutableStateOf(false) }
    val destinationStateHolder = rememberSaveableStateHolder()
    val detailOpen = openTrack.trackId != 0L
    val managementOpen = managedTrack.trackId != 0L
    // Ticket 19: 歌词管理 opened over Song details stays an overlay while the
    // reader below keeps its main player, playhead and pending work alive; a
    // version switch then reaches the still-composed reader, which stops the
    // old preview/practice/audition/annotation work and repositions from the
    // current playback time. Opened from the library there is no reader below.
    val managementSource = lyricVersionManagementSource
    val managementVisible = managementOpen && managementSource != null
    val previewLanguagePacks = languagePackRepository ?: remember(database) {
        database?.let { db -> LanguagePackRepositoryImpl(db.languagePackDao()) }
    }
    val defaultReextractionPreviewSource = remember(database, previewLanguagePacks) {
        if (database != null && previewLanguagePacks != null) {
            RoomReextractionPreviewSource(database, previewLanguagePacks, LanguagePackRegistry())
        } else {
            null
        }
    }
    val previewSource = reextractionPreviewSource ?: defaultReextractionPreviewSource
    val reextractionPreviewOpen = reextractionPreviewTrackId != 0L && previewSource != null
    val focusedDestination = searchOpen || reviewSessionFocused || importFlowFocused
    val detailDataSource = lyricLineDataSource
    val appScope = applicationScope ?: rememberCoroutineScope()
    val latestOpenTrackId by rememberUpdatedState(openTrack.trackId)
    val latestManagementOpen by rememberUpdatedState(managementOpen)
    var detailRelinkTrackId by remember { mutableStateOf<Long?>(null) }
    var pendingDetailRelink by remember { mutableStateOf<Pair<com.lyricautopsy.app.library.TrackRelinkPreview, com.lyricautopsy.app.audioimport.AudioImportDraft>?>(null) }

    // Ticket 24: probe on reopen, foreground return and playback failure. The
    // repository probes outside Room and only writes for the same media row,
    // locator and recording revision, so a late result cannot replace a newer
    // binding.
    LaunchedEffect(trackImportRepository) {
        runCatching { trackImportRepository.refreshLibraryMediaHealth() }
    }
    LaunchedEffect(openTrack.trackId, trackImportRepository) {
        val trackId = openTrack.trackId
        if (trackId != 0L) {
            runCatching { trackImportRepository.refreshMediaHealth(trackId) }
        }
    }
    val foregroundLifecycleOwner = LocalLifecycleOwner.current
    var hasResumedOnce by remember { mutableStateOf(false) }
    DisposableEffect(foregroundLifecycleOwner, trackImportRepository, lexemePronunciation) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                // Ticket 18: headword speech is foreground-only, so backgrounding
                // the app or locking the screen ends it. The existing song policy
                // below is untouched.
                lexemePronunciation?.cancel()
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                if (!hasResumedOnce) {
                    hasResumedOnce = true
                } else {
                    appScope.launch {
                        val openId = latestOpenTrackId
                        runCatching {
                            if (openId != 0L && !latestManagementOpen) {
                                trackImportRepository.refreshMediaHealth(openId)
                            } else {
                                trackImportRepository.refreshLibraryMediaHealth()
                            }
                        }
                    }
                }
            }
        }
        foregroundLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { foregroundLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(playbackController, trackImportRepository) {
        playbackController?.state?.collect { state ->
            if (state is PlaybackState.Error && latestOpenTrackId == 0L) {
                runCatching { trackImportRepository.refreshLibraryMediaHealth() }
            }
        }
    }
    val detailRelinkLauncher = rememberLauncherForActivityResult(OpenAudioDocument()) { result ->
        val relinkTrackId = detailRelinkTrackId
        detailRelinkTrackId = null
        if (result == null || relinkTrackId == null) return@rememberLauncherForActivityResult
        appScope.launch {
            val candidateAttempt = withContext(Dispatchers.IO) {
                runCatching {
                    audioImportDraftFactory.createDraft(
                        uriString = result.uriString,
                        grant = UriGrantSnapshot(
                            hasReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
                            canPersistReadPermission =
                                result.intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0,
                        ),
                    )
                }
            }
            val candidate = candidateAttempt.getOrElse { exception ->
                unavailableMessage =
                    "重新关联失败：${exception.message ?: "无法检查所选音频"}"
                return@launch
            }
            val preview = runCatching { trackImportRepository.previewRelink(relinkTrackId, candidate) }.getOrElse { exception ->
                unavailableMessage = "重新关联失败：${exception.message ?: "未知错误"}"
                return@launch
            }
            if (preview == null) { unavailableMessage = "未找到需要更换音频的曲目。"; return@launch }
            if (preview.impact.requiresWarning) { pendingDetailRelink = preview to candidate; return@launch }
            val outcome = runCatching { trackImportRepository.confirmRelink(preview, candidate) }.getOrElse { exception ->
                unavailableMessage = "重新关联失败：${exception.message ?: "未知错误"}"
                return@launch
            }
            unavailableMessage = when (outcome) {
                is TrackRelinkResult.Success -> "已重新关联音频；歌词与学习数据保持不变。"
                is TrackRelinkResult.Rejected -> "重新关联失败：${outcome.reason}"
                TrackRelinkResult.TrackNotFound -> "未找到需要重新关联的曲目。"
            }
            if (outcome is TrackRelinkResult.Success) {
                playbackController?.pauseMain()
                playbackController?.stopPreview()
                practiceWaveformRepository.invalidate(candidate.uriString)
            }
        }
    }
    pendingDetailRelink?.let { (preview, candidate) ->
        com.lyricautopsy.app.library.RelinkWarningDialog(preview, onCancel = { pendingDetailRelink = null }, onConfirm = { pendingDetailRelink = null; appScope.launch {
                val outcome = runCatching { trackImportRepository.confirmRelink(preview, candidate) }.getOrElse {
                    unavailableMessage = "重新关联失败：${it.message ?: "未知错误"}"
                    return@launch
                }
                unavailableMessage = when (outcome) {
                    is TrackRelinkResult.Success -> "已重新关联音频；歌词与学习数据保持不变。"
                    is TrackRelinkResult.Rejected -> "重新关联失败：${outcome.reason}"
                    TrackRelinkResult.TrackNotFound -> "未找到需要更换音频的曲目。"
                }
                if (outcome is TrackRelinkResult.Success) {
                    playbackController?.pauseMain()
                    playbackController?.stopPreview()
                    practiceWaveformRepository.invalidate(candidate.uriString)
                }
            } })
    }
    // Search and review results intentionally carry only a local track ID.
    // Resolve the persisted song identity before enabling its Grammar Pack
    // export. The effect is keyed by the complete deep link and canceled when
    // another song or lyric anchor is opened.
    LaunchedEffect(openTrack, trackLibraryDataSource, trackImportRepository) {
        val selected = openTrack
        val source = trackLibraryDataSource
        if (selected.trackId == 0L ||
            (selected.externalUuid != null && selected.sourceFingerprint != null) ||
            source == null
        ) {
            return@LaunchedEffect
        }
        // Prefer the enriched import projection (which can recover legacy file
        // names), then fall back to the local track source used by search and
        // detail when these collaborators are supplied independently.
        val libraryTrack = trackImportRepository.library.first().firstOrNull {
            it.trackId == selected.trackId
        } ?: source.observeLibrary().first().firstOrNull {
            it.trackId == selected.trackId
        } ?: return@LaunchedEffect
        if (openTrack == selected) {
            openTrack = selected.copy(
                title = libraryTrack.title ?: selected.title,
                artist = libraryTrack.artist ?: selected.artist,
                trackDurationMs = libraryTrack.durationMs ?: selected.trackDurationMs,
                externalUuid = libraryTrack.externalUuid,
                sourceFingerprint = libraryTrack.sourceFingerprint,
                primaryLanguage = libraryTrack.primaryLanguage ?: selected.primaryLanguage,
            )
        }
    }
    // The library path observes the current pack by stable external identity.
    // An unresolved track gets the empty flow instead of a query that could
    // never match a pack.
    val grammarPackFlow: Flow<GrammarPackEntity?> = remember(openTrack.externalUuid, grammarPackDao) {
        val uuid = openTrack.externalUuid
        if (grammarPackDao != null && uuid != null) {
            grammarPackDao.observePack(uuid)
        } else {
            flowOf<GrammarPackEntity?>(null)
        }
    }

    // T14.10: the detail screen consumes the derived state, not the pack row.
    // Keyed by the open track so a new song gets a new flow; a missing source
    // leaves the screen on its default NONE.
    val grammarStateFlow: Flow<GrammarPackState> = remember(openTrack.trackId, grammarPackStateSource) {
        grammarPackStateSource?.observeState(openTrack.trackId)
            ?: flowOf(GrammarPackState.NONE)
    }

    // T15: the hint list is the pack's own rows marked with the learner's hidden
    // points — two read-only observables, no join across layers in SQL and no
    // query inside the screen. A hidden point is keyed by the track external
    // UUID, the same identity a pack is stored under, so hiding survives a
    // re-import; a song opened without that identity has no pack to show yet.
    val grammarHintsFlow: Flow<List<GrammarHintView>> = remember(
        openTrack.trackId,
        openTrack.externalUuid,
        grammarPackDao,
        userContentDao,
    ) {
        val packDao = grammarPackDao
        val contentDao = userContentDao
        val externalUuid = openTrack.externalUuid
        if (packDao == null || contentDao == null || externalUuid == null) {
            flowOf(emptyList())
        } else {
            combine(
                packDao.observeHintsForTrack(openTrack.trackId),
                contentDao.observeHiddenGrammarPointKeys(externalUuid),
            ) { rows, hiddenPointKeys ->
                val hidden = hiddenPointKeys.toSet()
                rows.map { row ->
                    GrammarHintView(
                        lineKey = row.lineKey,
                        lineOrder = row.lineOrder,
                        type = row.type,
                        quote = row.quote,
                        explanation = row.explanation,
                        pointKey = row.pointKey,
                        hidden = row.pointKey in hidden,
                    )
                }
            }
        }
    }
    // Ticket 10: one song-scoped read of track_lyric_state. The screen observes
    // only the boolean and the active-version identity; every per-line
    // exception stays in Compose memory inside the detail screen.
    val lyricStateFlow = remember(openTrack.trackId, trackLyricStateDao) {
        val dao = trackLyricStateDao
        if (dao != null && openTrack.trackId != 0L) {
            dao.observeState(openTrack.trackId)
        } else {
            flowOf<com.lyricautopsy.app.data.TrackLyricStateEntity?>(null)
        }
    }
    val showTranslationsFlow: Flow<Boolean> = remember(lyricStateFlow) {
        lyricStateFlow.map { it?.showTranslations ?: true }
    }
    val lyricState by lyricStateFlow.collectAsState(initial = null)
    val translationWriteScope = rememberCoroutineScope()
    val onSetShowTranslations: (Boolean) -> Unit = { show ->
        val dao = trackLyricStateDao
        val trackId = openTrack.trackId
        if (dao != null && trackId != 0L) {
            translationWriteScope.launch { dao.setShowTranslations(trackId, show) }
        }
    }
    // One controller for the song on screen; it writes only the override layer
    // (a hidden marker, through the repository's single writer) or, on an
    // explicit delete, the captured version's pack row plus that version's
    // markers in one transaction. The version always comes from the screen
    // that displayed the hint, never from a second active-version lookup.
    val grammarHintActions = remember(grammarPackDao, userContentRepository, database) {
        if (grammarPackDao != null && userContentRepository != null) {
            RoomGrammarHintControlActions(grammarPackDao, userContentRepository, database)
        } else {
            null
        }
    }
    val grammarHintScope = rememberCoroutineScope()
    // A failure is stated instead of swallowed: a hint that looks hidden but is
    // not (or the reverse) would be worse than a visible one-line notice.
    val onToggleGrammarHintHidden: (GrammarHintView, String?) -> Unit = { hint, versionUuid ->
        val actions = grammarHintActions
        val capturedVersion = versionUuid?.takeIf { it.isNotBlank() }
        when {
            actions == null -> Unit
            capturedVersion == null -> unavailableMessage =
                "无法保存语法提示状态：歌词版本尚未就绪"
            else -> grammarHintScope.launch {
                runCatching {
                    actions.setHidden(
                        trackId = openTrack.trackId,
                        versionUuid = capturedVersion,
                        lineKey = hint.lineKey,
                        pointKey = hint.pointKey,
                        hidden = !hint.hidden,
                    )
                }.onFailure {
                    unavailableMessage =
                        "无法保存语法提示状态：${it.message ?: "本机数据不可用"}"
                }
            }
        }
    }
    val onDeleteGrammarPack: (String?) -> Unit = { versionUuid ->
        val actions = grammarHintActions
        val capturedVersion = versionUuid?.takeIf { it.isNotBlank() }
        when {
            actions == null -> Unit
            capturedVersion == null -> unavailableMessage =
                "无法删除语法提示：歌词版本尚未就绪"
            else -> grammarHintScope.launch {
                runCatching {
                    actions.deletePack(openTrack.trackId, capturedVersion)
                }.onFailure {
                    unavailableMessage =
                        "无法删除语法提示：${it.message ?: "本机数据不可用"}"
                }
            }
        }
    }

    // T11.1 prerequisite: one idempotent whole-library pass per app start.
    // `remember` guards against a second trigger from recomposition; a trigger
    // after a configuration change is acceptable because the pass is idempotent
    // and now runs off the main thread. Not rememberSaveable: a process
    // recreation needs the backfill to run again.
    var backfillMessage by rememberSaveable { mutableStateOf<String?>(null) }
    val backfillStarted = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (backfillStarted.value) return@LaunchedEffect
        backfillStarted.value = true
        val backfill = libraryLexemeBackfill ?: return@LaunchedEffect
        backfillMessage = withContext(Dispatchers.Default) {
            backfillStatusMessage(backfill.backfillAll())
        }
    }

    fun closeDetail() {
        reextractionPreviewTrackId = 0L
        reextractionPreviewVersionUuid = null
        openTrack = TrackDetailIdentity(trackId = 0L)
    }

    fun closeReextractionPreview() {
        reextractionPreviewTrackId = 0L
        reextractionPreviewVersionUuid = null
    }

    // T12 "回到歌词": open the exact song/line the review context came from.
    // Without a lyric data source the reason is stated instead of failing
    // silently. The review session itself is untouched by this navigation.
    fun openReviewLine(context: ReviewLexemeContext) {
        if (detailDataSource == null) {
            unavailableMessage =
                "无法打开逐句浏览：歌词数据层不可用，请重新导入该歌曲后重试。"
            return
        }
        unavailableMessage = null
        // Only the line is pinned here. Passing the lexeme as well would flip
        // the detail into `MODE_LEXEMES` (TrackDetailUi: a lexeme deep link wins
        // over the line one) and land on a card view instead of the lyric line
        // "回到歌词" promises.
        openTrack = TrackDetailIdentity(
            trackId = context.trackId,
            title = context.trackTitle,
            initialLineId = context.lyricLineId,
        )
    }

    // Review Event write (T11.6): the confirmed result is persisted off the
    // click, never throwing into the UI. A failure only shows a one-line notice
    // and the session keeps going; a later successful write or the start of a
    // new round clears it. `remember`, not rememberSaveable: a stale error must
    // not be resurrected after a process recreation.
    var reviewEventError by remember { mutableStateOf<String?>(null) }
    // Prefer the application scope so a rotation between the click and the
    // write cannot cancel it after the session already advanced; the fallback
    // keeps previews/tests, which pass no scope, usable.
    val reviewEventScope = applicationScope ?: rememberCoroutineScope()
    val onReviewFinalResult: (ReviewFinalResult) -> Unit = { result ->
        val writer = reviewEventWriter
        if (writer != null) {
            reviewEventScope.launch {
                reviewEventError = recordReviewEventOrNull(writer, result)
            }
        }
    }

    val reviewNotices = buildList {
        reviewEventError?.let {
            add(ReviewNotice(it, REVIEW_EVENT_WRITE_ERROR_TEST_TAG))
        }
        unavailableMessage?.let {
            add(
                ReviewNotice(
                    message = it,
                    testTag = "track_detail_unavailable",
                    onDismiss = { unavailableMessage = null },
                ),
            )
        }
    }

    val lookupDao = database?.lexemeDao()
    // Ticket 06: reactive imported-dictionary fallback for Song cards and
    // revealed review answers; built-in columns and Occurrences stay untouched.
    val importedFieldsLookup: ImportedFieldsLookup? = remember(lookupDao) {
        lookupDao?.let { RoomImportedFieldsLookup(it) }
    }
    val vocabularyDictionaryRepository = remember(database) {
        database?.let { RoomVocabularyDictionaryImportRepository(it) }
    }
    // Ticket 08: group-only membership import and explicit group clearing.
    val vocabularyMembershipRepository = remember(database) {
        database?.let { RoomVocabularyMembershipRepository(it) }
    }
    // Ticket 09: combined dictionary + membership confirmation in one transaction.
    val vocabularyCombinedImportRepository = remember(database) {
        database?.let { RoomVocabularyCombinedImportRepository(it) }
    }
    // Ticket 13: one shared scope editor repository over the same Room database.
    val learningScopeRepository: LearningScopeRepository? = remember(database) {
        database?.let { RoomLearningScopeRepository(it) }
    }
    // Ticket 14: per-Lexeme study preference exception + effective reason.
    val studyPreferenceRepository: StudyPreferenceRepository? = remember(database) {
        database?.let { RoomStudyPreferenceRepository(it) }
    }
    // Ticket 15: one shared study projection for reader markers, scope summary
    // and Lexeme-tab status.
    val studyEligibilityRepository: StudyEligibilityRepository? = remember(database) {
        database?.let { RoomStudyEligibilityRepository(it) }
    }
    // Ticket 04: explicit creation and recall-cue writes over the same database.
    val lexemeLibraryRepository: com.lyricautopsy.app.library.LexemeLibraryRepository? =
        remember(database, packEnvironment, applicationContext) {
            database?.let { db ->
                com.lyricautopsy.app.library.RoomLexemeLibraryRepository(
                    database = db,
                    personalAudio = com.lyricautopsy.app.library.LexemeCreationPersonalAudio(
                        context = applicationContext,
                        environment = packEnvironment,
                    ),
                )
            }
        }
    // Ticket 08: occurrence reassignment and separate future-recognition default.
    val occurrenceReassignmentRepository: OccurrenceReassignmentRepository? =
        remember(database) {
            database?.let { RoomOccurrenceReassignmentRepository(it) }
        }
    // Ticket 09: safe deletion of learner-created lexemes over Room + managed files.
    val lexemeDeletionRepository: com.lyricautopsy.app.lexicon.LexemeDeletionRepository? =
        remember(database, packEnvironment) {
            database?.let { db ->
                com.lyricautopsy.app.lexicon.RoomLexemeDeletionRepository(
                    database = db,
                    managedFileRoot = runCatching { packEnvironment.pronunciationRoot() }.getOrNull(),
                )
            }
        }
    var lookupId by rememberSaveable { mutableStateOf<Long?>(null) }
    var lookupOccurrenceId by rememberSaveable { mutableStateOf<Long?>(null) }
    fun openSearchResult(result: SearchResult) {
        if (lookupDao != null && result.lexemeId != null) {
            lookupId = result.lexemeId
            lookupOccurrenceId = null
            return
        }
        when (val target = searchOpenTarget(result)) {
            is SearchOpenTarget.DictionaryEntry -> {
                // A dictionary-only head has no learning record and no Song to
                // open; show the read-only 词条详情 keyed by K and write nothing.
                searchNotice = null
                if (lookupDao == null) {
                    searchNotice = SEARCH_NO_CURRENT_CONTEXT_MESSAGE
                } else {
                    dictionaryLookupLanguage = target.language
                    dictionaryLookupForm = target.normalizedForm
                    dictionaryLookupDisplay = target.displayForm
                }
            }
            SearchOpenTarget.NoCurrentContext -> {
                // A global headword/note/tag can outlive its last active lyric
                // example. There is no Song to land on, so stay in search and
                // explain the safe no-op instead of opening Song id 0.
                searchNotice = SEARCH_NO_CURRENT_CONTEXT_MESSAGE
            }
            is SearchOpenTarget.TrackContext -> {
                searchNotice = null
                searchOpen = false
                if (detailDataSource == null) {
                    // Same explicit, user-facing reason as the library entry point.
                    unavailableMessage =
                        "无法打开逐句浏览：歌词数据层不可用，请重新导入该歌曲后重试。"
                    return
                }
                unavailableMessage = null
                openTrack = TrackDetailIdentity(
                    trackId = target.trackId,
                    title = target.title,
                    initialLineId = target.initialLineId,
                    initialLexemeId = target.initialLexemeId,
                )
            }
        }
    }

    // Ticket 06: the media notification's tap opens that song with that line
    // selected. Any overlay that would cover the reader closes first, and the
    // request is consumed once so a later launch does not reopen the passage.
    // The reader resolves the title/artist/version identity from the library
    // through the existing deep-link effect, exactly like search and review.
    LaunchedEffect(playbackEntryRequest) {
        val request = playbackEntryRequest ?: return@LaunchedEffect
        onPlaybackEntryConsumed()
        if (detailDataSource == null) {
            unavailableMessage =
                "无法打开逐句浏览：歌词数据层不可用，请重新导入该歌曲后重试。"
            return@LaunchedEffect
        }
        unavailableMessage = null
        searchOpen = false
        searchNotice = null
        lookupId = null
        lookupOccurrenceId = null
        dictionaryLookupLanguage = null
        dictionaryLookupForm = null
        dictionaryLookupDisplay = null
        dataSheetOpen = false
        vocabularyManagementOpen = false
        vocabularyManagementStartWithImport = false
        pronunciationLibraryOpen = false
        pronunciationPackImportOpen = false
        managedTrack = TrackDetailIdentity(trackId = 0L)
        reextractionPreviewTrackId = 0L
        reextractionPreviewVersionUuid = null
        openTrack = TrackDetailIdentity(
            trackId = request.trackId,
            initialLineId = request.lineId,
        )
    }

    BackHandler(enabled = dataSheetOpen) { dataSheetOpen = false }
    BackHandler(enabled = vocabularyManagementOpen) { vocabularyManagementOpen = false }
    BackHandler(enabled = searchOpen) {
        searchNotice = null
        dictionaryLookupLanguage = null
        dictionaryLookupForm = null
        dictionaryLookupDisplay = null
        searchOpen = false
    }
    // Ticket 23: system back closes 发音库 / import over search and notifies
    // visible speakers about pack availability changes.
    BackHandler(enabled = pronunciationLibraryOpen) {
        pronunciationLibraryOpen = false
        pronunciationPackImportOpen = false
        notifyPronunciationAttachmentsChanged()
    }
    BackHandler(enabled = pronunciationPackImportOpen) {
        pronunciationPackImportOpen = false
        notifyPronunciationAttachmentsChanged()
    }
    // System back leaves the detail screen instead of finishing the activity.
    BackHandler(enabled = detailOpen && !searchOpen) { closeDetail() }
    // Ticket 18: system back closes 歌词管理 (a dialog inside handles its own
    // Back first) and returns to Song details or the library.
    BackHandler(enabled = managementOpen && !searchOpen) {
        managedTrack = TrackDetailIdentity(trackId = 0L)
    }
    // Ticket 19: system back cancels the read-only preview first.
    BackHandler(enabled = reextractionPreviewOpen && !searchOpen) {
        closeReextractionPreview()
    }
    BackHandler(enabled = pronunciationManagementOwner != null) {
        closeLexemePronunciationManagement()
    }

    CompositionLocalProvider(
        LocalPronunciationAvailabilityEpoch provides pronunciationAvailabilityEpoch,
    ) {
    Scaffold(
        topBar = {
            if (!reviewSessionFocused && !importFlowFocused &&
                ((!detailOpen && !managementOpen) || searchOpen)
            ) {
                TopAppBar(
                    title = {
                        Text(
                            text = if (searchOpen) "搜索" else selectedDestination.label,
                            modifier = Modifier
                                .testTag(
                                    when {
                                        searchOpen -> "search_title"
                                        selectedDestination == PrimaryDestination.GlobalReview -> "review_home_title"
                                        else -> "main_screen_title"
                                    },
                                )
                                .semantics { heading() },
                        )
                    },
                    actions = {
                        if (searchOpen) {
                            TextButton(
                                onClick = {
                                    searchNotice = null
                                    searchOpen = false
                                },
                                modifier = Modifier.testTag("search_back"),
                            ) { Text("返回") }
                        } else {
                            TextButton(
                                onClick = {
                                    if (searchRepository == null) {
                                        unavailableMessage = "无法打开搜索：本机搜索数据层不可用。"
                                    } else {
                                        closeDetail()
                                        unavailableMessage = null
                                        searchNotice = null
                                        searchOpen = true
                                    }
                                },
                                modifier = Modifier.testTag("open_search"),
                            ) {
                                Text("搜索")
                            }
                            BoxTopBarOverflow(
                                expanded = topBarMenuExpanded,
                                onExpandedChange = { topBarMenuExpanded = it },
                                onOpenData = {
                                    topBarMenuExpanded = false
                                    diagnosticsExpanded = false
                                    dataSheetOpen = true
                                },
                                onOpenVocabulary = {
                                    topBarMenuExpanded = false
                                    vocabularyManagementStartWithImport = false
                                    vocabularyManagementInitialLanguage = "en"
                                    vocabularyManagementOpen = true
                                },
                                onOpenPronunciationLibrary = {
                                    topBarMenuExpanded = false
                                    pronunciationPackImportOpen = false
                                    pronunciationLibraryOpen = true
                                },
                                onOpenPronunciationTasks = {
                                    topBarMenuExpanded = false
                                    pronunciationTasksInitialTab = PRONUNCIATION_TASKS_TAB_ISSUES
                                    pronunciationTasksOpen = true
                                },
                            )
                        }
                    },
                    modifier = Modifier.testTag("main_top_bar"),
                )
            }
        },
        bottomBar = {
            if (!focusedDestination && !managementOpen && !reextractionPreviewOpen) {
                NavigationBar(modifier = Modifier.testTag("primary_navigation")) {
                    PrimaryDestination.entries.forEach { destination ->
                        NavigationBarItem(
                            selected = selectedDestination == destination,
                            onClick = {
                                // Switching a bottom tab leaves both overlay and detail.
                                closeDetail()
                                searchNotice = null
                                searchOpen = false
                                selectedDestination = destination
                            },
                            icon = {
                                Text(
                                    text = if (destination == PrimaryDestination.SongLearning) "♫" else "▤",
                                    modifier = Modifier
                                        .clearAndSetSemantics {}
                                        .testTag("destination_icon_${destination.name}"),
                                )
                            },
                            label = { Text(destination.label) },
                            modifier = Modifier.testTag("destination_${destination.name}"),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (searchOpen) {
                            Modifier
                                .clearAndSetSemantics {}
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, placeable.height) {}
                                }
                        } else {
                            Modifier
                        },
                    ),
            ) {
            val message = unavailableMessage
            if (!searchOpen && !reviewSessionFocused && !detailOpen && !managementOpen && message != null) {
                StatusNotice(
                    message = message,
                    testTag = "track_detail_unavailable",
                    onDismiss = { unavailableMessage = null },
                )
            }
            if (!searchOpen && !reviewSessionFocused && !detailOpen && !managementOpen) {
                StatusNotice(backfillMessage, "lexeme_backfill_status")
                StatusNotice(reviewEventError, REVIEW_EVENT_WRITE_ERROR_TEST_TAG)
            }
            if (detailOpen && detailDataSource != null) {
                // Ticket 19 · S4.09 · Stories 27–28, 43–44: the reader stays
                // composed under 歌词管理. Its composables keep observing one
                // active-version snapshot, so a committed switch clears stale
                // selection, reveals, previews, practice, auditions and
                // annotation work and repositions highlighting from the live
                // playhead, while the main player is never released or rebuilt.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (managementVisible || reextractionPreviewOpen) {
                                    Modifier.clearAndSetSemantics {}
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        TrackDetailScreen(
                            track = openTrack,
                            onLookup = if (lookupDao != null) {
                                { target ->
                                    lookupId = target.lexemeId
                                    lookupOccurrenceId = target.occurrenceId
                                }
                            } else null,
                            lyricLineDataSource = detailDataSource,
                            onBack = { closeDetail() },
                            mediaSourceDataSource = trackMediaSourceDataSource,
                            playback = playbackController,
                            // Ticket 05: background continuation only while the
                            // media notification and session service exist.
                            backgroundPlaybackAvailable = {
                                BackgroundPlaybackAvailability.canContinue(applicationContext)
                            },
                            practiceClipDao = practiceClipDao,
                            // Ticket 14: apply revalidates owner, active
                            // version, live lines and recording revision in
                            // one Room transaction.
                            externalAnnotationApplyGuard = remember(database) {
                                database?.let { RoomExternalAnnotationApplyGuard(it) }
                            },
                            // Ticket 10: only this Song's state row is read and written.
                            showTranslationsFlow = showTranslationsFlow,
                            onSetShowTranslations = onSetShowTranslations,
                            activeVersionUuid = lyricState?.activeVersionUuid,
                            // Ticket 18: reach 歌词管理 from Song details → ⋮.
                            importedFieldsLookup = importedFieldsLookup,
                            scopeRepository = learningScopeRepository,
                            studyEligibilityRepository = studyEligibilityRepository,
                            // Ticket 17: a card speaker plays the installed local
                            // recording; 暂无发音 routes to the same 发音库 surface
                            // until personal import lands there.
                            lexemePronunciation = lexemePronunciation,
                            lexemePronunciationPreferences = lexemePronunciationPreferences,
                            onOpenPersonalPronunciationImport = { owner, displayForm ->
                                openLexemePronunciationManagement(owner, displayForm, requestAddFiles = true)
                            },
                            onOpenPronunciationManagement = { owner, displayForm ->
                                openLexemePronunciationManagement(owner, displayForm, requestAddFiles = false)
                            },
                            onOpenPronunciationLibrary = { language ->
                                pronunciationLibraryFocusLanguage = language
                                pronunciationLibraryOpen = true
                            },
                            onOpenLyricManagement = {
                                if (lyricVersionManagementSource == null) {
                                    unavailableMessage = "无法打开歌词管理：歌词数据层不可用。"
                                } else {
                                    unavailableMessage = null
                                    managedTrack = openTrack
                                }
                            },
                            onOpenReextractionPreview = { activeVersion ->
                                if (previewSource == null) {
                                    unavailableMessage = "无法打开重新提取预览：本机数据层不可用。"
                                } else {
                                    unavailableMessage = null
                                    reextractionPreviewTrackId = openTrack.trackId
                                    reextractionPreviewVersionUuid = activeVersion
                                }
                            },
                            // Ticket 10/24: the unavailable state's direct recovery opens
                            // the audio picker without leaving Song details. Every saved
                            // clip and lyric version stays untouched.
                            practiceWaveformRepository = practiceWaveformRepository,
                            onRelinkAudio = {
                                detailRelinkTrackId = openTrack.trackId
                                detailRelinkLauncher.launch(AudioImportMimeTypes.ACCEPTED.toTypedArray())
                            },
                            onPlaybackFailure = {
                                val failedTrackId = openTrack.trackId
                                appScope.launch {
                                    runCatching { trackImportRepository.refreshMediaHealth(failedTrackId) }
                                }
                            },
                            lexemeDataSource = lexemeDataSource,
                            lexemeExtraction = lexemeExtractionService,
                            userContentRepository = userContentRepository,
                            lexemeLibraryRepository = lexemeLibraryRepository,
                            onPersonalAudioAttached = ::notifyPronunciationAttachmentsChanged,
                            occurrenceReassignmentRepository = occurrenceReassignmentRepository,
                            grammarPackFlow = grammarPackFlow,
                            grammarStateFlow = grammarStateFlow,
                            grammarHintsFlow = grammarHintsFlow,
                            onToggleGrammarHintHidden = onToggleGrammarHintHidden,
                            onDeleteGrammarPack = onDeleteGrammarPack,
                            interopExportSource = interopExportSource,
                            grammarPackSink = grammarPackSink,
                            pendingPronunciationRepository = pendingPronunciationRepository,
                            onOpenPronunciationTasks = {
                                pronunciationTasksInitialTab = PRONUNCIATION_TASKS_TAB_PENDING
                                pronunciationTasksOpen = true
                            },
                            statusContent = {
                                StatusNotice(reviewEventError, REVIEW_EVENT_WRITE_ERROR_TEST_TAG)
                                unavailableMessage?.let { message ->
                                    StatusNotice(
                                        message = message,
                                        testTag = "track_detail_unavailable",
                                        onDismiss = { unavailableMessage = null },
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                        )
                    }
                    if (managementVisible) {
                        LyricVersionManagementScreen(
                            source = managementSource,
                            trackId = managedTrack.trackId,
                            trackTitle = managedTrack.title,
                            onBack = { managedTrack = TrackDetailIdentity(trackId = 0L) },
                            lrcImportInteractor = lrcImportInteractor,
                            importRoutePreferencesStore = importRoutePreferencesStore,
                            lyricImportPreferencesStore = lyricImportPreferencesStore,
                            onVersionActivated = { activatedTrackId, versionUuid ->
                                // Ticket 20/02: only outstanding first-pass work
                                // for the activated version is consumed after the
                                // add/switch transaction commits. Switching to an
                                // existing version with no pending row does nothing.
                                lexemeExtractionService?.let { extraction ->
                                    appScope.launch {
                                        runCatching {
                                            extraction.finishInitialPass(activatedTrackId, versionUuid)
                                        }
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .pointerInput(Unit) {
                                    // Claim every touch over the covered reader
                                    // so nothing behind the overlay can be tapped
                                    // or scrolled while 歌词管理 is open.
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent()
                                        }
                                    }
                                }
                                .testTag("lyric_management_overlay"),
                        )
                    }
                    if (reextractionPreviewTrackId != 0L && previewSource != null) {
                        ReextractionPreviewScreen(
                            source = previewSource,
                            trackId = reextractionPreviewTrackId,
                            expectedVersionUuid = reextractionPreviewVersionUuid,
                            currentActiveVersionUuid = lyricState?.activeVersionUuid,
                            onBack = ::closeReextractionPreview,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                                .pointerInput(Unit) {
                                    // Claim every touch over the covered reader
                                    // while the read-only preview is open.
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent()
                                        }
                                    }
                                }
                                .testTag("reextraction_preview_overlay"),
                        )
                    }
                }
            } else if (managementVisible) {
                // Ticket 18/19/20 · S4.02–04, S4.07, S4.09–10: version list,
                // rename, switch and add-version, opened from the library row
                // overflow. Reader, title bar and library rows show no version
                // labels.
                LyricVersionManagementScreen(
                    source = managementSource,
                    trackId = managedTrack.trackId,
                    trackTitle = managedTrack.title,
                    onBack = { managedTrack = TrackDetailIdentity(trackId = 0L) },
                    lrcImportInteractor = lrcImportInteractor,
                    importRoutePreferencesStore = importRoutePreferencesStore,
                    lyricImportPreferencesStore = lyricImportPreferencesStore,
                    onVersionActivated = { activatedTrackId, versionUuid ->
                        lexemeExtractionService?.let { extraction ->
                            appScope.launch {
                                runCatching {
                                    extraction.finishInitialPass(activatedTrackId, versionUuid)
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                )
            } else {
                destinationStateHolder.SaveableStateProvider(
                    key = "destination-${selectedDestination.name}",
                ) {
                    DestinationScreen(
                        destination = selectedDestination,
                        contentProvider = contentProvider,
                        audioImportDraftFactory = audioImportDraftFactory,
                        lrcImportInteractor = lrcImportInteractor,
                        trackImporter = trackImporter,
                        trackImportRepository = trackImportRepository,
                        languagePackRepository = languagePackRepository,
                        reviewRepository = reviewRepository,
                        reviewNotices = reviewNotices,
                        onFinalResult = onReviewFinalResult,
                        onReviewRoundStart = { reviewEventError = null },
                        // T12: the review detail reuses the same read-only seams as
                        // the song screen, and "回到歌词" deep-links to that line.
                        reviewUserContentRepository = userContentRepository,
                        importedFieldsLookup = importedFieldsLookup,
                        reviewMediaSourceDataSource = trackMediaSourceDataSource,
                        reviewPlayback = playbackController,
                        practiceClipDao = practiceClipDao,
                        practiceWaveformRepository = practiceWaveformRepository,
                        // Ticket 22 / P20: a relink supersedes the decode that
                        // is still running for the old bytes.
                        onAudioRelinked = { uri ->
                            playbackController?.pauseMain()
                            playbackController?.stopPreview()
                            practiceWaveformRepository.invalidate(uri)
                        },
                        onOpenReviewLyricLine = { context -> openReviewLine(context) },
                        onOpenReviewGrammarPack = {
                            unavailableMessage = "语法提示尚未生成：请稍后导入 Grammar Pack。"
                        },
                        onReviewSessionFocused = { reviewSessionFocused = it },
                        onImportFlowFocusChanged = { importFlowFocused = it },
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
                                    // The library row is the only entry point that
                                    // carries the stable identity a Grammar Pack
                                    // request needs (external UUID + fingerprint).
                                    externalUuid = track.externalUuid,
                                    sourceFingerprint = track.sourceFingerprint,
                                    primaryLanguage = track.primaryLanguage,
                                )
                            }
                        },
                        onOpenLyricManagement = { track ->
                            if (lyricVersionManagementSource == null) {
                                unavailableMessage = "无法打开歌词管理：歌词数据层不可用。"
                            } else {
                                unavailableMessage = null
                                managedTrack = TrackDetailIdentity(
                                    trackId = track.trackId,
                                    title = track.title,
                                    artist = track.artist,
                                    trackDurationMs = track.durationMs,
                                    externalUuid = track.externalUuid,
                                    sourceFingerprint = track.sourceFingerprint,
                                    primaryLanguage = track.primaryLanguage,
                                )
                            }
                        },
                        grammarPackStateSource = grammarPackStateSource,
                        importRoutePreferencesStore = importRoutePreferencesStore,
                        lyricImportPreferencesStore = lyricImportPreferencesStore,
                        scopeRepository = learningScopeRepository,
                        reviewLexemeDao = lookupDao,
                        reviewLexemeLibraryRepository = lexemeLibraryRepository,
                        lexemePronunciation = lexemePronunciation,
                        lexemePronunciationPreferences = lexemePronunciationPreferences,
                        onOpenPersonalPronunciationImport = { owner, displayForm ->
                            openLexemePronunciationManagement(owner, displayForm, requestAddFiles = true)
                        },
                        onOpenPronunciationManagement = { owner, displayForm ->
                            openLexemePronunciationManagement(owner, displayForm, requestAddFiles = false)
                        },
                        onOpenPronunciationLibrary = { language ->
                            pronunciationLibraryFocusLanguage = language
                            pronunciationLibraryOpen = true
                        },
                        onPersonalAudioAttached = ::notifyPronunciationAttachmentsChanged,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                    )
                }
            }
            }
            if (searchOpen && searchRepository != null) {
                SearchScreen(
                    repository = searchRepository,
                    onOpenResult = { result -> openSearchResult(result) },
                    onBack = {
                        searchNotice = null
                        dictionaryLookupLanguage = null
                        dictionaryLookupForm = null
                        dictionaryLookupDisplay = null
                        searchOpen = false
                    },
                    showHeader = false,
                    library = trackImportRepository.library,
                    notice = searchNotice,
                    onQueryChanged = { searchNotice = null },
                    lexemePronunciation = lexemePronunciation,
                    lexemePronunciationPreferences = lexemePronunciationPreferences,
                    pronunciationFlagRepository = pronunciationFlagRepository,
                    onOpenPersonalPronunciationImport = { owner, displayForm ->
                        openLexemePronunciationManagement(owner, displayForm, requestAddFiles = true)
                    },
                    onOpenPronunciationManagement = { owner, displayForm ->
                        openLexemePronunciationManagement(owner, displayForm, requestAddFiles = false)
                    },
                    onOpenPronunciationLibrary = { language ->
                        pronunciationLibraryFocusLanguage = language
                        pronunciationLibraryOpen = true
                    },
                    detachedPronunciationResolver = database?.let { db ->
                        remember(db, lexemeLibraryRepository) {
                            db.let {
                                com.lyricautopsy.app.pronunciation.RoomDetachedPronunciationResolutionRepository(
                                    database = it,
                                    lexemeLibraryRepository = lexemeLibraryRepository
                                        ?: com.lyricautopsy.app.library.RoomLexemeLibraryRepository(it),
                                )
                            }
                        }
                    },
                    lexemeLibraryRepository = lexemeLibraryRepository,
                    modifier = Modifier
                        .fillMaxSize(),
                )
            }
        }
    }

    lookupId?.let { id ->
        if (lookupDao != null) {
            com.lyricautopsy.app.library.LexemeLookup(
                id = id,
                initialOccurrenceId = lookupOccurrenceId,
                dao = lookupDao,
                lyrics = detailDataSource,
                media = trackMediaSourceDataSource,
                playback = playbackController,
                userContentRepository = userContentRepository,
                studyRepository = studyPreferenceRepository,
                lexemeLibraryRepository = lexemeLibraryRepository,
                lexemeDeletionRepository = lexemeDeletionRepository,
                onOpenLexeme = { createdId ->
                    lookupId = createdId
                    lookupOccurrenceId = null
                },
                onOpenPronunciationLibrary = { language ->
                    pronunciationLibraryFocusLanguage = language
                    pronunciationLibraryOpen = true
                },
                lexemePronunciation = lexemePronunciation,
                lexemePronunciationPreferences = lexemePronunciationPreferences,
                pronunciationFlagRepository = pronunciationFlagRepository,
                onOpenPronunciationManagement = { owner, displayForm ->
                    openLexemePronunciationManagement(owner, displayForm, requestAddFiles = false)
                },
                onOpenPersonalPronunciationImport = { owner, displayForm ->
                    openLexemePronunciationManagement(owner, displayForm, requestAddFiles = true)
                },
                onPersonalAudioAttached = ::notifyPronunciationAttachmentsChanged,
                close = {
                    lookupId = null
                    lookupOccurrenceId = null
                },
            )
        }
    }

    val dictionaryLanguage = dictionaryLookupLanguage
    val dictionaryForm = dictionaryLookupForm
    if (dictionaryLanguage != null && dictionaryForm != null && lookupDao != null) {
        com.lyricautopsy.app.library.LexemeLookup(
            language = dictionaryLanguage,
            normalizedForm = dictionaryForm,
            displayForm = dictionaryLookupDisplay ?: dictionaryForm,
            dao = lookupDao,
            onBack = {
                dictionaryLookupLanguage = null
                dictionaryLookupForm = null
                dictionaryLookupDisplay = null
            },
            lexemeLibraryRepository = lexemeLibraryRepository,
            onOpenLexeme = { createdId ->
                dictionaryLookupLanguage = null
                dictionaryLookupForm = null
                dictionaryLookupDisplay = null
                lookupOccurrenceId = null
                lookupId = createdId
            },
            lexemePronunciation = lexemePronunciation,
            pronunciationFlagRepository = pronunciationFlagRepository,
            onOpenPronunciationLibrary = { language ->
                pronunciationLibraryFocusLanguage = language
                pronunciationLibraryOpen = true
            },
            onOpenPronunciationManagement = { owner, displayForm ->
                openLexemePronunciationManagement(owner, displayForm, requestAddFiles = false)
            },
            onOpenPersonalPronunciationImport = { owner, displayForm ->
                openLexemePronunciationManagement(owner, displayForm, requestAddFiles = true)
            },
            onPersonalAudioAttached = ::notifyPronunciationAttachmentsChanged,
        )
    }

    if (dataSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { dataSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            modifier = Modifier.testTag("data_and_backup_sheet"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "数据与备份",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.semantics { heading() },
                    )
                    TextButton(
                        onClick = { dataSheetOpen = false },
                        modifier = Modifier.testTag("data_sheet_close"),
                    ) { Text("关闭") }
                }
                Spacer(Modifier.height(12.dp))
                Text("完整备份", style = MaterialTheme.typography.titleMedium)
                MigrationExportControls(
                    controller = migrationExportController,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text("迁移至新设备", style = MaterialTheme.typography.titleMedium)
                MigrationImportControls(
                    controller = migrationImportController,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                TextButton(
                    onClick = { diagnosticsExpanded = !diagnosticsExpanded },
                    modifier = Modifier.testTag("data_diagnostics_toggle"),
                ) { Text(if (diagnosticsExpanded) "收起诊断信息" else "诊断信息") }
                if (diagnosticsExpanded) {
                    DataDiagnosticsDisclosure(diagnosticsTracks, diagnosticMediaSources)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (vocabularyManagementOpen) {
        VocabularyManagementScreen(
            dao = database?.vocabularyDao(),
            onBack = {
                vocabularyManagementOpen = false
                vocabularyManagementStartWithImport = false
            },
            vocabularyImportInteractor = vocabularyImportInteractor,
            dictionaryImportRepository = vocabularyDictionaryRepository,
            membershipRepository = vocabularyMembershipRepository,
            combinedImportRepository = vocabularyCombinedImportRepository,
            importRoutePreferencesStore = importRoutePreferencesStore,
            scopeRepository = learningScopeRepository,
            reextractionPreviewSource = previewSource,
            initialLanguage = vocabularyManagementInitialLanguage,
            startWithImport = vocabularyManagementStartWithImport,
            lexemeLibraryRepository = lexemeLibraryRepository,
            onOpenLexeme = { id ->
                vocabularyManagementOpen = false
                vocabularyManagementStartWithImport = false
                lookupOccurrenceId = null
                lookupId = id
            },
            onPersonalAudioAttached = ::notifyPronunciationAttachmentsChanged,
        )
    }

    val managementOwner = pronunciationManagementOwner
    val managementRepo = personalPronunciationRepository
    if (managementOwner != null && managementRepo != null) {
        // Full-screen Dialog so management stays above LexemeLookup/search Dialogs.
        Dialog(
            onDismissRequest = { closeLexemePronunciationManagement() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
                LexemePronunciationManagementScreen(
                    owner = managementOwner,
                    displayForm = pronunciationManagementDisplay ?: managementOwner.normalizedForm,
                    effectiveReading = pronunciationManagementReading,
                    repository = managementRepo,
                    pronunciation = lexemePronunciation,
                    preferences = lexemePronunciationPreferences,
                    resolveDisplayName = { uri -> packEnvironment.resolveDisplayName(uri) },
                    onOpenPronunciationLibrary = { language ->
                        pronunciationLibraryFocusLanguage = language
                        pronunciationLibraryOpen = true
                    },
                    onBack = { closeLexemePronunciationManagement() },
                    requestFilePickerOnLaunch = pronunciationManagementPickFiles,
                    onFilePickerConsumed = { pronunciationManagementPickFiles = false },
                    onPersonalAttachmentsChanged = { notifyPronunciationAttachmentsChanged() },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    if (pronunciationLibraryOpen) {
        PronunciationLibraryScreen(
            onBack = {
                pronunciationLibraryOpen = false
                pronunciationPackImportOpen = false
                notifyPronunciationAttachmentsChanged()
            },
            onPackAvailabilityChanged = { notifyPronunciationAttachmentsChanged() },
            onLocalImport = { language ->
                pronunciationLibraryOpen = false
                pronunciationPackImportOpen = false
                vocabularyManagementInitialLanguage = language.tag
                vocabularyManagementStartWithImport = true
                vocabularyManagementOpen = true
            },
            resourceDao = database?.pronunciationResourceDao(),
            catalog = pronunciationResourceCatalog,
            linkLauncher = pronunciationLinkLauncher,
            onImportPack = { language ->
                pronunciationLibraryFocusLanguage = language.tag
                if (packRepository != null) {
                    pronunciationPackImportOpen = true
                }
            },
            focusLanguage = pronunciationLibraryFocusLanguage?.let { tag ->
                PronunciationLanguage.entries.firstOrNull { it.tag == tag }
            },
            management = packRepository,
        )
    }

    if (pronunciationPackImportOpen && packRepository != null) {
        PronunciationPackImportScreen(
            repository = packRepository,
            environment = packEnvironment,
            picker = pronunciationPackPicker,
            onInstalled = { language ->
                pronunciationLibraryFocusLanguage = language.tag
                notifyPronunciationAttachmentsChanged()
            },
            onBack = {
                pronunciationPackImportOpen = false
                notifyPronunciationAttachmentsChanged()
            },
        )
    }

    if (pronunciationTasksOpen && pendingPronunciationRepository != null) {
        val clipboardOverride = LocalSelectionClipboard.current
        val context = LocalContext.current
        // Plain full-size overlay inside the activity composition (no separate Dialog window)
        // keeps system-bar insets and pixel bounds exact over the reader and bottom navigation.
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(30f),
        ) {
            PronunciationTasksScreen(
                pendingRepository = pendingPronunciationRepository,
                flagRepository = pronunciationFlagRepository,
                selectionClipboard = clipboardOverride
                    ?: remember(context) { AndroidSelectionClipboard(context) },
                csvExportSink = pendingCsvExportSink,
                initialTab = pronunciationTasksInitialTab,
                lexemeDao = database?.lexemeDao(),
                bindingRepository = pendingBindingRepository,
                resolveUriDisplayName = { uri -> packEnvironment.resolveDisplayName(uri) },
                playback = playbackController,
                onBound = { notifyPronunciationAttachmentsChanged() },
                onBack = { pronunciationTasksOpen = false },
            )
        }
    }

    LaunchedEffect(dataSheetOpen, diagnosticsExpanded, trackLibraryDataSource) {
        val source = trackLibraryDataSource
        if (!dataSheetOpen || !diagnosticsExpanded || source == null) {
            diagnosticsTracks = emptyList()
            diagnosticMediaSources = emptyMap()
        } else {
            source.observeLibrary().collect { tracks ->
                diagnosticsTracks = tracks
                diagnosticMediaSources = tracks.associate { track ->
                    track.trackId to source.mediaSourcesForTrack(track.trackId)
                }
            }
        }
    }
    }
}

@Composable
private fun BoxTopBarOverflow(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onOpenData: () -> Unit,
    onOpenVocabulary: () -> Unit,
    onOpenPronunciationLibrary: () -> Unit,
    onOpenPronunciationTasks: () -> Unit,
) {
    androidx.compose.foundation.layout.Box {
        IconButton(
            onClick = { onExpandedChange(true) },
            modifier = Modifier
                .testTag("open_data_and_backup")
                .semantics { contentDescription = "更多：数据与备份" },
        ) {
            Text("⋯", style = MaterialTheme.typography.titleLarge)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            DropdownMenuItem(text = { Text("词库管理") }, onClick = onOpenVocabulary, modifier = Modifier.testTag("open_vocabulary_management"))
            DropdownMenuItem(
                text = { Text("发音库") },
                onClick = onOpenPronunciationLibrary,
                modifier = Modifier.testTag("open_pronunciation_library"),
            )
            DropdownMenuItem(
                text = { Text("发音清单") },
                onClick = onOpenPronunciationTasks,
                modifier = Modifier.testTag("open_pronunciation_tasks"),
            )
            DropdownMenuItem(
                text = { Text("数据与备份") },
                onClick = onOpenData,
                modifier = Modifier.testTag("open_data_and_backup_menu_item"),
            )
        }
    }
}

/** Keeps the open-detail header data across process recreation without a nav graph. */
private val TrackDetailIdentitySaver: Saver<TrackDetailIdentity, Any> = listSaver(
    save = {
        listOf(
            it.trackId,
            it.title,
            it.artist,
            it.trackDurationMs,
            it.initialLineId,
            it.initialLexemeId,
            it.externalUuid,
            it.sourceFingerprint,
            it.primaryLanguage,
        )
    },
    restore = {
        TrackDetailIdentity(
            trackId = it[0] as Long,
            title = it[1] as String?,
            artist = it[2] as String?,
            trackDurationMs = it[3] as Long?,
            // Older saved states have fewer slots; both deep links are optional.
            initialLineId = it.getOrNull(4) as? Long,
            initialLexemeId = it.getOrNull(5) as? Long,
            // T13 added these three; a save written before them simply has no
            // library identity, which leaves the request export disabled.
            externalUuid = it.getOrNull(6) as? String,
            sourceFingerprint = it.getOrNull(7) as? String,
            primaryLanguage = it.getOrNull(8) as? String,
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
    reviewRepository: ReviewRepository? = null,
    reviewNotices: List<ReviewNotice> = emptyList(),
    onFinalResult: (ReviewFinalResult) -> Unit = {},
    onReviewRoundStart: () -> Unit = {},
    reviewUserContentRepository: UserContentRepository? = null,
    /** Ticket 06: imported dictionary fallback for revealed review answers. */
    importedFieldsLookup: ImportedFieldsLookup? = null,
    reviewMediaSourceDataSource: TrackMediaSourceDataSource? = null,
    reviewPlayback: PlaybackController? = null,
    practiceClipDao: PracticeClipDao? = null,
    /** Ticket 22: the app-wide preparation seam shared with song detail. */
    practiceWaveformRepository: PracticeWaveformRepository? = null,
    /** Ticket 22: reports the relinked locator so its decode is superseded. */
    onAudioRelinked: (String) -> Unit = {},
    onOpenReviewLyricLine: (ReviewLexemeContext) -> Unit = {},
    onOpenReviewGrammarPack: (ReviewLexemeContext) -> Unit = {},
    onReviewSessionFocused: (Boolean) -> Unit = {},
    onImportFlowFocusChanged: (Boolean) -> Unit = {},
    onOpenTrack: (LibraryTrack) -> Unit = {},
    /** Ticket 18: library overflow → 歌词管理 for that Song. */
    onOpenLyricManagement: (LibraryTrack) -> Unit = {},
    /** T14.10: per-song grammar state badge source for the Song screen library. */
    grammarPackStateSource: GrammarPackStateSource? = null,
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    lyricImportPreferencesStore: LyricImportPreferencesStore? = null,
    /** Ticket 13: review language cards open the shared scope editor. */
    scopeRepository: LearningScopeRepository? = null,
    /** Ticket 04: reads the bound lexeme row for the revealed review answer. */
    reviewLexemeDao: com.lyricautopsy.app.data.LexemeDao? = null,
    /** Ticket 04: writes the learner-written recall cue of a created entry. */
    reviewLexemeLibraryRepository: com.lyricautopsy.app.library.LexemeLibraryRepository? = null,
    lexemePronunciation: com.lyricautopsy.app.pronunciation.LexemePronunciation? = null,
    lexemePronunciationPreferences: com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences? = null,
    onOpenPersonalPronunciationImport: (LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
    onPersonalAudioAttached: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = if (destination == PrimaryDestination.SongLearning) {
            modifier
        } else {
            modifier.padding(24.dp)
        },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (destination == PrimaryDestination.SongLearning) {
            SongLearningScreen(
                contentProvider = contentProvider,
                audioImportDraftFactory = audioImportDraftFactory,
                lrcImportInteractor = lrcImportInteractor,
                trackImporter = trackImporter,
                trackImportRepository = trackImportRepository,
                languagePackRepository = languagePackRepository,
                onOpenTrack = onOpenTrack,
                onOpenLyricManagement = onOpenLyricManagement,
                grammarPackStateSource = grammarPackStateSource,
                onAudioRelinked = onAudioRelinked,
                onImportFlowFocusChanged = onImportFlowFocusChanged,
                importRoutePreferencesStore = importRoutePreferencesStore,
                lyricImportPreferencesStore = lyricImportPreferencesStore,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            ReviewHomeScreen(
                repository = reviewRepository,
                onFinalResult = onFinalResult,
                onRoundStart = onReviewRoundStart,
                userContentRepository = reviewUserContentRepository,
                importedFieldsLookup = importedFieldsLookup,
                mediaSourceDataSource = reviewMediaSourceDataSource,
                playback = reviewPlayback,
                practiceClipDao = practiceClipDao,
                practiceWaveformRepository = practiceWaveformRepository,
                onOpenReviewLyricLine = onOpenReviewLyricLine,
                onOpenReviewGrammarPack = onOpenReviewGrammarPack,
                onFocusedDestinationChanged = onReviewSessionFocused,
                showTitle = false,
                notices = reviewNotices,
                library = trackImportRepository.library,
                scopeRepository = scopeRepository,
                lexemeDao = reviewLexemeDao,
                lexemeLibraryRepository = reviewLexemeLibraryRepository,
                lexemePronunciation = lexemePronunciation,
                lexemePronunciationPreferences = lexemePronunciationPreferences,
                onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                onOpenPronunciationManagement = onOpenPronunciationManagement,
                onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                onPersonalAudioAttached = onPersonalAudioAttached,
            )
        }
    }
}

/** Non-blocking startup result: visible only when a pass skipped or failed songs. */
fun backfillStatusMessage(result: BackfillResult): String? {
    if (result.skippedTracks == 0 &&
        result.failedTrackCount == 0 &&
        result.skippedLanguages.isEmpty()
    ) {
        return null
    }
    val details = mutableListOf<String>()
    if (result.skippedTracks > 0) {
        details += "跳过 ${result.skippedTracks} 首（语言包未安装）"
    }
    if (result.failedTrackCount > 0) {
        details += "失败 ${result.failedTrackCount} 首"
    }
    if (result.skippedLanguages.isNotEmpty()) {
        details += "部分语言未处理（${result.skippedLanguages.sorted().joinToString(", ")}）"
    }
    return "词条回填：成功 ${result.extractedTracks} 首，${details.joinToString("；")}。"
}

/**
 * One-line, non-blocking error notice shared by the startup backfill result and
 * the Review Event write failure (T11.6). Renders nothing for a null [message],
 * so "no problem" and "not known yet" look the same; [testTag] lets each caller
 * be asserted on independently.
 */
@Composable
fun StatusNotice(
    message: String?,
    testTag: String,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    horizontalInset: androidx.compose.ui.unit.Dp = 24.dp,
    verticalInset: androidx.compose.ui.unit.Dp = 8.dp,
) {
    if (message != null) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalInset, vertical = verticalInset)
                .testTag(testTag)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StudyStateBanner(
                text = message,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.error,
            )
            onDismiss?.let { dismiss ->
                TextButton(onClick = dismiss) { Text("知道了") }
            }
        }
    }
}

/** Backfill-specific name for [StatusNotice]; kept so its banner test stays put. */
@Composable
fun BackfillStatusBanner(
    message: String?,
    modifier: Modifier = Modifier,
) {
    StatusNotice(message, "lexeme_backfill_status", modifier)
}
