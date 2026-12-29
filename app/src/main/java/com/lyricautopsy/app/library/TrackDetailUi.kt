package com.lyricautopsy.app.library

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick as semanticsOnClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_BATCH_SIZE
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_EXPLANATION_LANGUAGE
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_REQUEST_FILE_NAME
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_REQUEST_MIME_TYPE
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.buildRequest
import com.lyricautopsy.app.grammar.encode
import com.lyricautopsy.app.interop.AnkiCsvExportControls
import com.lyricautopsy.app.interop.AnkiCsvExportSource
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.OccurrenceReassignmentRepository
import com.lyricautopsy.app.playback.BackgroundPlaybackDecision
import com.lyricautopsy.app.playback.BackgroundPlaybackPolicy
import com.lyricautopsy.app.playback.BackgroundPlaybackSubject
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import com.lyricautopsy.app.playback.BoundaryEdit
import com.lyricautopsy.app.playback.buildBackgroundLineQueue
import com.lyricautopsy.app.playback.NowPlayingMetadata
import com.lyricautopsy.app.playback.PracticeAuditionCoordinator
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackInterruption
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationChoice
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.LexemePronunciationState
import com.lyricautopsy.app.pronunciation.PreferenceMutationResult
import com.lyricautopsy.app.pronunciation.PronunciationPlayResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.LearningScopeDialog
import com.lyricautopsy.app.study.LearningScopeRepository
import com.lyricautopsy.app.study.StudyEligibilityRepository
import com.lyricautopsy.app.study.StudyScopeRow
import com.lyricautopsy.app.study.TrackScopeSummary
import com.lyricautopsy.app.study.markedSpans
import com.lyricautopsy.app.study.studyStatusLabel
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentFileRead
import com.lyricautopsy.app.usercontent.UserContentRepository
import kotlinx.coroutines.flow.map
import com.lyricautopsy.app.ui.PrimaryStudyButton
import com.lyricautopsy.app.ui.SecondaryStudyButton
import com.lyricautopsy.app.ui.StudyTextField
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.ui.LabeledValueRow
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.StudyEmptyState
import com.lyricautopsy.app.ui.StudyStateBanner
import com.lyricautopsy.app.ui.TertiaryStudyButton
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import com.lyricautopsy.app.usercontent.USER_CONTENT_EXPORT_MIME_TYPE
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import com.lyricautopsy.app.usercontent.readUserContentText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The two browsing modes of the detail screen. Lyrics is the default, so every
 * T04/T05/T06/T07 behaviour is unchanged until the learner asks for lexemes.
 */
private const val MODE_LYRICS = false
private const val MODE_LEXEMES = true

/** `0` is not a lexeme id, so it doubles as "no card is expanded". */
private const val NO_EXPANDED_LEXEME = 0L

/** Languages covered by the shared study projection (Ticket 13/15). */
private val STUDY_LANGUAGE_TAGS: List<String> = SupportedLanguage.entries.map { it.tag }

/** One queued boundary audition, tied to the card that made the edit. */
private data class PendingAudition(
    val token: Long,
    val dueAtMs: Long,
    val lineId: Long,
)

/**
 * Ticket 10: screen-only translation visibility. Only [showGlobally] is durable
 * (it mirrors `track_lyric_state.showTranslations`); the two per-line sets live
 * in Compose memory and are cleared on a global toggle, a version-identity
 * change or leaving the Song. They are never saved to Room or preferences.
 *
 * In visible mode a line in [hiddenLineIds] is collapsed to 查看译文. In hidden
 * mode only [temporaryRevealLineId] is shown; every other translated row keeps
 * its compact 译 affordance and no translation height.
 */
private data class TranslationUiState(
    val showGlobally: Boolean = true,
    val hiddenLineIds: Set<Long> = emptySet(),
    val temporaryRevealLineId: Long? = null,
) {
    fun shows(lineId: Long): Boolean =
        if (showGlobally) lineId !in hiddenLineIds else lineId == temporaryRevealLineId
}

// Compose 2024.10.00 has no SemanticsProperties.Expanded yet; this matching
// key lets the 精听 control expose its expanded state through semantics.
private val ExpandedStateKey = SemanticsPropertyKey<Boolean>("Expanded") { _, newer -> newer }
private var SemanticsPropertyReceiver.expanded: Boolean by ExpandedStateKey

/**
 * What the detail header shows about the open track. Titles and artists come
 * from the library row, so the header never exposes an internal row id; the id
 * only feeds the data query and the (non-visible) test tag.
 */
/** One recognized word tap: lexeme plus the exact occurrence span in the line. */
data class LexemeLookupTarget(
    val lexemeId: Long,
    val occurrenceId: Long? = null,
)

data class TrackDetailIdentity(
    val trackId: Long,
    val title: String? = null,
    val artist: String? = null,
    val trackDurationMs: Long? = null,
    /** Search deep link: open the lyric browser on this exact line. */
    val initialLineId: Long? = null,
    /** Search deep link: open lexeme mode with this card expanded. */
    val initialLexemeId: Long? = null,
    /**
     * Library identity of the track, needed by the Grammar Pack request (it is
     * matched across installations, so the file names the track by its external
     * UUID, never by [trackId]). Search/review entry points resolve these fields
     * from the local song before enabling request export.
     */
    val externalUuid: String? = null,
    /** Import-time fingerprint of the source audio, see [LibraryTrack]. */
    val sourceFingerprint: String? = null,
    /** Track-level language; a line without its own language falls back to it. */
    val primaryLanguage: String? = null,
) {
    val displayTitle: String get() = SongDisplayName.title(title)
    val displayArtist: String get() = SongDisplayName.artist(artist)
}

/**
 * Track detail: full-song playback, current lyric line plus previous/next
 * context, per-line preview, the raw/normalized timing layers and the lexemes
 * found in the current line.
 *
 * Data arrives as a Flow from the data layer ([LyricLineDataSource] /
 * [TrackMediaSourceDataSource] / [LexemeDataSource]) and is collected with
 * `collectAsState`, so no composable queries the database during recomposition.
 * Playback always goes through [PlaybackController]; this screen never builds a
 * player.
 *
 * [lexemeExtraction] is run once per opened track: extraction is idempotent, so
 * re-opening an already-imported song is safe and also covers lines imported
 * before this feature existed.
 *
 * The screen has two modes over one data layer: the per-line lyric browser (the
 * default, unchanged since T04) and the single-song lexeme browser. Lexeme
 * browsing is strictly read-only — it never writes Review State/Event rows, so
 * the global SRS due dates are untouched by opening, expanding or previewing a
 * word. Ticket 17 orders the cards by first appearance in the song, which is the
 * projection's own line-then-offset order, so a repeated word never moves and
 * two entries with the same spelling keep their own card.
 *
 * T09 adds the learner's own content to an expanded lexeme card: note, tags,
 * hidden flag, familiarity and a meaning correction. All of it goes through
 * [UserContentRepository], which writes only user-content tables; the lyrics,
 * the dictionary meaning and the Grammar Pack data the card renders are never
 * changed by editing a card. With `userContentRepository == null` the card is
 * exactly the read-only T08 card.
 *
 * [TrackDetailIdentity.initialLineId] and [TrackDetailIdentity.initialLexemeId]
 * are optional T10 search deep links. Both default to null, so every existing
 * caller keeps the original lyric-first behaviour byte for byte.
 */
@Composable
fun TrackDetailScreen(
    track: TrackDetailIdentity,
    lyricLineDataSource: LyricLineDataSource,
    onBack: () -> Unit,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    playback: PlaybackController? = null,
    lexemeDataSource: LexemeDataSource? = null,
    lexemeExtraction: LexemeExtraction? = null,
    userContentRepository: UserContentRepository? = null,
    /** Ticket 04: writes the recall cue of a learner-created entry; null hides the action. */
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
    /** Ticket 08: previews/applies one occurrence's reassignment; null hides the action. */
    occurrenceReassignmentRepository: OccurrenceReassignmentRepository? = null,
    /** Test seam for the SAF result; production leaves this null and opens the document picker. */
    userContentTransferImportSource: (() -> String?)? = null,
    /**
     * T13 test seam: when non-null, "导出语法请求" hands the generated JSON to
     * this lambda instead of starting the SAF Create Document flow, so a test
     * can assert the document content. The document itself is built by exactly
     * the same code path either way, so the seam does not change the format.
     */
    grammarPackSink: ((String) -> Unit)? = null,
    /**
     * T18 test/production seam: the whole-library read-only export source. A
     * null source hides the entire interop export entry (button, notice and
     * mapping), so previews/tests without a data layer never show a button
     * that cannot write a file; production always injects a real source.
     */
    interopExportSource: AnkiCsvExportSource? = null,
    /** T18: captures the exact CSV the SAF picker would write. */
    ankiCsvSink: ((String) -> Unit)? = null,
    /** Injectable clock for `generatedAt`; production uses the wall clock. */
    now: () -> Long = { System.currentTimeMillis() },
    /**
     * T14.8 provenance seam: the app-level DAO flow is passed in production;
     * previews/tests keep the default empty flow and the neutral no-pack text.
     */
    grammarPackFlow: Flow<GrammarPackEntity?> = flowOf<GrammarPackEntity?>(null),
    /**
     * T14.10 state seam: the app injects the state flow derived from storage.
     * The default keeps previews/tests on the neutral no-pack display, so the
     * screen is still renderable without a data layer.
     */
    grammarStateFlow: Flow<GrammarPackState> = flowOf(GrammarPackState.NONE),
    /**
     * T15 hint list: the app composes it from the pack JOIN plus the learner's
     * hidden markers, so the screen never queries. The default empty flow keeps
     * previews and the existing UI tests on the section's "nothing to say" path
     * (empty + NONE renders no section at all).
     */
    grammarHintsFlow: Flow<List<GrammarHintView>> = flowOf(emptyList()),
    /**
     * T15 hide/restore. The screen reports the tapped hint together with the
     * lyric version it is currently displaying (`displayedVersion`), so the
     * app-level controller writes the marker for that exact version instead of
     * re-resolving the active version.
     */
    onToggleGrammarHintHidden: (GrammarHintView, String?) -> Unit = { _, _ -> },
    /** T15: explicit removal of the displayed version's pack (hints disappear). */
    onDeleteGrammarPack: (String?) -> Unit = {},
    /** Ticket 04 seam: injected by tests; production uses the app's SharedPreferences store. */
    practicePreferencesStore: PracticePreferencesStore? = null,
    /**
     * Ticket 05 seam: a test can inject a scheduler with a different debounce
     * and inspect [BoundaryAuditionScheduler.hasPending] instead of waiting on
     * a real clock. Production uses the 330 ms / 950 ms defaults.
     */
    boundaryAuditionScheduler: BoundaryAuditionScheduler? = null,
    /**
     * Ticket 09 seam: clipping is hidden when no store is supplied, so existing
     * previews and tests keep their original UI. Production injects the Room
     * DAO; tests use an in-memory implementation.
     */
    practiceClipDao: PracticeClipDao? = null,
    /** Ticket 11 seam: tests inject a deterministic/failing peak source. */
    practiceWaveformLoader: PracticeWaveformLoader? = null,
    /**
     * Ticket 22 seam: the app shell injects one process-scoped repository so a
     * lyric line, a lexeme occurrence and a revealed review answer reuse the
     * same prepared recording. Null keeps previews and device tests on a
     * screen-scoped instance built from [practiceWaveformLoader].
     */
    practiceWaveformRepository: PracticeWaveformRepository? = null,
    /** Ticket 12 seam: validated word timings for the Words layout. */
    practiceWordTimingSource: PracticeWordTimingSource = EnhancedLrcWordTimingSource,
    /** Ticket 14 seam: tests can observe copied prompts; production uses the platform clipboard. */
    externalPromptClipboard: ExternalPromptClipboard? = null,
    /** Ticket 05 seam: tests observe selection copies; production uses the platform clipboard. */
    selectionClipboard: SelectionClipboard? = null,
    /** Ticket 15 seam: tests supply a local JSON fixture; null opens the SAF picker. */
    externalDocumentSource: ExternalAnnotationDocumentSource? = null,
    /**
     * Ticket 14 seam: production injects the Room-backed apply guard that
     * revalidates the captured target version, live lines and recording
     * revision in one transaction; null keeps fake-DAO previews writable with
     * the captured-snapshot check only.
     */
    externalAnnotationApplyGuard: ExternalAnnotationApplyGuard? = null,
    /** Ticket 17 seam: tests supply a settings file hand-off; null opens SAF. */
    practicePreferencesTransfer: PracticePreferencesTransfer? = null,
    /**
     * Ticket 10 seam: the current recording's duration. A relink refreshes
     * this flow without touching saved clip times; null falls back to the
     * existing playback/track-duration path, so older callers are unchanged.
     */
    practiceAudioDurationFlow: Flow<Long?>? = null,
    /** Ticket 10 seam: opens relinking for this song (SAF in production). */
    onRelinkAudio: (() -> Unit)? = null,
    /** Ticket 24: probes real access on playback failure for this Song. */
    onPlaybackFailure: () -> Unit = {},
    /** Ticket 10 seam: learner-facing relink outcome, shown in the clip list. */
    relinkFeedback: Flow<String?>? = null,
    /**
     * Ticket 10 seam: the Song-wide preference read from `track_lyric_state`.
     * It is the only visibility value that survives reopening. The default
     * keeps previews and existing tests on "translations visible".
     */
    showTranslationsFlow: Flow<Boolean> = flowOf(true),
    /** Ticket 10 seam: song-scoped writer of the global 译文 toggle. */
    onSetShowTranslations: (Boolean) -> Unit = {},
    /**
     * Ticket 10 seam: active version identity. A change clears screen-only
     * single-line exceptions without any version UI in the reader (Ticket 19).
     */
    activeVersionUuid: String? = null,
    onLookup: ((LexemeLookupTarget) -> Unit)? = null,
    focusedOccurrence: Long? = null,
    /**
     * Ticket 05 seam: whether the media notification can be shown and the
     * playback session service can run when the screen leaves the foreground.
     * Production passes the real probe; tests inject true/false. The default
     * keeps preview compositions on the background-capable path.
     */
    backgroundPlaybackAvailable: () -> Boolean = { true },
    /**
     * Ticket 18: Song details → ⋮ → 歌词管理 entry. The shell owns the
     * destination; the reader, title bar and library rows stay free of version
     * labels, counts and switching controls.
     */
    onOpenLyricManagement: () -> Unit = {},
    /**
     * Ticket 19: Song details → ⋮ → 重新提取词条. The callback receives the
     * active version currently displayed so the shell can preview that exact
     * version read-only.
     */
    onOpenReextractionPreview: (String?) -> Unit = {},
    /**
     * Ticket 06: reactive imported-dictionary fallback for the 词条 tab, kept
     * separate from built-in columns; null keeps previews/tests on built-in values.
     */
    importedFieldsLookup: ImportedFieldsLookup? = null,
    /** Ticket 13: Song overflow → 学习范围 opens the shared scope editor. */
    scopeRepository: LearningScopeRepository? = null,
    /**
     * Ticket 15: the shared study projection for reader underlines, the scope
     * summary and Lexeme-tab status. Null keeps previews and older tests on the
     * pre-marker rendering without any study controls.
     */
    studyEligibilityRepository: StudyEligibilityRepository? = null,
    /** Ticket 15 seam: tests inject a store; production uses the app SharedPreferences store. */
    studyMarkerPreferencesStore: StudyMarkerPreferenceStore? = null,
    /**
     * Ticket 17: local headword playback for the lexeme cards. Null keeps
     * previews and older tests on cards without a speaker; production injects
     * the private file source and the platform player.
     */
    lexemePronunciation: LexemePronunciation? = null,
    /** Ticket 19: persist an explicit star; null keeps chooser actions disabled. */
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    /** Ticket 17: 暂无发音 route to a personal recording import. */
    onOpenPersonalPronunciationImport: (String) -> Unit = {},
    /** Ticket 17: 暂无发音 route to the pronunciation library. */
    onOpenPronunciationLibrary: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    statusContent: @Composable ColumnScope.() -> Unit = {},
) {
    // Ticket 11: one active-only, version-tagged snapshot feeds the line list,
    // neighbors and playback highlighting. null = not emitted yet, so an empty
    // library is never reported before load.
    val contextFlow = remember(track.trackId, lyricLineDataSource) {
        lyricLineDataSource.observeActiveLyricSnapshot(track.trackId)
    }
    val activeSnapshot by contextFlow.collectAsState(initial = null)
    val contexts = activeSnapshot?.contexts
    val snapshotVersion = activeSnapshot?.versionUuid?.takeIf { it.isNotBlank() }
    /** Version actually rendered by this snapshot; provider state is the fallback for untagged fakes. */
    val displayedVersion = snapshotVersion ?: activeVersionUuid?.takeIf { it.isNotBlank() }
    // Ticket 05: selection drafts and active selection belong to this Song/version
    // only. Neither is saveable, so cancelling or restarting never leaks state.
    val selectionPrefillState = remember(track.trackId, displayedVersion) {
        mutableStateOf<NewLexemePrefill?>(null)
    }
    val selectionCoordinator = remember(track.trackId, displayedVersion) {
        SelectionCoordinator()
    }
    val selectionCreateHost = remember(lexemeLibraryRepository, displayedVersion) {
        lexemeLibraryRepository?.let { repository ->
            SelectionCreateHost { prefill -> selectionPrefillState.value = prefill }
        }
    }
    /** Active version work (extraction) targets: provider state wins as soon as it commits. */
    val workVersion = activeVersionUuid?.takeIf { it.isNotBlank() } ?: snapshotVersion

    // Ticket 10: the durable song-wide flag plus in-memory exceptions. `remember`
    // (not rememberSaveable) is deliberate: a single-line hide/reveal is never
    // written to disk and dies with this Song/version's screen state.
    val showTranslations by showTranslationsFlow.collectAsState(initial = true)
    var hiddenTranslationLineIds by remember(track.trackId) { mutableStateOf(emptySet<Long>()) }
    var temporaryRevealLineId by remember(track.trackId) { mutableStateOf<Long?>(null) }
    DisposableEffect(track.trackId) {
        onDispose {
            hiddenTranslationLineIds = emptySet()
            temporaryRevealLineId = null
        }
    }
    LaunchedEffect(activeVersionUuid) {
        hiddenTranslationLineIds = emptySet()
        temporaryRevealLineId = null
    }
    val translationUi = remember(showTranslations, hiddenTranslationLineIds, temporaryRevealLineId) {
        TranslationUiState(showTranslations, hiddenTranslationLineIds, temporaryRevealLineId)
    }
    val onToggleTranslation: (Long) -> Unit = { lineId ->
        if (showTranslations) {
            hiddenTranslationLineIds = if (lineId in hiddenTranslationLineIds) {
                hiddenTranslationLineIds - lineId
            } else {
                hiddenTranslationLineIds + lineId
            }
            temporaryRevealLineId = null
        } else {
            // Tapping the revealed line or any other row clears only this reveal.
            temporaryRevealLineId = if (temporaryRevealLineId == lineId) null else lineId
        }
    }
    val onToggleShowTranslations: () -> Unit = {
        hiddenTranslationLineIds = emptySet()
        temporaryRevealLineId = null
        onSetShowTranslations(!showTranslations)
    }

    // Source-layer pack provenance for the detail card. It is collected at the
    // screen boundary so the card itself stays a pure, tagged text renderer.
    val grammarPack by grammarPackFlow.collectAsState(initial = null)
    // T14.10: the state itself is derived off-screen; the card only renders it.
    val grammarState by grammarStateFlow.collectAsState(initial = GrammarPackState.NONE)
    // T15: the hint list is collected at the boundary for the same reason — the
    // section is a pure renderer of rows it is handed.
    val grammarHints by grammarHintsFlow.collectAsState(initial = emptyList())
    // A second search result can target a different line/card of the same song,
    // so deep-link state is keyed by the whole identity, not just the track id.
    val deepLinkKey =
        "${track.trackId}|${track.initialLineId}|${track.initialLexemeId}"
    // Selection, timing-layer choice and the loop target survive process recreation.
    val selectedIndexState = rememberSaveable(deepLinkKey) { mutableStateOf(0) }
    val readerFocusedOccurrenceState = rememberSaveable(track.trackId) { mutableStateOf<Long?>(null) }
    var readerFocusedOccurrence by readerFocusedOccurrenceState
    val effectiveFocusedOccurrence = focusedOccurrence ?: readerFocusedOccurrence
    val lookupHandler: ((LexemeLookupTarget) -> Unit)? = onLookup?.let { parent ->
        { target ->
            target.occurrenceId?.let { readerFocusedOccurrence = it }
            parent(target)
        }
    }
    var selectedIndex by selectedIndexState
    val practiceLineIdState = rememberSaveable(track.trackId) { mutableStateOf(0L) }
    var practiceLineId by practiceLineIdState
    val practiceStartMsState = rememberSaveable(track.trackId) { mutableStateOf(0L) }
    var practiceStartMs by practiceStartMsState
    val practiceEndMsState = rememberSaveable(track.trackId) { mutableStateOf(0L) }
    var practiceEndMs by practiceEndMsState
    val practiceFocusEndState = rememberSaveable(track.trackId) { mutableStateOf(false) }
    var practiceFocusEnd by practiceFocusEndState
    val practiceFullRangeState = rememberSaveable(track.trackId) { mutableStateOf(false) }
    var practiceFullRange by practiceFullRangeState
    val practiceMarkErrorState = rememberSaveable(track.trackId) { mutableStateOf("") }
    var practiceMarkError by practiceMarkErrorState
    val practiceDraftSyncVersionState = rememberSaveable(track.trackId) { mutableStateOf(0L) }
    var practiceDraftSyncVersion by practiceDraftSyncVersionState
    val practiceDraftSyncEndpointState = rememberSaveable(track.trackId) { mutableStateOf<Boolean?>(null) }
    var practiceDraftSyncEndpoint by practiceDraftSyncEndpointState
    // Ticket 12: the word selection is part of the shared draft. It is keyed by
    // the line so a different song line never inherits another line's chips.
    val songWordGestureState = rememberSaveable(track.trackId, stateSaver = practiceWordGestureSaver) {
        mutableStateOf(PracticeWordGesture())
    }
    var songWordGesture by songWordGestureState
    val songWordHintState = rememberSaveable(track.trackId) {
        mutableStateOf(PRACTICE_WORD_HINT_START)
    }
    var songWordHint by songWordHintState
    val wordLineId = contexts?.getOrNull(selectedIndex)?.current?.lyricLineId
    val wordLexemeFlow = remember(wordLineId, lexemeDataSource) {
        if (wordLineId == null) flowOf(emptyList())
        else lexemeDataSource?.observeLineLexemes(wordLineId) ?: flowOf(emptyList())
    }
    val rawWordLexemes by wordLexemeFlow.collectAsState(initial = emptyList())
    // Ticket 11: never combine a projection tagged with another version.
    val wordLexemes = remember(rawWordLexemes, displayedVersion) {
        rawWordLexemes.filter { it.belongsToVersion(displayedVersion) }
    }
    // Ticket 09: the song's clips are collected once at the screen boundary.
    // Both the naming sheet's sequence hint and 练习片段 read this same list,
    // so a refine-and-save always creates a distinct newest-first row.
    // Ticket 16: confirmed imported clips also feed Words here; manual clips
    // and line-level excerpts never produce a word timing.
    val clipFlow = remember(track.trackId, practiceClipDao) {
        practiceClipDao?.observeTrackClips(track.trackId) ?: flowOf(emptyList())
    }
    val clips by clipFlow.collectAsState(initial = emptyList())
    val effectiveWordTimingSource = remember(clips, practiceWordTimingSource, displayedVersion) {
        annotationClipWordTimingSource(clips, practiceWordTimingSource, displayedVersion)
    }
    val songWordTokenization = remember(
        wordLineId, wordLexemes, effectiveWordTimingSource,
    ) {
        val line = contexts?.getOrNull(selectedIndex)?.current
        if (line == null) {
            PracticeTokenization(emptyList(), false, false)
        } else {
            tokenizePracticeWords(
                line.normalizedText,
                wordLexemes.map {
                    PracticeWordOccurrence(it.occurrenceId, it.utf16Start, it.utf16End, it.surface)
                },
                effectiveWordTimingSource.timingsFor(line),
            )
        }
    }
    val revealSelectedContextOnLyricsOpenState = rememberSaveable(deepLinkKey) {
        mutableStateOf(false)
    }
    var revealSelectedContextOnLyricsOpen by revealSelectedContextOnLyricsOpenState
    // A search result pointing at a line wins only on the first emission, so a
    // later lyric re-import can never yank the learner's current line away.
    var initialLineApplied by rememberSaveable(deepLinkKey) { mutableStateOf(false) }
    LaunchedEffect(contexts, track.initialLineId, displayedVersion) {
        if (!initialLineApplied && track.initialLineId != null && contexts != null) {
            // Ticket 11: resolve a deep link by exact line identity inside the
            // active snapshot only. A stale link (inactive/deleted version,
            // other Song) lands on the current Song's safe first line instead
            // of picking a line by ordinal in the new version.
            selectedIndex = activeLineIndexForId(contexts, track.initialLineId) ?: 0
            initialLineApplied = true
        }
    }
    // Mode and the expanded card are session state; cards follow the song's own
    // first-appearance order, so a process recreation cannot reorder them.
    val lexemeModeState = rememberSaveable(deepLinkKey) {
        mutableStateOf(if (track.initialLexemeId != null) MODE_LEXEMES else MODE_LYRICS)
    }
    var lexemeMode by lexemeModeState
    val expandedLexemeIdState = remember(deepLinkKey) {
        mutableStateOf(track.initialLexemeId ?: NO_EXPANDED_LEXEME)
    }
    var expandedLexemeId by expandedLexemeIdState
    // Ticket 08: the occurrence whose 更换关联词条 preview is open; version
    // switches and leaving the Song clear it without writing anything.
    var reassignOccurrenceId by remember(track.trackId) { mutableStateOf<Long?>(null) }
    var exportMenuExpanded by remember(track.trackId) { mutableStateOf(false) }
    var showGrammarExport by remember(track.trackId) { mutableStateOf(false) }
    var showAnkiExport by remember(track.trackId) { mutableStateOf(false) }
    var showUserTransfer by remember(track.trackId) { mutableStateOf(false) }
    // Ticket 04: one global store for every song and learning context. The
    // dialog is an overlay, so opening or dismissing it never touches the draft
    // or the reading position and never asks the controller to play anything.
    val preferenceStore = rememberPracticePreferencesStore(practicePreferencesStore)
    val practicePreferences by preferenceStore.preferences.collectAsState()
    var showPracticeSettings by remember(track.trackId) { mutableStateOf(false) }
    // Ticket 22: the app shell hands in one repository; without it this screen
    // still owns exactly one preparation seam instead of one per editor, so
    // switching lyric lines or lexeme contexts reuses the same envelope.
    val applicationContext = LocalContext.current.applicationContext
    val waveformRepository = remember(
        practiceWaveformRepository,
        practiceWaveformLoader,
        applicationContext,
    ) {
        practiceWaveformRepository ?: PracticeWaveformRepository(
            loader = practiceWaveformLoader ?: AndroidPracticeWaveformLoader(applicationContext),
        )
    }
    var showExternalAnnotation by remember(track.trackId) { mutableStateOf(false) }
    // Ticket 13: the scope editor language follows the Song's primary language,
    // falling back to the first active line's language and then English.
    var scopeLanguage by rememberSaveable(track.trackId) { mutableStateOf<String?>(null) }
    val scopeLanguageForSong = remember(track.primaryLanguage, contexts) {
        val fromIdentity = SupportedLanguage.fromTag(track.primaryLanguage)
        val fromLine = contexts.orEmpty().firstNotNullOfOrNull {
            SupportedLanguage.fromTag(it.current.language)
        }
        (fromIdentity ?: fromLine ?: SupportedLanguage.ENGLISH).tag
    }
    // Ticket 15: the shared study projection drives reader underlines, the
    // in-Song scope summary and Lexeme-tab status. `now` is bound once per
    // opened Song; every scope/preference/familiarity/version write still
    // re-emits through Room's observed tables.
    val studyMode = studyEligibilityRepository != null
    val studyNow = remember(studyEligibilityRepository, track.trackId) { now() }
    val studyScopeRowsFlow = remember(studyEligibilityRepository, studyNow) {
        studyEligibilityRepository?.observeScopeRows(STUDY_LANGUAGE_TAGS, studyNow)
            ?: flowOf(emptyList())
    }
    val studyScopeRows by studyScopeRowsFlow.collectAsState(initial = emptyList())
    val studyRowsById = remember(studyScopeRows) { studyScopeRows.associateBy { it.lexemeId } }
    val markedLexemeIds = remember(studyScopeRows) {
        studyScopeRows.asSequence()
            .filter { it.isMarked }
            .map { it.lexemeId }
            .toSet()
    }
    val trackScopeSummaryFlow = remember(studyEligibilityRepository, track.trackId, studyNow) {
        studyEligibilityRepository?.observeTrackScope(track.trackId, studyNow) ?: flowOf(null)
    }
    val trackScopeSummary by trackScopeSummaryFlow.collectAsState(initial = null)
    val studyMarkerStore = rememberStudyMarkerPreferenceStore(studyMarkerPreferencesStore)
    val markersEnabled by studyMarkerStore.markersEnabled.collectAsState()
    val openLearningScope: (() -> Unit)? = if (scopeRepository != null) {
        { scopeLanguage = scopeLanguageForSong }
    } else {
        null
    }
    // Ticket 14: target and original-line snapshot captured when the external
    // annotation preview opens. A version switch or recording revision change
    // closes the preview; apply revalidates this exact capture.
    var externalTarget by remember(track.trackId) {
        mutableStateOf<ExternalAnnotationTarget?>(null)
    }
    var externalTargetLines by remember(track.trackId) {
        mutableStateOf<List<LyricLineEntity>>(emptyList())
    }
    // Ticket 14: occurrences are read only while the external screen is open;
    // lyrics mode keeps its original one-line query untouched.
    var rawExternalLexemes by remember(track.trackId) {
        mutableStateOf<List<LineLexeme>>(emptyList())
    }
    LaunchedEffect(track.trackId, workVersion, lexemeDataSource, showExternalAnnotation) {
        if (!showExternalAnnotation) return@LaunchedEffect
        lexemeDataSource?.observeTrackLexemes(track.trackId)?.collect { rawExternalLexemes = it }
    }
    val externalLexemes = remember(rawExternalLexemes, displayedVersion) {
        rawExternalLexemes.filter { it.belongsToVersion(displayedVersion) }
    }

    var showClipList by remember(track.trackId) { mutableStateOf(false) }
    var showClipSave by remember(track.trackId) { mutableStateOf(false) }
    var clipSaveName by remember(track.trackId) { mutableStateOf("") }
    val clipScope = rememberCoroutineScope()
    val relinkFeedbackText by (relinkFeedback ?: flowOf(null))
        .collectAsState(initial = null)
    val relinkDurationMs by (practiceAudioDurationFlow ?: flowOf(null))
        .collectAsState(initial = null)
    // A shorter replacement still shows every saved interval; the explanation
    // is computed against the current recording only, never by moving a time.
    val recordingDurationMs: Long? = relinkDurationMs ?: track.trackDurationMs
    fun clipIssue(clip: PracticeClipEntity): String? {
        val duration = recordingDurationMs?.takeIf { it > 0L } ?: return null
        if (clip.endMs <= duration) return null
        return "当前录音时长 ${formatEditorTime(duration)}，片段 " +
            "${formatEditorTime(clip.startMs)}–${formatEditorTime(clip.endMs)} 超出范围；" +
            "可点「练这一段」重新选择，恢复原录音后原时间仍可播放。"
    }

    // Ticket 05: one debouncer for the whole screen. A card change, stop or
    // interruption invalidates the token, so an in-flight wait can never sound.
    val audition = remember(boundaryAuditionScheduler) {
        boundaryAuditionScheduler ?: BoundaryAuditionScheduler()
    }
    // Ticket 37: one coordinator spans the lyric editor and every practice
    // card on this screen, so a playback start anywhere cancels a pending
    // boundary audition anywhere else before it can sound.
    val auditionCoordinator = remember(audition) { PracticeAuditionCoordinator(audition) }
    val pendingAuditionState = remember(track.trackId) { mutableStateOf<PendingAudition?>(null) }
    var pendingAudition by pendingAuditionState
    // One host for the lexeme contexts of this song. Opening a context takes
    // ownership of practice audio from any other card on the screen.
    var activeContextPracticeKey by rememberSaveable(track.trackId) {
        mutableStateOf<String?>(null)
    }
    fun cancelBoundaryAudition() {
        auditionCoordinator.invalidateAuditions()
        pendingAudition = null
    }
    /** Call immediately before a lyric-editor playback request. */
    fun claimPracticePlayback() {
        auditionCoordinator.beginPlayback()
        pendingAudition = null
    }
    fun stopPracticeAudio() {
        cancelBoundaryAudition()
        auditionCoordinator.releasePlayback()
        playback?.stopPreview()
        activeContextPracticeKey = null
    }
    /**
     * Ticket 11: a layout switch stops practice, queued waits and auditions,
     * then only changes the global preference. The draft, card, focus, text,
     * extent, speed, repeats and parked song position are all left untouched;
     * no audio starts and no clip is written.
     */
    fun prepareLayoutApply(layout: PracticeLayout) {
        // Ticket 17: an imported or reset layout uses the same interruption as
        // the selector. Draft, clips and the parked song position stay intact.
        stopPracticeAudio()
        songWordGesture = songWordGesture.clearAnchor()
    }

    fun selectPracticeLayout(layout: PracticeLayout) {
        prepareLayoutApply(layout)
        if (layout != practicePreferences.layout) preferenceStore.setLayout(layout)
    }

    fun resetPracticePreferences() {
        if (practicePreferences.layout != PracticePreferences.DEFAULT_LAYOUT) {
            prepareLayoutApply(PracticePreferences.DEFAULT_LAYOUT)
        }
        preferenceStore.reset()
    }

    fun openPracticeSettings() {
        // The settings sheet is a modal interruption: a queued boundary
        // audition must not sound while the learner reads or changes settings.
        cancelBoundaryAudition()
        showPracticeSettings = true
    }

    fun prepareClipSave() {
        val line = contexts?.getOrNull(selectedIndex)?.current ?: return
        val sequence = clips.count { it.lyricLineId == line.lyricLineId } + 1
        // A word tap supplies the sung text as the name hint; a free range
        // still falls back to the full line or line number plus sequence.
        clipSaveName = suggestPracticeClipName(
            line = line,
            startMs = practiceStartMs,
            endMs = practiceEndMs,
            selectedText = songWordGesture.selection?.text?.takeIf { it.isNotBlank() },
            sequence = sequence,
        )
        showClipSave = true
    }

    fun confirmClipSave(name: String) {
        val dao = practiceClipDao ?: return
        val line = contexts?.getOrNull(selectedIndex)?.current ?: return
        showClipSave = false
        val selected = songWordGesture.selection
        clipScope.launch {
            dao.insert(
                buildPracticeClip(
                    line = line,
                    name = name,
                    startMs = practiceStartMs,
                    endMs = practiceEndMs,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = selected?.estimated ?: false,
                    occurrenceId = selected?.occurrenceId,
                    utf16Start = selected?.utf16Start,
                    utf16End = selected?.utf16End,
                    selectedText = selected?.text?.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    // Ticket 10: management writes touch only one clip row; the song, lyrics,
    // other clips and learning history are never rewritten.
    fun renameClip(clip: PracticeClipEntity, name: String) {
        val dao = practiceClipDao ?: return
        clipScope.launch { dao.renameById(clip.id, name) }
    }

    fun deleteClip(clip: PracticeClipEntity) {
        val dao = practiceClipDao ?: return
        stopPracticeAudio()
        clipScope.launch { dao.deleteById(clip.id) }
    }

    fun reopenClip(clip: PracticeClipEntity) {
        showClipList = false
        cancelBoundaryAudition()
        stopPracticeAudio()
        val index = contexts?.indexOfFirst { it.current.lyricLineId == clip.lyricLineId } ?: -1
        if (index >= 0 && index != selectedIndex) {
            selectedIndex = index
        }
        // Reopen selects the saved interval in the one editor available in this
        // build; the global layout preference will select the matching editor
        // once additional layouts land, without changing these times.
        practiceLineId = clip.lyricLineId ?: -1L
        practiceStartMs = clip.startMs
        practiceEndMs = clip.endMs
        practiceFocusEnd = false
        practiceFullRange = false
        practiceMarkError = ""
        practiceDraftSyncEndpoint = null
        practiceDraftSyncVersion += 1L
        songWordGesture = PracticeWordGesture()
        songWordHint = PRACTICE_WORD_HINT_START
    }
    LaunchedEffect(practicePreferences.autoAudition) {
        if (!practicePreferences.autoAudition) cancelBoundaryAudition()
    }

    val mediaSourceFlow = remember(track.trackId, mediaSourceDataSource) {
        mediaSourceDataSource?.observeMediaSource(track.trackId) ?: flowOf(null)
    }
    val mediaSource by mediaSourceFlow.collectAsState(initial = null)
    val idleStates = remember { MutableStateFlow<PlaybackState>(PlaybackState.Idle) }
    val playbackStates = remember(playback) { playback?.state ?: idleStates }
    val playbackState by playbackStates.collectAsState()
    val healthDecision = remember(mediaSource) {
        mediaSource?.toMediaHealthDecision()
            ?: evaluateMediaHealth(
                locator = null,
                healthState = null,
                permissionState = null,
                permissionDetail = null,
            )
    }
    val audioUri = mediaSource?.locator?.takeIf { !healthDecision.isUnavailable && it.isNotBlank() }
    val audioBlocked = healthDecision.isUnavailable
    val canPlayAudio = playback != null && audioUri != null && !audioBlocked

    /**
     * Ticket 06: selects the line named by a live current-line preview so the
     * reader and the audio agree after a change made from the notification, the
     * headphones or the background. Only the reader's own current line
     * ([PlaybackPurpose.CURRENT_LINE]) moves the selection; practice, auditions
     * and ordinary previews keep their existing behaviour, and no playback,
     * draft range, focused endpoint, speed, repeat plan or preference is touched
     * here. The example reader borrows its originating reader's player, so it
     * never follows this selection.
     */
    fun selectPlayingCurrentLine(availableLines: List<LyricLineContext>?) {
        if (focusedOccurrence != null) return
        val previewing = playback?.state?.value as? PlaybackState.Previewing ?: return
        if (previewing.purpose != PlaybackPurpose.CURRENT_LINE) return
        val lines = availableLines ?: return
        if (lines.isEmpty()) return
        val index = lines.indexOfFirst { it.current.lyricLineId == previewing.lineId }
        if (index < 0) return
        if (index != selectedIndex) {
            selectedIndex = index
            // Reveal the line even if the reader is in lexeme mode or off
            // screen: the flag stays set until the lyrics browser composes.
            revealSelectedContextOnLyricsOpen = true
        }
    }
    // Ticket 06: a line reached while the screen is alive (headphones or the
    // notification) becomes the selected line as soon as playback reports it.
    LaunchedEffect(playbackState, contexts, focusedOccurrence) {
        selectPlayingCurrentLine(contexts)
    }

    val annotationRecordingRevision = mediaSource?.recordingRevision
    // Ticket 03: the playback layer owns the background line queue, never the
    // composition. Song detail submits the playable lines whenever the song
    // opens, the displayed lyric version changes or the recording (locator,
    // revision or known duration) changes. Each submission replaces the whole
    // queue, so a stale version or recording can never be merged in; without a
    // playable recording or an emitted snapshot the queue is dropped instead.
    LaunchedEffect(
        playback,
        track.trackId,
        displayedVersion,
        annotationRecordingRevision,
        recordingDurationMs,
        audioUri,
        contexts,
        focusedOccurrence,
    ) {
        // The example reader borrows the parked player from its originating
        // reader, so it must not replace that reader's background queue.
        if (playback == null || focusedOccurrence != null) return@LaunchedEffect
        val currentContexts = contexts
        val currentUri = audioUri
        playback.submitBackgroundQueue(
            if (currentContexts != null && currentUri != null) {
                buildBackgroundLineQueue(
                    trackId = track.trackId,
                    uri = currentUri,
                    lines = currentContexts.map { it.current },
                    recordingDurationMs = recordingDurationMs,
                    versionUuid = displayedVersion,
                    recordingRevision = annotationRecordingRevision,
                )
            } else {
                null
            },
        )
    }
    // Ticket 04: the media notification names the song and the current line.
    // Song detail owns these texts; the playback layer only holds them for the
    // session shell. The same guard as the queue keeps the example reader from
    // replacing its originating reader's now-playing text.
    LaunchedEffect(
        playback,
        track.trackId,
        track.displayTitle,
        track.displayArtist,
        contexts,
        focusedOccurrence,
    ) {
        if (playback == null || focusedOccurrence != null) return@LaunchedEffect
        val currentContexts = contexts
        playback.submitNowPlaying(
            if (currentContexts != null) {
                NowPlayingMetadata(
                    trackId = track.trackId,
                    title = track.displayTitle,
                    artist = track.displayArtist,
                    lines = currentContexts.associate {
                        it.current.lyricLineId to
                            it.current.normalizedText.ifBlank { it.current.rawText }
                    },
                )
            } else {
                null
            },
        )
    }
    var pendingExternalAnnotationOpen by remember(track.trackId) { mutableStateOf(false) }
    /** Version shown by the preview; the first line's version is the fallback for untagged fakes. */
    fun annotationTargetVersion(ofLines: List<LyricLineEntity>): String =
        displayedVersion ?: ofLines.firstOrNull()?.versionUuid?.takeIf { it.isNotBlank() } ?: ""

    fun closeExternalAnnotation() {
        pendingExternalAnnotationOpen = false
        showExternalAnnotation = false
        externalTarget = null
        externalTargetLines = emptyList()
    }

    fun beginExternalAnnotation(snapshotLines: List<LyricLineEntity>) {
        pendingExternalAnnotationOpen = false
        externalTargetLines = snapshotLines
        externalTarget = ExternalAnnotationTarget(
            trackId = track.trackId,
            versionUuid = annotationTargetVersion(snapshotLines),
            recordingRevision = annotationRecordingRevision,
            durationMs = recordingDurationMs?.takeIf { it > 0L },
        )
        showExternalAnnotation = true
    }

    fun openExternalAnnotation() {
        // A modal prompt must not leave a queued boundary audition sounding.
        cancelBoundaryAudition()
        // Ticket 14: never freeze an empty line snapshot. While the snapshot
        // has not emitted yet, arm the open and start it on the first real
        // emission; an actually empty Song never opens the preview.
        val snapshotLines = contexts.orEmpty().map { it.current }
        if (snapshotLines.isEmpty()) {
            pendingExternalAnnotationOpen = activeSnapshot == null
            return
        }
        beginExternalAnnotation(snapshotLines)
    }
    LaunchedEffect(activeSnapshot) {
        if (!pendingExternalAnnotationOpen) return@LaunchedEffect
        val snapshotLines = contexts.orEmpty().map { it.current }
        if (snapshotLines.isEmpty()) {
            if (activeSnapshot != null) pendingExternalAnnotationOpen = false
            return@LaunchedEffect
        }
        beginExternalAnnotation(snapshotLines)
    }
    // Ticket 14: a version switch or a changed recording revision discards the
    // pending preview. The media flow starts as null, so the first non-null
    // revision after opening binds to the captured target instead of being
    // mistaken for a replaced recording.
    LaunchedEffect(displayedVersion, annotationRecordingRevision) {
        val target = externalTarget ?: return@LaunchedEffect
        if (target.versionUuid != annotationTargetVersion(externalTargetLines)) {
            closeExternalAnnotation()
            return@LaunchedEffect
        }
        when {
            target.recordingRevision == null && annotationRecordingRevision != null -> {
                externalTarget = target.copy(
                    recordingRevision = annotationRecordingRevision,
                    durationMs = recordingDurationMs?.takeIf { it > 0L } ?: target.durationMs,
                )
            }
            target.recordingRevision != annotationRecordingRevision -> closeExternalAnnotation()
        }
    }

    fun auditionClip(clip: PracticeClipEntity) {
        cancelBoundaryAudition()
        stopPracticeAudio()
        // A preserved interval on a shorter recording is listed with an
        // explanation but never sent to the player as a silent request.
        if (clipIssue(clip) != null) return
        // Ticket 14: a detached clip (deleted/inactive version line, null
        // lyricLineId) still plays by its saved absolute range.
        val lineId = clip.lyricLineId ?: 0L
        val uri = audioUri ?: return
        if (!canPlayAudio) return
        claimPracticePlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = track.trackId,
                lineId = lineId,
                uri = uri,
                startMs = clip.startMs,
                endMs = clip.endMs,
                loop = false,
                purpose = PlaybackPurpose.AUDITION,
                speed = practicePreferences.speed,
            ),
        )
    }

    var previousAudioUri by remember(track.trackId) { mutableStateOf<String?>(null) }
    var audioSourceObserved by remember(track.trackId) { mutableStateOf(false) }
    LaunchedEffect(audioUri, canPlayAudio) {
        cancelBoundaryAudition()
        // Ticket 06: a reader opened by a notification tap (or a cold start)
        // observes the media source asynchronously. Its first missing emission
        // must not stop the line that is already playing in the background;
        // only an observed source that becomes blocked or changes does.
        val awaitingFirstSource =
            mediaSourceDataSource != null && !audioSourceObserved && audioUri == null
        val sourceChanged = audioSourceObserved && previousAudioUri != audioUri
        if (!awaitingFirstSource && (!canPlayAudio || sourceChanged) &&
            playbackState is PlaybackState.Previewing
        ) {
            stopPracticeAudio()
        }
        if (!awaitingFirstSource) {
            audioSourceObserved = true
            previousAudioUri = audioUri
        }
    }
    // Ticket 22 / P17, P19: with Waveform preferred, prepare this song's
    // recording as soon as it has a playable source, without waiting for the
    // editor to expand. Any other preferred layout stays idle until the editor
    // itself demands peaks, so a compact-only learner never pays for a decode.
    LaunchedEffect(waveformRepository, audioUri, practicePreferences.layout, canPlayAudio) {
        if (canPlayAudio) waveformRepository.prewarm(audioUri, practicePreferences.layout)
    }
    // Manual full-song playback, a user pause, stop and audio failures all
    // invalidate a queued boundary audition (P09).
    LaunchedEffect(playbackState) {
        when (playbackState) {
            is PlaybackState.PlayingMain,
            is PlaybackState.MainPaused,
            PlaybackState.Idle,
            -> cancelBoundaryAudition()
            is PlaybackState.Error -> {
                cancelBoundaryAudition()
                onPlaybackFailure()
            }
            else -> Unit
        }
    }
    LaunchedEffect(pendingAudition?.token) {
        val queued = pendingAudition ?: return@LaunchedEffect
        val waitMs = queued.dueAtMs - SystemClock.elapsedRealtime()
        if (waitMs > 0L) delay(waitMs)
        val range = auditionCoordinator.consume(queued.token, SystemClock.elapsedRealtime())
            ?: return@LaunchedEffect
        if (!practicePreferences.autoAudition || !canPlayAudio) return@LaunchedEffect
        if (queued.lineId == 0L || practiceLineId != queued.lineId) return@LaunchedEffect
        claimPracticePlayback()
        playback?.previewLine(
            PreviewRequest(
                trackId = track.trackId,
                lineId = queued.lineId,
                uri = audioUri,
                startMs = range.startMs,
                endMs = range.endMs,
                loop = false,
                purpose = PlaybackPurpose.AUDITION,
            ),
        )
    }
    val canSeekCurrentTrack = canPlayAudio && playbackState.mainTrackIdOrNull() == track.trackId
    val playbackPositionTrackId = playbackState.positionTrackId(contexts)
    val followPlaybackState = rememberSaveable(track.trackId) { mutableStateOf(focusedOccurrence == null) }
    var followPlayback by followPlaybackState
    var playbackPositionMs by remember(track.trackId) {
        mutableStateOf(
            if (playbackPositionTrackId == track.trackId) {
                playback?.mainPositionMs() ?: 0L
            } else {
                0L
            },
        )
    }
    var playbackDurationMs by remember(track.trackId) {
        mutableStateOf(
            if (playbackPositionTrackId == track.trackId) {
                (playback?.mainDurationMs() ?: 0L).takeIf { it > 0L }
                    ?: track.trackDurationMs ?: 0L
            } else {
                track.trackDurationMs ?: 0L
            },
        )
    }
    /**
     * Ticket 22 / P20: the practice bounds must not shrink while a preview is
     * playing. A preview briefly reports the player's own duration, but the
     * song's duration is the one the learner edits against; the player only
     * supplies a duration the library does not know.
     */
    val practiceDurationMs = track.trackDurationMs?.takeIf { it > 0L }
        ?: playbackDurationMs.takeIf { it > 0L }
    // Ticket 36: word/phrase timings are checked against the recording this
    // song currently points at. A relink refreshes recordingDurationMs without
    // rewriting any stored time; only when that source is unknown do we fall
    // back to the duration already used by the editor. A different song parked
    // in the player can never supply the bounds here on its own.
    val wordRangeDurationMs = recordingDurationMs?.takeIf { it > 0L }
        ?: practiceDurationMs

    /** Ticket 12: a word tap auditions the exact unit without guessing times. */
    fun auditionWordRange(start: Long, end: Long, loop: Boolean, readyHint: String) {
        cancelBoundaryAudition()
        // Ticket 36: check before any clamp so a 12–13 s word on an 8 s
        // recording is never trimmed to 7.950–8.000 s and sounded. A/B stay
        // put, the problem is explained, and no playback request is sent.
        val availability = checkPracticeWordRangeAgainstDuration(
            start, end, wordRangeDurationMs,
        )
        if (!availability.available) {
            availability.reason?.let { songWordHint = it }
            return
        }
        // P11: a successful audition restores the tap's normal hint, clearing
        // any stale "out of range" explanation a rejected earlier tap left.
        songWordHint = readyHint
        if (playback == null || audioUri == null || practiceLineId == 0L) return
        val max = wordRangeDurationMs ?: Long.MAX_VALUE
        if (max < 50L) return
        val safeStart = start.coerceIn(0L, max - 50L)
        val safeEnd = end.coerceIn(safeStart + 50L, max)
        practiceStartMs = safeStart
        practiceEndMs = safeEnd
        // The endpoint text fields must not keep a stale typed value.
        practiceDraftSyncEndpoint = null
        practiceDraftSyncVersion += 1L
        claimPracticePlayback()
        playback.previewLine(
            PreviewRequest(
                trackId = track.trackId,
                lineId = practiceLineId,
                uri = audioUri,
                startMs = safeStart,
                endMs = safeEnd,
                loop = loop,
                purpose = PlaybackPurpose.PRACTICE,
                speed = practicePreferences.speed,
                repeatCount = practicePreferences.repeatCount,
                gapMs = practicePreferences.gapMs,
            ),
        )
    }

    fun auditionWordCandidate(candidate: PracticeWordCandidate) {
        cancelBoundaryAudition()
        // Ticket 36: an alternative outside this recording cannot be auditioned.
        val availability = checkPracticeWordRangeAgainstDuration(
            candidate.startMs, candidate.endMs, wordRangeDurationMs,
        )
        if (!availability.available) {
            availability.reason?.let { songWordHint = it }
            return
        }
        // P11: this candidate is playable again; drop a stale "out of range"
        // explanation left when the linked recording was shorter.
        songWordHint = PRACTICE_WORD_HINT_START
        if (playback == null || audioUri == null || practiceLineId == 0L) return
        // A competing candidate is only played; the draft range stays put.
        claimPracticePlayback()
        playback.previewLine(
            PreviewRequest(
                trackId = track.trackId,
                lineId = practiceLineId,
                uri = audioUri,
                startMs = candidate.startMs,
                endMs = candidate.endMs,
                loop = false,
                purpose = PlaybackPurpose.AUDITION,
                speed = practicePreferences.speed,
                repeatCount = practicePreferences.repeatCount,
                gapMs = practicePreferences.gapMs,
            ),
        )
    }

    /**
     * Ticket 31: adopt a competing timing for the selected text. The pure
     * transition keeps the occurrence and UTF-16 span; mirroring its time into
     * A/B makes 试听, 循环 and 保存 use the chosen range. Nothing is persisted
     * here, so the clips, the candidate list and the lyric line are untouched.
     */
    fun chooseSongWordCandidate(candidate: PracticeWordCandidate) {
        cancelBoundaryAudition()
        // Ticket 36: an alternative outside this recording cannot be applied;
        // the selection, A/B and every stored timing stay untouched.
        val availability = checkPracticeWordRangeAgainstDuration(
            candidate.startMs, candidate.endMs, wordRangeDurationMs,
        )
        if (!availability.available) {
            availability.reason?.let { songWordHint = it }
            return
        }
        val chosen = applyPracticeWordCandidate(songWordGesture, candidate)
        songWordGesture = chosen
        val selection = chosen.selection ?: return
        val chosenStart = selection.startMs ?: return
        val chosenEnd = selection.endMs ?: return
        val max = wordRangeDurationMs ?: Long.MAX_VALUE
        if (max >= 50L) {
            practiceStartMs = chosenStart.coerceIn(0L, max - 50L)
            practiceEndMs = chosenEnd.coerceIn(practiceStartMs + 50L, max)
        } else {
            practiceStartMs = chosenStart
            practiceEndMs = chosenEnd
        }
        practiceDraftSyncEndpoint = null
        practiceDraftSyncVersion += 1L
        songWordHint = if (selection.estimated) {
            PRACTICE_WORD_HINT_ESTIMATE
        } else {
            PRACTICE_WORD_HINT_NEXT
        }
    }

    fun onSongWordTapped(index: Int) {
        val lineText = contexts?.getOrNull(selectedIndex)?.current?.normalizedText.orEmpty()
        val result = applyPracticeWordTap(songWordGesture, index, songWordTokenization.tokens, lineText)
        songWordGesture = result.gesture
        if (result.startMs != null && result.endMs != null) {
            val preview = playbackState as? PlaybackState.Previewing
            val looping = preview?.loop == true &&
                preview.purpose == PlaybackPurpose.PRACTICE &&
                preview.lineId == practiceLineId
            auditionWordRange(result.startMs, result.endMs, looping, result.hint)
        } else {
            // No time to audition; the guard never runs, so set the tap's hint
            // here (the stale out-of-range explanation must not survive).
            songWordHint = result.hint
        }
    }

    // Waveform playhead: the preview controller reports an offset within the
    // clipped range, so add the preview's absolute start. Polling is local to
    // the waveform and never drives lyric following or review scheduling.
    var waveformPlayheadMs by remember(track.trackId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(playbackState) {
        val preview = playbackState as? PlaybackState.Previewing
        if (preview == null ||
            preview.purpose !in setOf(
                PlaybackPurpose.PRACTICE,
                PlaybackPurpose.AUDITION,
                // Ticket 02: the collapsed single-line loop used to show the
                // playhead while it was a practice request.
                PlaybackPurpose.CURRENT_LINE,
            )
        ) {
            waveformPlayheadMs = null
            return@LaunchedEffect
        }
        while (isActive) {
            val current = playback?.state?.value as? PlaybackState.Previewing
            val offset = playback?.previewPositionMs()
            waveformPlayheadMs = current?.startMs?.let { start ->
                offset?.let { start + it } ?: start
            }
            delay(80L)
        }
    }
    // Relinking changes the source-specific duration and any derived visual
    // data (e.g. a waveform). Stop stale audio and invalidate the host so a
    // later decode cannot draw the previous recording's peaks.
    var previousRelinkDuration by remember(track.trackId) {
        mutableStateOf(recordingDurationMs)
    }
    var relinkDurationObserved by remember(track.trackId) {
        mutableStateOf(recordingDurationMs != null)
    }
    LaunchedEffect(recordingDurationMs) {
        // Ticket 06: a reader opened from a notification tap starts before the
        // song's duration is resolved; the first known duration is not a
        // relink and must not stop the line already playing in the background.
        if (recordingDurationMs != null || relinkDurationObserved) {
            if (relinkDurationObserved && previousRelinkDuration != recordingDurationMs) {
                cancelBoundaryAudition()
                // P11: a relink can make previously rejected words playable again.
                // Drop the stale "out of range" explanation instead of leaving a
                // misleading error after the longer recording is restored.
                songWordHint = PRACTICE_WORD_HINT_START
                if (playbackState is PlaybackState.Previewing) stopPracticeAudio()
            }
            relinkDurationObserved = true
            previousRelinkDuration = recordingDurationMs
        }
    }
    val lexemePracticeHost = remember(
        audioUri,
        canPlayAudio,
        playback,
        preferenceStore,
        activeContextPracticeKey,
        practiceDurationMs,
        recordingDurationMs,
        playbackState,
        track.trackId,
        practiceWordTimingSource,
        effectiveWordTimingSource,
        practiceClipDao,
        auditionCoordinator,
    ) {
        PracticeHost(
            uri = audioUri,
            wordTimingSource = effectiveWordTimingSource,
            audioAvailable = canPlayAudio,
            playback = playback,
            preferenceStore = preferenceStore,
            preferencesTransfer = practicePreferencesTransfer,
            activeKey = activeContextPracticeKey,
            onRequestOwnership = { key ->
                stopPracticeAudio()
                activeContextPracticeKey = key
            },
            // Ticket 32: a lexeme card uses the currently linked recording's
            // duration. The relink flow refreshes recordingDurationMs without
            // touching any stored range; lyric rows keep practiceDurationMs.
            trackDurationMs = recordingDurationMs?.takeIf { it > 0L } ?: practiceDurationMs,
            waveformLoader = practiceWaveformLoader,
            waveformRepository = waveformRepository,
            // Ticket 26: saving under a lexeme occurrence writes to the same
            // song clip library as the lyric rows and review. The chosen
            // occurrence/text span is filled in per card by LexemeContextExpansion.
            clipDao = practiceClipDao,
            clipSource = PRACTICE_CLIP_SOURCE_SONG,
            showMarkers = canPlayAudio &&
                (playbackState as? PlaybackState.PlayingMain)?.trackId == track.trackId,
            auditionCoordinator = auditionCoordinator,
        )
    }
    fun selectLineAtPlaybackPosition(positionMs: Long) {
        val availableLines = contexts ?: return
        if (availableLines.isEmpty()) return
        // Follow-playback must not jump the reading card while 精听 is open on
        // another line; that would collapse the expanded editor into neighbor rows.
        if (practiceLineId != 0L) return
        selectedIndex = activeLineIndexAt(availableLines, positionMs)
    }
    fun refreshTransportPosition(positionMs: Long) {
        playbackPositionMs = positionMs.coerceAtLeast(0L)
        playbackDurationMs = (playback?.mainDurationMs() ?: 0L).takeIf { it > 0L }
            ?: track.trackDurationMs ?: 0L
        if (followPlayback) selectLineAtPlaybackPosition(playbackPositionMs)
    }
    fun togglePlaybackFollowing() {
        followPlayback = !followPlayback
        if (followPlayback && playbackState.positionTrackId(contexts) == track.trackId) {
            refreshTransportPosition(playback?.mainPositionMs() ?: playbackPositionMs)
        }
    }
    fun seekPlayback(positionMs: Long) {
        // Read the coordinator's own state so a stale callable reference cannot
        // reject a seek after the transport becomes available.
        val controller = playback ?: return
        if (controller.state.value.mainTrackIdOrNull() != track.trackId) return
        controller.seekMain(positionMs)
        refreshTransportPosition(positionMs)
    }
    LaunchedEffect(track.trackId, playbackState, followPlayback, contexts, playback) {
        while (true) {
            val isPositionForCurrentTrack = playbackState.positionTrackId(contexts) == track.trackId
            val position = if (isPositionForCurrentTrack) {
                playback?.mainPositionMs() ?: 0L
            } else {
                0L
            }
            playbackPositionMs = position
            playbackDurationMs = if (isPositionForCurrentTrack) {
                (playback?.mainDurationMs() ?: 0L).takeIf { it > 0L }
                    ?: track.trackDurationMs ?: 0L
            } else {
                track.trackDurationMs ?: 0L
            }
            if (followPlayback &&
                (playbackState as? PlaybackState.PlayingMain)?.trackId == track.trackId
            ) {
                selectLineAtPlaybackPosition(position)
            }
            if ((playbackState as? PlaybackState.PlayingMain)?.trackId != track.trackId) break
            kotlinx.coroutines.delay(250)
        }
    }

    // Ticket 02: opening the song or switching its active version processes
    // only outstanding pending first-pass work for that exact version. A
    // previously upgraded, restored or completed version has no pending row
    // and is left unchanged; the service rechecks ownership and active state
    // inside the writer transaction.
    var extractionResult by remember(track.trackId) {
        mutableStateOf<LexemeExtractionResult?>(null)
    }
    // Ticket 11: when the rendered active snapshot changes to another version,
    // drop every screen-local pointer to the old lines together with their
    // highlights, drafts and pending auditions. Playback position itself is
    // preserved; follow-playback repositions highlighting in the new timing.
    var appliedVersion by remember(track.trackId) { mutableStateOf<String?>(null) }
    LaunchedEffect(displayedVersion) {
        val version = displayedVersion ?: return@LaunchedEffect
        val previous = appliedVersion
        if (previous != null && previous != version) {
            stopPracticeAudio()
            pendingAudition = null
            // Ticket 14/19: a pending or open external annotation preview
            // targets the old version; switching discards it (including an
            // armed open waiting for a snapshot) so stale work cannot attach.
            pendingExternalAnnotationOpen = false
            showExternalAnnotation = false
            externalTarget = null
            externalTargetLines = emptyList()
            activeContextPracticeKey = null
            selectedIndex = 0
            initialLineApplied = true
            revealSelectedContextOnLyricsOpen = false
            practiceLineId = 0L
            practiceStartMs = 0L
            practiceEndMs = 0L
            practiceFocusEnd = false
            practiceFullRange = false
            practiceMarkError = ""
            practiceDraftSyncEndpoint = null
            practiceDraftSyncVersion += 1L
            songWordGesture = PracticeWordGesture()
            songWordHint = PRACTICE_WORD_HINT_START
            expandedLexemeId = NO_EXPANDED_LEXEME
            reassignOccurrenceId = null
            hiddenTranslationLineIds = emptySet()
            temporaryRevealLineId = null
            // Ticket 19: the old line pointer belongs to the old timing. Keep
            // the same player and playhead, and reposition the highlight from
            // the current playback position against the new version's own
            // timing even when editing had paused follow-playback. An idle /
            // other Song position safely resolves to the first line.
            val newContexts = contexts
            if (newContexts != null && newContexts.isNotEmpty()) {
                selectedIndex = activeLineIndexAt(newContexts, playbackPositionMs)
            }
        }
        appliedVersion = version
    }
    LaunchedEffect(track.trackId, workVersion, lexemeExtraction) {
        extractionResult = null
        val version = workVersion ?: return@LaunchedEffect
        extractionResult = lexemeExtraction?.finishInitialPass(track.trackId, version)
    }

    // One flat, already ordered projection for the whole song. In lexeme mode
    // it feeds the browser; in lyrics mode it is collected only when the study
    // projection is wired (Ticket 15), because the full lyric list needs every
    // line's Occurrences to draw study underlines. null = not emitted yet.
    var trackLexemes by remember(track.trackId) {
        mutableStateOf<List<LineLexeme>?>(null)
    }
    LaunchedEffect(track.trackId, workVersion, lexemeDataSource, lexemeMode, studyMode) {
        val source = lexemeDataSource
        if ((!lexemeMode && !studyMode) || source == null) return@LaunchedEffect
        source.observeTrackLexemes(track.trackId).collect { trackLexemes = it }
    }
    // Ticket 11: only rows tagged with the currently displayed active version
    // may be rendered; an old-version emission never mixes into the new lines.
    val versionTrackLexemes = remember(trackLexemes, displayedVersion) {
        trackLexemes?.filter { it.belongsToVersion(displayedVersion) }
    }
    // Ticket 17: group once per emitted projection; the groups keep the
    // projection's line-then-offset order, i.e. the first appearance of each
    // entry in this song. A repeated word stays one card with all its
    // occurrences, and two identical spellings stay two cards.
    val orderedLexemes = remember(versionTrackLexemes) {
        versionTrackLexemes?.let { groupTrackLexemes(it) }
    }
    // Ticket 15: full-list underline spans come from the same active-version
    // projection, grouped by line identity (repeats keep separate spans).
    val lineLexemesByLine = remember(versionTrackLexemes) {
        versionTrackLexemes.orEmpty().groupBy { it.lyricLineId }
    }

    // Learner-owned content, collected only in lexeme mode (the lyric browser
    // never opened a full-song projection in T08 and stays that way). A lexeme
    // without content is simply absent from the map, which reads as "untouched".
    var userContent by remember(track.trackId) {
        mutableStateOf<Map<Long, LexemeUserContent>>(emptyMap())
    }
    LaunchedEffect(track.trackId, userContentRepository, lexemeMode) {
        val repository = userContentRepository
        if (!lexemeMode || repository == null) return@LaunchedEffect
        repository.observeTrackUserContent(track.trackId).collect { userContent = it }
    }
    var showHiddenLexemes by rememberSaveable(deepLinkKey) { mutableStateOf(false) }
    var initialHiddenApplied by remember(deepLinkKey) { mutableStateOf(false) }
    LaunchedEffect(userContent, track.initialLexemeId) {
        // A searched card must be visible even if the learner hid it earlier;
        // this only reveals the list, it never changes the hidden flag itself.
        if (!initialHiddenApplied && track.initialLexemeId != null &&
            userContent[track.initialLexemeId]?.hidden == true
        ) {
            showHiddenLexemes = true
            initialHiddenApplied = true
        }
    }
    // Hidden lexemes are removed from the list by default and can be shown again
    // to be un-hidden; the count is what makes that state discoverable.
    val hiddenLexemeCount = remember(orderedLexemes, userContent) {
        orderedLexemes.orEmpty().count { userContent[it.lexemeId]?.hidden == true }
    }
    val visibleLexemes = remember(orderedLexemes, userContent, showHiddenLexemes) {
        orderedLexemes.orEmpty().filter {
            showHiddenLexemes || userContent[it.lexemeId]?.hidden != true
        }
    }
    val lexemeListState = rememberLazyListState()
    var initialScrollApplied by remember(deepLinkKey) { mutableStateOf(false) }
    LaunchedEffect(visibleLexemes, track.initialLexemeId, lexemeListState) {
        val target = visibleLexemes.indexOfFirst { it.lexemeId == track.initialLexemeId }
        if (!initialScrollApplied && track.initialLexemeId != null && target >= 0) {
            lexemeListState.scrollToItem(target)
            initialScrollApplied = true
        }
    }
    val scope = rememberCoroutineScope()
    val cardActions = remember(userContentRepository, lexemeLibraryRepository, scope) {
        userContentRepository?.let { repository ->
            LexemeCardActions(
                setNote = { lexemeId, note ->
                    scope.launch { repository.setNote(lexemeId, note) }
                },
                setFamiliarity = { lexemeId, familiarity ->
                    scope.launch { repository.setFamiliarity(lexemeId, familiarity) }
                },
                setHidden = { lexemeId, hidden ->
                    scope.launch { repository.setHidden(lexemeId, hidden) }
                    // A hidden card leaves the list, so it must not stay expanded.
                    if (hidden && expandedLexemeId == lexemeId) {
                        expandedLexemeId = NO_EXPANDED_LEXEME
                    }
                },
                addTag = { lexemeId, name ->
                    scope.launch { repository.addTag(lexemeId, name) }
                },
                removeTag = { lexemeId, name ->
                    scope.launch { repository.removeTag(lexemeId, name) }
                },
                setMeaningOverride = { lexemeId, value ->
                    scope.launch {
                        repository.setOverride(lexemeId, UserOverrideField.MEANING, value)
                    }
                },
                setOverride = { lexemeId, field, value ->
                    scope.launch {
                        runCatching { repository.setOverride(lexemeId, field, value) }
                    }
                },
                clearOverride = { lexemeId, field ->
                    scope.launch { runCatching { repository.clearOverride(lexemeId, field) } }
                },
                setRecallCue = { lexemeId, cue ->
                    lexemeLibraryRepository?.let { library ->
                        scope.launch { runCatching { library.setRecallCue(lexemeId, cue) } }
                    }
                },
            )
        }
    }

    // Leaving the surface must never leave a preview playing in the background.
    DisposableEffect(playback) {
        onDispose {
            cancelBoundaryAudition()
            stopPracticeAudio()
            // The example reader borrows the parked player from the originating reader.
            if (focusedOccurrence == null) playback?.release()
        }
    }
    // Ticket 17: a headword recording is foreground-only, so leaving the reader
    // ends it. Ticket 18: a ready recording parks the song, so a boundary
    // audition queued on this screen belongs to the playback it replaced.
    DisposableEffect(lexemePronunciation) {
        onDispose { lexemePronunciation?.stop() }
    }
    DisposableEffect(playback, lexemePronunciation) {
        val handoffListener: (PlaybackInterruption) -> Unit = { reason ->
            if (reason == PlaybackInterruption.PRONUNCIATION_HANDOFF) cancelBoundaryAudition()
        }
        playback?.addPlaybackInterruptionListener(handoffListener)
        onDispose { playback?.removePlaybackInterruptionListener(handoffListener) }
    }
    val currentBackgroundAvailable = rememberUpdatedState(backgroundPlaybackAvailable)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, playback, contexts, lexemePronunciation) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                // Ticket 08: foreground controls return explicitly; no audio
                // starts until the learner asks for it.
                playback?.setReaderOffScreen(false)
                // Ticket 06: returning to the reader shows the line that is
                // playing, including one reached from the notification or the
                // headphones while the screen was away.
                selectPlayingCurrentLine(contexts)
            }
            if (event == Lifecycle.Event.ON_STOP) {
                // Ticket 18: headword speech is foreground-only, so backgrounding
                // the app or locking the screen ends it. The existing song policy
                // below still applies untouched.
                lexemePronunciation?.cancel()
                // Ticket 08: withdraw off-screen session controls before the
                // unavailable fallback parks the song or stops the line.
                playback?.setReaderOffScreen(true)
                // Ticket 05: a pending boundary audition only makes sense on
                // screen and never survives leaving the foreground.
                cancelBoundaryAudition()
                val available = currentBackgroundAvailable.value()
                when (val state = playback?.state?.value) {
                    is PlaybackState.Previewing -> {
                        val decision = BackgroundPlaybackPolicy.decide(
                            BackgroundPlaybackSubject.Line(state.purpose),
                            backgroundAvailable = available,
                        )
                        // Only the reader's current line may continue; practice,
                        // auditions, ordinary previews and the unavailable case
                        // stop exactly as before. Draft, focus, speed, repeat
                        // plan, selection and clips are never touched here.
                        if (decision == BackgroundPlaybackDecision.STOP) stopPracticeAudio()
                    }
                    is PlaybackState.PlayingMain -> {
                        val decision = BackgroundPlaybackPolicy.decide(
                            BackgroundPlaybackSubject.FullSong,
                            backgroundAvailable = available,
                        )
                        // Without a notification or service the song must not
                        // keep sounding off screen; it stays parked at its position.
                        if (decision == BackgroundPlaybackDecision.STOP) playback?.pauseMain()
                    }
                    else -> Unit
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TrackDetailHeader(
            identity = track,
            exportMenuExpanded = exportMenuExpanded,
            onExportMenuExpandedChange = { exportMenuExpanded = it },
            onExportGrammar = { showGrammarExport = true },
            onExportAnkiCsv = { showAnkiExport = true },
            hasUserContentTransfer = userContentRepository != null,
            onTransferUserContent = { showUserTransfer = true },
            hasAnkiCsvExport = interopExportSource != null,
            hasPracticeClips = practiceClipDao != null,
            onOpenPracticeClips = { showClipList = true },
            onOpenExternalAnnotation = ::openExternalAnnotation,
            onOpenPracticeSettings = ::openPracticeSettings,
            onOpenLyricManagement = onOpenLyricManagement,
            onOpenReextractionPreview = { onOpenReextractionPreview(displayedVersion) },
            onOpenLearningScope = openLearningScope,
            onRelinkAudio = onRelinkAudio,
            onBack = {
                stopPracticeAudio()
                if (focusedOccurrence == null) playback?.release()
                onBack()
            },
        )
        if (showExternalAnnotation) {
            val target = externalTarget
            val liveLines = contexts.orEmpty().map { it.current }
            ExternalAnnotationDialog(
                track = track,
                lines = externalTargetLines.ifEmpty { liveLines },
                lexemes = externalLexemes,
                studyRows = studyScopeRows,
                clipboard = externalPromptClipboard,
                documentSource = externalDocumentSource,
                playback = playback,
                audioUri = audioUri,
                clipDao = practiceClipDao,
                existingClips = clips,
                targetVersionUuid = target?.versionUuid.orEmpty(),
                recordingRevision = target?.recordingRevision,
                targetDurationMs = target?.durationMs,
                applyGuard = externalAnnotationApplyGuard,
                onDismiss = { closeExternalAnnotation() },
            )
        }
        statusContent()
        if (showUserTransfer && userContentRepository != null) {
            UserContentTransferDialog(
                track = track,
                repository = userContentRepository,
                importSource = userContentTransferImportSource,
                onDismiss = { showUserTransfer = false },
            )
        }
        if (showGrammarExport) {
            Dialog(onDismissRequest = { showGrammarExport = false }) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = { showGrammarExport = false },
                            modifier = Modifier.testTag("grammar_export_close"),
                        ) { Text("关闭") }
                        GrammarPackExportControls(
                            track = track,
                            versionUuid = displayedVersion,
                            lyricLines = contexts?.map { it.current },
                            now = now,
                            sink = grammarPackSink,
                            hasPack = grammarPack != null,
                            onDeletePack = { onDeleteGrammarPack(displayedVersion) },
                        )
                    }
                }
            }
        }
        if (showAnkiExport && interopExportSource != null) {
            Dialog(onDismissRequest = { showAnkiExport = false }) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 520.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = { showAnkiExport = false },
                            modifier = Modifier.testTag("anki_csv_export_close"),
                        ) { Text("关闭") }
                        AnkiCsvExportControls(
                            source = remember(interopExportSource, track.trackId) {
                                com.lyricautopsy.app.interop.TrackScopedAnkiCsvExportSource(
                                    source = interopExportSource,
                                    trackId = track.trackId,
                                )
                            },
                            sink = ankiCsvSink,
                        )
                    }
                }
            }
        }
        if (showPracticeSettings) {
            PracticeSettingsDialog(
                preferences = practicePreferences,
                onChangeLayout = { selectPracticeLayout(it) },
                onChangeDragStep = { preferenceStore.setDragStepMs(it) },
                onChangeNudgeStep = { preferenceStore.setNudgeStepMs(it) },
                onChangeAutoAudition = { preferenceStore.setAutoAudition(it) },
                onChangeSpeed = { preferenceStore.setSpeed(it) },
                onChangeRepeatCount = { preferenceStore.setRepeatCount(it) },
                onChangeGapMs = { preferenceStore.setGapMs(it) },
                onReset = ::resetPracticePreferences,
                onApplyPreferences = preferenceStore::applyAll,
                onBeforeLayoutApply = ::prepareLayoutApply,
                onDismiss = { showPracticeSettings = false },
                preferencesTransfer = practicePreferencesTransfer,
            )
        }
        val packMissing = extractionResult as? LexemeExtractionResult.LanguagePackNotInstalled
        val lines = contexts
        CompositionLocalProvider(
            LocalSelectionClipboard provides selectionClipboard,
            LocalSelectionCreateHost provides selectionCreateHost,
            LocalSelectionCoordinator provides selectionCoordinator,
        ) {
        if (lexemeMode) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                TrackDetailModeSwitch(
                    lexemeMode = true,
                    lexemeCount = trackScopeSummary?.totalLexemes,
                    onSelectMode = { requested ->
                        if (!requested) {
                            stopPracticeAudio()
                            expandedLexemeId = NO_EXPANDED_LEXEME
                            lexemeMode = false
                        }
                    },
                )
                if (studyMode) {
                    StudyReaderControls(
                        summary = trackScopeSummary,
                        markersEnabled = markersEnabled,
                        onMarkersEnabledChange = studyMarkerStore::setMarkersEnabled,
                        onOpenScope = openLearningScope,
                    )
                }
                // Ticket 17 · layout A: the transport stays above the card list,
                // so playback never scrolls away while listening to a headword.
                // At large text it converges too, keeping cards reachable.
                TrackPlaybackBar(
                    track = track,
                    decision = healthDecision,
                    hasMediaSource = mediaSource != null,
                    audioUri = audioUri,
                    playback = playback,
                    state = playbackState,
                    followPlayback = followPlayback,
                    positionMs = playbackPositionMs,
                    durationMs = playbackDurationMs,
                    seekEnabled = canSeekCurrentTrack,
                    onToggleFollow = ::togglePlaybackFollowing,
                    onSeek = ::seekPlayback,
                    onRelinkAudio = onRelinkAudio,
                    compact = LocalDensity.current.fontScale >= 1.3f,
                )
                val rows = versionTrackLexemes
                LexemeBrowserSection(
                        modifier = Modifier.weight(1f),
                        lexemes = visibleLexemes,
                        totalLexemeCount = orderedLexemes.orEmpty().size,
                        hiddenLexemeCount = hiddenLexemeCount,
                        showHiddenLexemes = showHiddenLexemes,
                        onToggleShowHidden = { showHiddenLexemes = it },
                        userContent = userContent,
                        studyRowsById = studyRowsById,
                        cardActions = cardActions,
                        userContentRepository = userContentRepository,
                        importedFieldsLookup = importedFieldsLookup,
                        grammarPack = grammarPack,
                        grammarState = grammarState,
                        pronunciation = lexemePronunciation,
                        pronunciationPreferences = lexemePronunciationPreferences,
                        // The line the reader is on keeps its card's speaker marked.
                        activeLineId = contexts
                            ?.getOrNull(
                                selectedIndex.coerceIn(0, contexts.lastIndex.coerceAtLeast(0)),
                            )
                            ?.current
                            ?.lyricLineId,
                        onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                        onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                        onOpenLexemeDetail = lookupHandler?.let { handler ->
                            { lexemeId -> handler(LexemeLookupTarget(lexemeId)) }
                        },
                        expandedLexemeId = expandedLexemeId,
                        listState = lexemeListState,
                        emptyMessage = when {
                            rows == null -> "正在加载词条…"
                            rows.isEmpty() ->
                                "本曲暂无可浏览的词条：需要带 LRC 的歌词与对应语言包。"
                            else -> null
                        },
                        emptyTag = when {
                            rows == null -> "lexemes_loading"
                            rows.isEmpty() -> "lexemes_empty"
                            else -> "lexemes_all_hidden"
                        },
                        onToggleExpanded = { lexemeId ->
                            val nextExpanded = if (expandedLexemeId == lexemeId) {
                                NO_EXPANDED_LEXEME
                            } else {
                                lexemeId
                            }
                            if (activeContextPracticeKey != null || nextExpanded != expandedLexemeId) {
                                activeContextPracticeKey = null
                                stopPracticeAudio()
                            }
                            expandedLexemeId = nextExpanded
                        },
                        canPlayLine = canPlayAudio,
                        previewingLineId = (playbackState as? PlaybackState.Previewing)?.lineId,
                        onPlayLine = { occurrence ->
                            val previewing =
                                (playbackState as? PlaybackState.Previewing)?.lineId ==
                                    occurrence.lyricLineId
                            when {
                                previewing -> stopPracticeAudio()
                                playback != null && audioUri != null &&
                                    occurrence.lineEndMs > occurrence.lineStartMs -> {
                                    claimPracticePlayback()
                                    playback.previewLine(
                                        PreviewRequest(
                                            trackId = track.trackId,
                                            lineId = occurrence.lyricLineId,
                                            uri = audioUri,
                                            startMs = occurrence.lineStartMs,
                                            endMs = occurrence.lineEndMs,
                                            loop = false,
                                        ),
                                    )
                                }
                            }
                        },
                        practiceHost = lexemePracticeHost,
                        practiceTrackId = track.trackId,
                        onReassignOccurrence = occurrenceReassignmentRepository?.let {
                            { occurrence: LineLexeme ->
                                reassignOccurrenceId = occurrence.occurrenceId
                            }
                        },
                        onBackToLyrics = { occurrence ->
                            val activeContexts = contexts.orEmpty()
                            // Ticket 11: resolve by exact line identity in the
                            // active snapshot. A stale occurrence from an
                            // inactive/deleted version returns to the current
                            // Song's first active line instead of picking a
                            // line by ordinal.
                            val located = activeLineIndexForId(
                                activeContexts,
                                occurrence.lyricLineId,
                            )
                            selectedIndex = located ?: 0
                            revealSelectedContextOnLyricsOpen = located != null
                            expandedLexemeId = NO_EXPANDED_LEXEME
                            lexemeMode = MODE_LYRICS
                        },
                        footerContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (packMissing != null) {
                                    Text(
                                        text = "${packMissing.language.displayName}歌词暂不提取词条：" +
                                            "${packMissing.language.displayName}语言包未安装。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("lexeme_pack_missing"),
                                    )
                                }
                                if (grammarHints.isNotEmpty()) {
                                    GrammarHintSection(
                                        hints = grammarHints,
                                        state = grammarState,
                                        onToggleHidden = { hint ->
                                            onToggleGrammarHintHidden(hint, displayedVersion)
                                        },
                                        scrollable = false,
                                    )
                                }
                            }
                        },
                    )
            }
        } else {
            TrackDetailLyricsMode(
                track = track,
                lines = lines,
                selectedIndexState = selectedIndexState,
                practiceLineIdState = practiceLineIdState,
                practiceStartMsState = practiceStartMsState,
                practiceEndMsState = practiceEndMsState,
                practiceFocusEndState = practiceFocusEndState,
                practiceFullRangeState = practiceFullRangeState,
                practiceMarkErrorState = practiceMarkErrorState,
                practiceDraftSyncVersionState = practiceDraftSyncVersionState,
                practiceDraftSyncEndpointState = practiceDraftSyncEndpointState,
                songWordGestureState = songWordGestureState,
                songWordHintState = songWordHintState,
                revealSelectedContextOnLyricsOpenState = revealSelectedContextOnLyricsOpenState,
                lexemeModeState = lexemeModeState,
                expandedLexemeIdState = expandedLexemeIdState,
                pendingAuditionState = pendingAuditionState,
                followPlaybackState = followPlaybackState,
                onLookup = lookupHandler,
                focusedOccurrence = effectiveFocusedOccurrence,
                studyMode = studyMode,
                markersEnabled = markersEnabled,
                markedLexemeIds = markedLexemeIds,
                lineLexemesByLine = lineLexemesByLine,
                lexemeDataSource = lexemeDataSource,
                translationUi = translationUi,
                onToggleTranslation = onToggleTranslation,
                onToggleShowTranslations = onToggleShowTranslations,
                healthDecision = healthDecision,
                mediaSource = mediaSource,
                audioUri = audioUri,
                playback = playback,
                playbackState = playbackState,
                playbackPositionMs = playbackPositionMs,
                playbackDurationMs = playbackDurationMs,
                canSeekCurrentTrack = canSeekCurrentTrack,
                onToggleFollow = ::togglePlaybackFollowing,
                onSeek = ::seekPlayback,
                onRelinkAudio = onRelinkAudio,
                trackScopeSummary = trackScopeSummary,
                studyMarkerStore = studyMarkerStore,
                openLearningScope = openLearningScope,
                packMissing = packMissing,
                practiceDurationMs = practiceDurationMs,
                canPlayAudio = canPlayAudio,
                waveformPlayheadMs = waveformPlayheadMs,
                practiceWaveformLoader = practiceWaveformLoader,
                waveformRepository = waveformRepository,
                selectPracticeLayout = ::selectPracticeLayout,
                effectiveWordTimingSource = effectiveWordTimingSource,
                songWordTokenization = songWordTokenization,
                onSongWordTapped = ::onSongWordTapped,
                auditionWordCandidate = ::auditionWordCandidate,
                chooseSongWordCandidate = ::chooseSongWordCandidate,
                practicePreferences = practicePreferences,
                preferenceStore = preferenceStore,
                openPracticeSettings = ::openPracticeSettings,
                cancelBoundaryAudition = ::cancelBoundaryAudition,
                stopPracticeAudio = ::stopPracticeAudio,
                claimPracticePlayback = ::claimPracticePlayback,
                auditionCoordinator = auditionCoordinator,
                practiceClipDao = practiceClipDao,
                prepareClipSave = ::prepareClipSave,
                recordingDurationMs = recordingDurationMs,
            )
        }
        }
        }
    val pendingSelectionPrefill = selectionPrefillState.value
    if (pendingSelectionPrefill != null && lexemeLibraryRepository != null) {
        SelectionNewLexemeDialog(
            prefill = pendingSelectionPrefill,
            repository = lexemeLibraryRepository,
            onCancel = { selectionPrefillState.value = null },
            onCreated = { selectionPrefillState.value = null },
        )
    }
    if (showClipSave && practiceClipDao != null) {
        PracticeClipSaveDialog(
            rangeLabel = "片段范围 ${formatEditorTime(practiceStartMs)} – " +
                "${formatEditorTime(practiceEndMs)} · " +
                formatPracticeClipDuration(practiceEndMs - practiceStartMs),
            initialName = clipSaveName,
            onDismiss = {
                // Cancelling keeps the draft untouched and writes nothing.
                showClipSave = false
            },
            onConfirm = ::confirmClipSave,
        )
    }
    if (showClipList && practiceClipDao != null) {
        PracticeClipListDialog(
            title = track.displayTitle,
            clips = clips,
            onDismiss = { showClipList = false },
            onAudition = ::auditionClip,
            onReopen = ::reopenClip,
            // Kept as a helper call so the compiler emits a plain result
            // register instead of a merge branch in this large composable
            // (ART on API 32 rejects an equivalent ternary merge in the DEX).
            audioUnavailableReason = clipListAudioUnavailableReason(canPlayAudio),
            relinkFeedback = relinkFeedbackText,
            onRelinkAudio = onRelinkAudio,
            clipIssue = ::clipIssue,
            onRename = ::renameClip,
            onDelete = ::deleteClip,
        )
    }
    val openScopeLanguage = scopeLanguage
    if (openScopeLanguage != null && scopeRepository != null) {
        LearningScopeDialog(
            repository = scopeRepository,
            initialLanguage = openScopeLanguage,
            onDismiss = { scopeLanguage = null },
        )
    }
    val openReassignmentId = reassignOccurrenceId
    if (openReassignmentId != null && occurrenceReassignmentRepository != null) {
        OccurrenceReassignmentDialog(
            trackId = track.trackId,
            versionUuid = displayedVersion,
            initialOccurrenceId = openReassignmentId,
            source = occurrenceReassignmentRepository,
            lexemeLibraryRepository = lexemeLibraryRepository,
            onDismiss = { reassignOccurrenceId = null },
        )
    }
}


@Composable
private fun ColumnScope.TrackDetailLyricsMode(
    track: TrackDetailIdentity,
    lines: List<LyricLineContext>?,
    selectedIndexState: MutableState<Int>,
    practiceLineIdState: MutableState<Long>,
    practiceStartMsState: MutableState<Long>,
    practiceEndMsState: MutableState<Long>,
    practiceFocusEndState: MutableState<Boolean>,
    practiceFullRangeState: MutableState<Boolean>,
    practiceMarkErrorState: MutableState<String>,
    practiceDraftSyncVersionState: MutableState<Long>,
    practiceDraftSyncEndpointState: MutableState<Boolean?>,
    songWordGestureState: MutableState<PracticeWordGesture>,
    songWordHintState: MutableState<String>,
    revealSelectedContextOnLyricsOpenState: MutableState<Boolean>,
    lexemeModeState: MutableState<Boolean>,
    expandedLexemeIdState: MutableState<Long>,
    pendingAuditionState: MutableState<PendingAudition?>,
    followPlaybackState: MutableState<Boolean>,
    onLookup: ((LexemeLookupTarget) -> Unit)?,
    focusedOccurrence: Long?,
    studyMode: Boolean,
    markersEnabled: Boolean,
    markedLexemeIds: Set<Long>,
    lineLexemesByLine: Map<Long, List<LineLexeme>>,
    lexemeDataSource: LexemeDataSource?,
    translationUi: TranslationUiState,
    onToggleTranslation: (Long) -> Unit,
    onToggleShowTranslations: () -> Unit,
    healthDecision: MediaHealthDecision,
    mediaSource: MediaSourceEntity?,
    audioUri: String?,
    playback: PlaybackController?,
    playbackState: PlaybackState,
    playbackPositionMs: Long,
    playbackDurationMs: Long,
    canSeekCurrentTrack: Boolean,
    onToggleFollow: () -> Unit,
    onSeek: (Long) -> Unit,
    onRelinkAudio: (() -> Unit)?,
    trackScopeSummary: TrackScopeSummary?,
    studyMarkerStore: StudyMarkerPreferenceStore,
    openLearningScope: (() -> Unit)?,
    packMissing: LexemeExtractionResult.LanguagePackNotInstalled?,
    practiceDurationMs: Long?,
    canPlayAudio: Boolean,
    waveformPlayheadMs: Long?,
    practiceWaveformLoader: PracticeWaveformLoader?,
    waveformRepository: PracticeWaveformRepository?,
    selectPracticeLayout: (PracticeLayout) -> Unit,
    effectiveWordTimingSource: PracticeWordTimingSource,
    songWordTokenization: PracticeTokenization,
    onSongWordTapped: (Int) -> Unit,
    auditionWordCandidate: (PracticeWordCandidate) -> Unit,
    chooseSongWordCandidate: (PracticeWordCandidate) -> Unit,
    practicePreferences: PracticePreferences,
    preferenceStore: PracticePreferencesStore,
    openPracticeSettings: () -> Unit,
    cancelBoundaryAudition: () -> Unit,
    stopPracticeAudio: () -> Unit,
    claimPracticePlayback: () -> Unit,
    auditionCoordinator: PracticeAuditionCoordinator,
    practiceClipDao: PracticeClipDao?,
    prepareClipSave: () -> Unit,
    recordingDurationMs: Long?,
) {
    var selectedIndex by selectedIndexState
    var practiceLineId by practiceLineIdState
    var practiceStartMs by practiceStartMsState
    var practiceEndMs by practiceEndMsState
    var practiceFocusEnd by practiceFocusEndState
    var practiceFullRange by practiceFullRangeState
    var practiceMarkError by practiceMarkErrorState
    var practiceDraftSyncVersion by practiceDraftSyncVersionState
    var practiceDraftSyncEndpoint by practiceDraftSyncEndpointState
    var songWordGesture by songWordGestureState
    var songWordHint by songWordHintState
    var revealSelectedContextOnLyricsOpen by revealSelectedContextOnLyricsOpenState
    var lexemeMode by lexemeModeState
    var expandedLexemeId by expandedLexemeIdState
    var pendingAudition by pendingAuditionState
    var followPlayback by followPlaybackState
            val lineContexts = lines.orEmpty()
            // Ticket 17 · layout A: the fixed transport and the pinned current
            // line converge at enlarged text or when the reader itself is short,
            // so the list keeps a usable viewport. A full-height reader at 1.0×
            // keeps the complete storyboard-A presentation.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
            val compactFixed = LocalDensity.current.fontScale >= 1.3f ||
                maxHeight < 640.dp
            LyricLineBrowser(
                onLookup = onLookup,
                focusedOccurrence = focusedOccurrence,
                studyMode = studyMode,
                showStudyMarkers = studyMode && markersEnabled,
                markedLexemeIds = markedLexemeIds,
                lineLexemesByLine = lineLexemesByLine,
                modifier = Modifier.fillMaxSize(),
                compactFixed = compactFixed,
                // Ticket 17 · layout A: waveform and transport stay above the
                // current lyric, its translation and the line list.
                topContent = {
                    TrackPlaybackBar(
                        track = track,
                        decision = healthDecision,
                        hasMediaSource = mediaSource != null,
                        audioUri = audioUri,
                        playback = playback,
                        state = playbackState,
                        followPlayback = followPlayback,
                        positionMs = playbackPositionMs,
                        durationMs = playbackDurationMs,
                        seekEnabled = canSeekCurrentTrack,
                        onToggleFollow = onToggleFollow,
                        onSeek = onSeek,
                        onRelinkAudio = onRelinkAudio,
                        showDiagnostics = false,
                        compact = compactFixed,
                    )
                },
                contexts = lines,
                lexemeDataSource = lexemeDataSource,
                // A shrinking line list can leave the saved index past the end.
                selectedIndex = selectedIndex.coerceIn(
                    0,
                    (lineContexts.lastIndex).coerceAtLeast(0),
                ),
                revealSelectedContextOnOpen = revealSelectedContextOnLyricsOpen,
                onSelectedContextRevealed = { revealSelectedContextOnLyricsOpen = false },
                translationUi = translationUi,
                onToggleTranslation = onToggleTranslation,
                onToggleShowTranslations = onToggleShowTranslations,
                headerContent = {
                    // Ticket 17: the transport's diagnostics live in the body so
                    // the pinned controls stay short above the current lyric.
                    TrackPlaybackDiagnostics(
                        decision = healthDecision,
                        hasMediaSource = mediaSource != null,
                        state = playbackState,
                    )
                    TrackDetailModeSwitch(
                        lexemeMode = false,
                        lexemeCount = trackScopeSummary?.totalLexemes,
                        onSelectMode = { requested ->
                            if (requested) {
                                stopPracticeAudio()
                                expandedLexemeId = NO_EXPANDED_LEXEME
                                lexemeMode = true
                            }
                        },
                    )
                    if (studyMode) {
                        StudyReaderControls(
                            summary = trackScopeSummary,
                            markersEnabled = markersEnabled,
                            onMarkersEnabledChange = studyMarkerStore::setMarkersEnabled,
                            onOpenScope = openLearningScope,
                        )
                    }
                    if (packMissing != null) {
                        Text(
                            text = "${packMissing.language.displayName}歌词暂不提取词条：" +
                                "${packMissing.language.displayName}语言包未安装。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("lexeme_pack_missing"),
                        )
                    }
                },
                // Selecting another line is the collapse-equivalent for this
                // ticket: audio and the visible current line stay one object.
                // (The prototype's "collapse the context card" control does not
                // exist yet, so selection change and page exit stand in for it.)
                onSelectIndex = { index ->
                    followPlayback = false
                    cancelBoundaryAudition()
                    if (index != selectedIndex) {
                        stopPracticeAudio()
                        practiceLineId = 0L
                        selectedIndex = index
                    }
                },
                // Prototype rule: previewing a line must also show that line as
                // the current one. Setting the selection directly (instead of
                // going through onSelectIndex) keeps the "select = stop preview"
                // rule from cancelling the preview that was just started.
                onPreviewLine = { index ->
                    cancelBoundaryAudition()
                    val line = lineContexts[index].current
                    val preview = playbackState as? PlaybackState.Previewing
                    // Ticket 02: the reader's 原句 carries the current-line
                    // purpose whether or not 精听 is open, so one state covers
                    // its stop/playing indicator again.
                    val previewing = preview?.lineId == line.lyricLineId &&
                        preview.purpose.isReaderPreview()
                    when {
                        previewing -> stopPracticeAudio()
                        playback != null && audioUri != null -> {
                            if (index != selectedIndex) practiceLineId = 0L
                            selectedIndex = index
                            claimPracticePlayback()
                            playback.previewLine(
                                PreviewRequest(
                                    trackId = track.trackId,
                                    lineId = line.lyricLineId,
                                    uri = audioUri,
                                    startMs = line.startTimeMs,
                                    endMs = line.endTimeMs,
                                    loop = false,
                                    purpose = PlaybackPurpose.CURRENT_LINE,
                                ),
                            )
                        }
                    }
                },
                trackDurationMs = practiceDurationMs,
                canPlayAudio = canPlayAudio,
                playbackState = playbackState,
                practiceLineId = practiceLineId,
                practiceStartMs = practiceStartMs,
                practiceEndMs = practiceEndMs,
                practiceFocusEnd = practiceFocusEnd,
                practiceFullRange = practiceFullRange,
                onTogglePracticeFullRange = { practiceFullRange = !practiceFullRange },
                showPracticeMarkers = canPlayAudio &&
                    (playbackState as? PlaybackState.PlayingMain)?.trackId == track.trackId,
                practiceMarkError = practiceMarkError,
                practiceDraftSyncVersion = practiceDraftSyncVersion,
                practiceDraftSyncEndpoint = practiceDraftSyncEndpoint,
                dragStepMs = practicePreferences.dragStepMs,
                nudgeStepMs = practicePreferences.nudgeStepMs,
                practiceLayout = practicePreferences.layout,
                practiceAudioUri = audioUri,
                waveformPlayheadMs = waveformPlayheadMs,
                waveformLoader = practiceWaveformLoader,
                waveformRepository = waveformRepository,
                onSelectPracticeLayout = selectPracticeLayout,
                wordTimingSource = effectiveWordTimingSource,
                wordGesture = songWordGesture,
                wordHint = songWordHint,
                wordTokenization = songWordTokenization,
                onWordTap = onSongWordTapped,
                onWordCandidateAudition = auditionWordCandidate,
                onWordCandidateChoose = chooseSongWordCandidate,
                onManualWordEdit = { songWordGesture = songWordGesture.afterManualEdit() },
                onWordReset = {
                    songWordGesture = PracticeWordGesture()
                    songWordHint = PRACTICE_WORD_HINT_START
                },
                practiceSpeed = practicePreferences.speed,
                practiceRepeatCount = practicePreferences.repeatCount,
                practiceGapMs = practicePreferences.gapMs,
                onChangePracticeSpeed = { preferenceStore.setSpeed(it) },
                onChangePracticeRepeatCount = { preferenceStore.setRepeatCount(it) },
                onChangePracticeGapMs = { preferenceStore.setGapMs(it) },
                practiceAutoAudition = practicePreferences.autoAudition,
                onChangePracticeAutoAudition = { preferenceStore.setAutoAudition(it) },
                onOpenPracticeSettings = openPracticeSettings,
                onMarkPracticeEndpoint = { endEndpoint ->
                    // Read the coordinator's live absolute clock only while this
                    // exact song owns main playback. Preview clocks never mark a range.
                    val main = playback?.state?.value as? PlaybackState.PlayingMain
                    if (canPlayAudio && main?.trackId == track.trackId) {
                        val position = playback.mainPositionMs()
                        val knownDuration = (playback.mainDurationMs().takeIf { it > 0L }
                            ?: track.trackDurationMs?.takeIf { it > 0L })
                        val boundedStart = knownDuration?.takeIf { it >= 50L }
                            ?.let { practiceStartMs.coerceIn(0L, it - 50L) }
                            ?: practiceStartMs
                        val boundedEnd = knownDuration?.takeIf { it >= 50L }
                            ?.let { practiceEndMs.coerceIn(boundedStart + 50L, it) }
                            ?: practiceEndMs
                        val nextStart = if (endEndpoint) boundedStart else position
                        val nextEnd = if (endEndpoint) position else boundedEnd
                        practiceMarkError = when {
                            position < 0L -> "无法读取当前歌曲的播放位置。"
                            knownDuration != null && knownDuration < 50L ->
                                "音频时间短于 0.050 秒，无法创建片段。"
                            knownDuration != null && position > knownDuration ->
                                "标记超出音频时长 ${formatEditorTime(knownDuration)}。"
                            nextEnd - nextStart < 50L ->
                                if (endEndpoint) "终点需比起点至少晚 0.050 秒。"
                                else "起点需比终点至少早 0.050 秒。"
                            else -> ""
                        }
                        if (practiceMarkError.isEmpty()) {
                            practiceStartMs = nextStart
                            practiceEndMs = nextEnd
                            practiceFocusEnd = endEndpoint
                            practiceDraftSyncEndpoint = endEndpoint
                            practiceDraftSyncVersion += 1L
                        }
                    }
                },
                onPracticeFocusEnd = { practiceFocusEnd = it },
                onOpenPractice = { line ->
                    cancelBoundaryAudition()
                    followPlayback = false
                    songWordGesture = PracticeWordGesture()
                    songWordHint = PRACTICE_WORD_HINT_START
                    // Expanding over an ordinary preview would otherwise hide
                    // its only stop action. Stop a same-line preview first;
                    // full-song playback is left alone.
                    if (playbackState is PlaybackState.Previewing) {
                        stopPracticeAudio()
                    }
                    val timing = LyricTimingLayers.from(line).normalized
                    practiceLineId = line.lyricLineId
                    practiceFullRange = false
                    practiceMarkError = ""
                    practiceDraftSyncEndpoint = null
                    practiceDraftSyncVersion += 1L
                    val hasUsableTiming = isPracticeRange(line)
                    val duration = practiceDurationMs?.takeIf { it > 0L }
                    practiceStartMs = if (!hasUsableTiming && duration != null && duration >= 50L) {
                        0L
                    } else if (duration != null && duration >= 50L) {
                        timing.startTimeMs.coerceIn(0L, duration - 50L)
                    } else timing.startTimeMs
                    practiceEndMs = if (!hasUsableTiming && duration != null && duration >= 50L) {
                        duration
                    } else if (duration != null && duration >= 50L) {
                        timing.endTimeMs.coerceIn(practiceStartMs + 50L, duration)
                    } else timing.endTimeMs
                    practiceFocusEnd = false
                },
                onClosePractice = {
                    cancelBoundaryAudition()
                    val previewing = playbackState as? PlaybackState.Previewing
                    if (previewing?.purpose == PlaybackPurpose.PRACTICE ||
                        previewing?.purpose == PlaybackPurpose.AUDITION
                    ) stopPracticeAudio()
                    practiceLineId = 0L
                },
                onPracticeRangeChange = { start, end ->
                    practiceStartMs = start
                    practiceEndMs = end
                    practiceMarkError = ""
                },
                onBoundaryEdit = { focusEnd, startMs, endMs ->
                    val preview = playbackState as? PlaybackState.Previewing
                    val selectionLoop = preview != null &&
                        preview.purpose == PlaybackPurpose.PRACTICE &&
                        preview.loop &&
                        preview.lineId == practiceLineId
                    if (selectionLoop && audioUri != null) {
                        // P08: a running selection loop owns the edited
                        // boundary; restart it and never queue an audition.
                        cancelBoundaryAudition()
                        claimPracticePlayback()
                        playback?.previewLine(
                            PreviewRequest(
                                trackId = track.trackId,
                                lineId = practiceLineId,
                                uri = audioUri,
                                startMs = startMs,
                                endMs = endMs,
                                loop = true,
                                purpose = PlaybackPurpose.PRACTICE,
                                speed = practicePreferences.speed,
                                repeatCount = practicePreferences.repeatCount,
                                gapMs = practicePreferences.gapMs,
                            ),
                        )
                    } else if (practicePreferences.autoAudition && canPlayAudio &&
                        practiceLineId != 0L
                    ) {
                        val wait = auditionCoordinator.queueEdit(
                            BoundaryEdit(focusEnd, startMs, endMs),
                            SystemClock.elapsedRealtime(),
                        )
                        pendingAudition = PendingAudition(wait.token, wait.dueAtMs, practiceLineId)
                    }
                },
                onPracticePlayback = { line, loop ->
                    cancelBoundaryAudition()
                    if (playback != null && audioUri != null) {
                        val requestMax = practiceDurationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
                        if (requestMax >= 50L) {
                            val requestStart = practiceStartMs.coerceIn(0L, requestMax - 50L)
                            val requestEnd = practiceEndMs.coerceIn(requestStart + 50L, requestMax)
                            practiceStartMs = requestStart
                            practiceEndMs = requestEnd
                            claimPracticePlayback()
                            playback.previewLine(
                                PreviewRequest(
                                    trackId = track.trackId,
                                    lineId = line.lyricLineId,
                                    uri = audioUri,
                                    startMs = requestStart,
                                    endMs = requestEnd,
                                    loop = loop,
                                    purpose = PlaybackPurpose.PRACTICE,
                                    speed = practicePreferences.speed,
                                    repeatCount = practicePreferences.repeatCount,
                                    gapMs = practicePreferences.gapMs,
                                ),
                            )
                        }
                    }
                },
                onPracticeLinePlayback = { line, loop ->
                    cancelBoundaryAudition()
                    claimPracticePlayback()
                    if (playback != null && audioUri != null) {
                        playback.previewLine(
                            PreviewRequest(
                                trackId = track.trackId,
                                lineId = line.lyricLineId,
                                uri = audioUri,
                                startMs = line.startTimeMs,
                                endMs = line.endTimeMs,
                                loop = loop,
                                // Ticket 02: expanded 精听 原句/单句循环 are still
                                // the reader's current line, not a draft request.
                                purpose = PlaybackPurpose.CURRENT_LINE,
                                // 原句 stays a normal-speed one-shot; only the
                                // full-line loop follows the chosen speed/count.
                                speed = if (loop) practicePreferences.speed else 1f,
                                repeatCount = if (loop) practicePreferences.repeatCount else 1,
                                gapMs = if (loop) practicePreferences.gapMs else 0L,
                            ),
                        )
                    }
                },
                onPracticeStop = {
                    cancelBoundaryAudition()
                    stopPracticeAudio()
                },
                onPracticeSave = if (practiceClipDao != null) prepareClipSave else null,
                onToggleLoop = { line ->
                    cancelBoundaryAudition()
                    val lineIndex = lineContexts.indexOfFirst {
                        it.current.lyricLineId == line.lyricLineId
                    }
                    if (lineIndex >= 0 && lineIndex != selectedIndex) {
                        stopPracticeAudio()
                        practiceLineId = 0L
                        selectedIndex = lineIndex
                    }
                    val previewing = playbackState as? PlaybackState.Previewing
                    val loopAlreadyPlaying = previewing?.lineId == line.lyricLineId &&
                        previewing.loop
                    if (loopAlreadyPlaying) {
                        stopPracticeAudio()
                    } else if (audioUri != null && canPlayAudio && isPreviewable(line) &&
                        isLyricRangeAvailable(
                            line,
                            recordingDurationMs?.takeIf { it > 0L } ?: practiceDurationMs,
                        )
                    ) {
                        // Tickets 02/25: 单句循环 honours the same plan whether or
                        // not the editor is open. It is the reader's current
                        // line of the normalized full line, never the draft A/B
                        // range, so a collapsed loop also parks the song instead
                        // of looping forever at normal speed.
                        claimPracticePlayback()
                        playback?.previewLine(
                            PreviewRequest(
                                trackId = track.trackId,
                                lineId = line.lyricLineId,
                                uri = audioUri,
                                startMs = line.startTimeMs,
                                endMs = line.endTimeMs,
                                loop = true,
                                purpose = PlaybackPurpose.CURRENT_LINE,
                                speed = practicePreferences.speed,
                                repeatCount = practicePreferences.repeatCount,
                                gapMs = practicePreferences.gapMs,
                            ),
                        )
                    }
                },
            )
            }
}

@Composable
private fun TrackDetailModeSwitch(
    lexemeMode: Boolean,
    onSelectMode: (Boolean) -> Unit,
    lexemeCount: Int? = null,
) {
    Row(
        modifier = Modifier.testTag("track_detail_mode_switch"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StudyChoiceChip(
            label = "逐句",
            selected = !lexemeMode,
            onClick = { onSelectMode(MODE_LYRICS) },
            modifier = Modifier.testTag("mode_lyrics"),
        )
        StudyChoiceChip(
            label = if (lexemeCount == null) "词条" else "词条 · $lexemeCount",
            selected = lexemeMode,
            onClick = { onSelectMode(MODE_LEXEMES) },
            modifier = Modifier.testTag("mode_lexemes"),
        )
    }
}

/**
 * The writes an expanded card may perform, all funnelling into
 * [UserContentRepository]. Passing `null` keeps the card read-only (T08 shape),
 * which is what a caller without a user-content layer gets.
 */
internal data class LexemeCardActions(
    val setNote: (Long, String?) -> Unit,
    val setFamiliarity: (Long, Familiarity) -> Unit,
    val setHidden: (Long, Boolean) -> Unit,
    val addTag: (Long, String) -> Unit,
    val removeTag: (Long, String) -> Unit,
    val setMeaningOverride: (Long, String?) -> Unit,
    /**
     * Ticket 10: write any correction field. The default routes a meaning
     * write to [setMeaningOverride] so older callers/fakes still work; the
     * production wiring supplies one handler for all fields and validates
     * language compatibility in the repository.
     */
    val setOverride: (Long, UserOverrideField, String?) -> Unit = { id, field, value ->
        if (field == UserOverrideField.MEANING) setMeaningOverride(id, value)
    },
    /** Remove one field's correction without touching any other learner data. */
    val clearOverride: (Long, UserOverrideField) -> Unit = { id, field ->
        if (field == UserOverrideField.MEANING) setMeaningOverride(id, null)
    },
    /** Ticket 04: write or clear the learner-written recall cue of a created entry. */
    val setRecallCue: (Long, String?) -> Unit = { _, _ -> },
)

/**
 * Single-song lexeme mode: this song's learning units in first-appearance order.
 *
 * The list itself never writes a review verdict, so global SRS due dates cannot
 * move because a learner looked at a word; Review State/Event is owned by the
 * review tickets. What T09 adds is the learner's own note/tag/hidden/familiarity/
 * correction layer, which is stored beside the source data, not inside it.
 *
 * Ticket 17 adds the local speaker of every compact card. A tap plays one
 * recording; it never toggles the card, opens details or writes study data.
 */
@Composable
private fun LexemeBrowserSection(
    lexemes: List<BrowsedLexeme>,
    expandedLexemeId: Long,
    listState: LazyListState = rememberLazyListState(),
    onOpenLexemeDetail: ((Long) -> Unit)? = null,
    onToggleExpanded: (Long) -> Unit,
    onReassignOccurrence: ((LineLexeme) -> Unit)? = null,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
    modifier: Modifier = Modifier,
    /** Every lexeme of the song, hidden ones included; [lexemes] is the visible subset. */
    totalLexemeCount: Int = lexemes.size,
    hiddenLexemeCount: Int = 0,
    showHiddenLexemes: Boolean = false,
    onToggleShowHidden: (Boolean) -> Unit = {},
    userContent: Map<Long, LexemeUserContent> = emptyMap(),
    studyRowsById: Map<Long, StudyScopeRow> = emptyMap(),
    cardActions: LexemeCardActions? = null,
    userContentRepository: UserContentRepository? = null,
    importedFieldsLookup: ImportedFieldsLookup? = null,
    grammarPack: GrammarPackEntity? = null,
    grammarState: GrammarPackState = GrammarPackState.NONE,
    emptyMessage: String? = null,
    emptyTag: String = "lexemes_all_hidden",
    footerContent: @Composable () -> Unit = {},
    practiceHost: PracticeHost? = null,
    practiceTrackId: Long = 0L,
    /** Ticket 17: null keeps every card without a speaker (previews, older tests). */
    pronunciation: LexemePronunciation? = null,
    pronunciationPreferences: LexemePronunciationPreferences? = null,
    /** Ticket 17: the line the reader currently shows, used only for the active speaker. */
    activeLineId: Long? = null,
    onOpenPersonalPronunciationImport: (String) -> Unit = {},
    onOpenPronunciationLibrary: (String) -> Unit = {},
) {
    val expandedIndex = lexemes.indexOfFirst { it.lexemeId == expandedLexemeId }
    // Ticket 17: at enlarged text the hint line yields so the cards keep room.
    val compactHeader = LocalDensity.current.fontScale >= 1.3f
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // The hidden toggle stays fixed: it is a control, not information, and it
        // must stay reachable whatever the list is scrolled to.
        if (hiddenLexemeCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Switch(
                    checked = showHiddenLexemes,
                    onCheckedChange = onToggleShowHidden,
                    modifier = Modifier.testTag("show_hidden_lexemes"),
                )
                Text(
                    text = "显示已隐藏（$hiddenLexemeCount）",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("hidden_lexeme_count"),
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("lexeme_browser"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Ticket 17: the summary and its hints scroll with the cards, so the
            // list itself always keeps its height under a pinned transport.
            item(key = "lexeme-browser-header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // The summary states both numbers: what is on screen and what
                    // the song owns, so a filtered (hidden) card never looks like
                    // a deleted lexeme. The order is the song's first appearance.
                    Text(
                        text = when {
                            userContentRepository == null ->
                                // No user layer: nothing can be hidden, one number.
                                if (expandedIndex >= 0) {
                                    "按首次出现 · 第 ${expandedIndex + 1} / ${lexemes.size} 个词条"
                                } else {
                                    "按首次出现 · 共 ${lexemes.size} 个词条"
                                }
                            expandedIndex >= 0 ->
                                "按首次出现 · 第 ${expandedIndex + 1} / ${lexemes.size} 个词条" +
                                    "（可见 ${lexemes.size} / 共 $totalLexemeCount）"
                            else -> "按首次出现 · 可见 ${lexemes.size} / 共 $totalLexemeCount 个词条"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.testTag("lexeme_browser_summary"),
                    )
                    if (!compactHeader) {
                        Text(
                            // Hidden cards are reversible, so the state must be
                            // visible even when the hidden lexeme is filtered out.
                            text = if (userContentRepository == null) {
                                "本次会话顺序固定；单曲浏览只读，不会改动全局复习计划。"
                            } else {
                                "本次会话顺序固定；笔记、标签与纠正只保存在本机，" +
                                    "不会改动全局复习计划。"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("lexeme_browser_readonly_hint"),
                        )
                    }
                }
            }
            if (lexemes.isEmpty()) {
                item(key = "lexemes-empty") {
                    StudyEmptyState(
                        title = emptyMessage
                            ?: "全部词条已隐藏；打开上方“显示已隐藏”可恢复。",
                        modifier = Modifier.testTag(emptyTag),
                    )
                }
            } else if (lexemes.size <= 16) {
                // One lazy slot keeps every short-list card composed together so
                // an expanded practice editor does not dispose its neighbors.
                item(key = "lexemes-compact-list") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        lexemes.forEach { lexeme ->
                            LexemeContextCard(
                                lexeme = lexeme,
                                expanded = lexeme.lexemeId == expandedLexemeId,
                                canPlayLine = canPlayLine,
                                previewingLineId = previewingLineId,
                                userContent = userContent[lexeme.lexemeId],
                                studyRow = studyRowsById[lexeme.lexemeId],
                                actions = cardActions,
                                importedFieldsLookup = importedFieldsLookup,
                                grammarPack = grammarPack,
                                grammarState = grammarState,
                                onOpenLexemeDetail = onOpenLexemeDetail,
                                onToggle = { onToggleExpanded(lexeme.lexemeId) },
                                onReassignOccurrence = onReassignOccurrence,
                                onPlayLine = onPlayLine,
                                onBackToLyrics = onBackToLyrics,
                                practiceHost = practiceHost?.takeIf {
                                    lexeme.lexemeId == expandedLexemeId
                                },
                                practiceTrackId = practiceTrackId,
                                pronunciation = pronunciation,
                                pronunciationPreferences = pronunciationPreferences,
                                speakerActive = activeLineId != null &&
                                    lexeme.occurrences.any { it.lyricLineId == activeLineId },
                                onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                                onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                            )
                        }
                    }
                }
            } else {
                items(items = lexemes, key = { it.lexemeId }) { lexeme ->
                    LexemeContextCard(
                        lexeme = lexeme,
                        expanded = lexeme.lexemeId == expandedLexemeId,
                        canPlayLine = canPlayLine,
                        previewingLineId = previewingLineId,
                        userContent = userContent[lexeme.lexemeId],
                        studyRow = studyRowsById[lexeme.lexemeId],
                        actions = cardActions,
                        importedFieldsLookup = importedFieldsLookup,
                        grammarPack = grammarPack,
                        grammarState = grammarState,
                        onOpenLexemeDetail = onOpenLexemeDetail,
                        onToggle = { onToggleExpanded(lexeme.lexemeId) },
                        onReassignOccurrence = onReassignOccurrence,
                        onPlayLine = onPlayLine,
                        onBackToLyrics = onBackToLyrics,
                        practiceHost = practiceHost?.takeIf {
                            lexeme.lexemeId == expandedLexemeId
                        },
                        practiceTrackId = practiceTrackId,
                        pronunciation = pronunciation,
                        pronunciationPreferences = pronunciationPreferences,
                        speakerActive = activeLineId != null &&
                            lexeme.occurrences.any { it.lyricLineId == activeLineId },
                        onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                        onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                    )
                }
            }
            item(key = "lexeme-browser-footer") {
                footerContent()
            }
        }
    }
}

/**
 * SAF hand-off for the user-content file: `CreateDocument` for the export and
 * `OpenDocument` for the restore, both through the existing content resolver
 * pattern (no new dependency, no storage permission). The file is plaintext by
 * design (spec: warn the learner), the blocking read/write runs on
 * [Dispatchers.IO], and an import larger than [com.lyricautopsy.app.usercontent.MAX_USER_CONTENT_BYTES]
 * is refused before parsing, so nothing is written. The status line always says
 * what happened.
 */
@Composable
private fun UserContentTransferDialog(
    track: TrackDetailIdentity,
    repository: UserContentRepository,
    importSource: (() -> String?)?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember(track.trackId) {
        mutableStateOf<com.lyricautopsy.app.usercontent.UserContentTransferPreview?>(null)
    }
    var importPreview by remember { mutableStateOf<com.lyricautopsy.app.usercontent.UserContentTransferFilePreview?>(null) }
    var pendingImport by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var writing by remember { mutableStateOf(false) }
    var confirmationInFlight by remember { mutableStateOf(false) }
    LaunchedEffect(track.trackId) {
        try {
            preview = repository.previewTrackTransfer(track.trackId)
            if (preview?.available == false) status = "本机暂不支持本曲内容移转。"
        } catch (_: Exception) {
            preview = com.lyricautopsy.app.usercontent.UserContentTransferPreview(
                lexemeCount = 0,
                noteCount = 0,
                tagCount = 0,
                meaningCorrectionCount = 0,
                protectedSharedLexemeCount = 0,
                available = false,
            )
            status = "读取本曲内容失败，请关闭后重试。"
        }
    }
    fun previewImport(text: String) {
        scope.launch {
            try {
                val filePreview = repository.previewTrackRestore(track.trackId, text)
                if (filePreview.compatible) {
                    pendingImport = text
                    importPreview = filePreview
                    status = null
                } else status = "文件与本机数据不兼容，未修改歌曲。"
            } catch (_: Exception) {
                status = "无法读取备份文件，请重新选择。"
            }
        }
    }
    fun handleFileRead(read: UserContentFileRead) {
        when (read) {
            is UserContentFileRead.TooLarge -> status =
                "文件过大，已拒绝导入（上限 ${read.limitBytes / (1024 * 1024)} MB）。"
            is UserContentFileRead.Read -> previewImport(read.text)
        }
    }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(USER_CONTENT_EXPORT_MIME_TYPE),
    ) { uri ->
        if (uri == null) {
            status = "已取消选择，未导出文件。"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            status = runCatching {
                withContext(Dispatchers.IO) {
                    val json = repository.exportTrackJson(track.trackId, System.currentTimeMillis())
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                "已导出「${track.displayTitle}」的笔记、标签和释义修正。"
            }.getOrElse { "无法写入备份文件，请重试。" }
        }
    }
    val openDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) {
            status = "已取消选择，歌曲未修改。"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val result = runCatching {
                val read = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: error("无法读取所选文件")
                    stream.use { readUserContentText(it) }
                }
                handleFileRead(read)
            }
            if (result.isFailure) status = "无法读取备份文件，请重新选择。"
        }
    }
    Dialog(onDismissRequest = { if (!writing) onDismiss() }) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("移转本曲用户内容", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.testTag("user_content_transfer_title"))
                Text("将影响「${track.displayTitle}」", modifier = Modifier.testTag("user_content_transfer_song"))
                if (importPreview == null) {
                    preview?.takeIf { it.available }?.let {
                        Text(
                            "笔记 ${it.noteCount} · 标签 ${it.tagCount} · 释义修正 ${it.meaningCorrectionCount}",
                            modifier = Modifier.testTag("user_content_transfer_counts"),
                        )
                        if (it.protectedSharedLexemeCount > 0) {
                            Text("${it.protectedSharedLexemeCount} 个共享词条会跳过，以免影响其他歌曲。")
                        }
                    }
                    if (preview?.available == true) Text("备份文件未加密，请妥善保管。")
                    if (preview == null) {
                        Text("正在读取本曲内容…", modifier = Modifier.testTag("user_content_transfer_loading"))
                    }
                    if (preview?.available == false) {
                        Text("此处暂不支持本曲内容移转。")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { createDocument.launch("lyricautopsy-user-content.json") },
                            enabled = preview?.available == true,
                            modifier = Modifier.testTag("export_user_content"),
                        ) { Text("导出本曲内容") }
                        TextButton(
                            onClick = {
                                if (importSource != null) {
                                    importSource.invoke()?.let {
                                        handleFileRead(UserContentFileRead.Read(it))
                                    } ?: run { status = "已取消选择，歌曲未修改。" }
                                } else openDocument.launch(arrayOf(
                                    "application/json", "text/plain", "application/octet-stream",
                                ))
                            },
                            enabled = preview?.available == true,
                            modifier = Modifier.testTag("restore_user_content"),
                        ) { Text("选择要导入的文件") }
                    }
                } else {
                    val impact = importPreview!!
                    Text("文件将应用到「${track.displayTitle}」")
                    Text(
                        "笔记 ${impact.noteCount} · 标签 ${impact.tagCount} · 释义修正 ${impact.meaningCorrectionCount}",
                        modifier = Modifier.testTag("user_content_import_counts"),
                    )
                    if (impact.skippedCount > 0) Text("${impact.skippedCount} 个其他或共享词条将跳过。")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = {
                            status = "已取消移转，未修改歌曲。"
                            pendingImport = null
                            importPreview = null
                        }, enabled = !writing,
                            modifier = Modifier.testTag("user_content_import_cancel")) { Text("取消") }
                        TextButton(onClick = {
                            if (writing || confirmationInFlight) return@TextButton
                            val json = pendingImport ?: return@TextButton
                            confirmationInFlight = true
                            writing = true
                            scope.launch {
                                try {
                                    when (val result = repository.restoreTrackJson(track.trackId, json)) {
                                        is UserContentRestoreResult.Restored -> status = if (result.lexemeCount == 0) {
                                            "文件没有可应用的笔记、标签或释义修正，歌曲未改变。"
                                        } else "已为「${track.displayTitle}」移转 ${result.lexemeCount} 个词条的内容。"
                                        is UserContentRestoreResult.PartiallyRestored -> status =
                                            "已为「${track.displayTitle}」移转 ${result.restoredLexemeCount} 个词条，跳过 ${result.skippedLexemeCount} 个其他或共享词条。"
                                        is UserContentRestoreResult.Rejected -> status =
                                            "文件与本机数据不兼容，未修改歌曲。"
                                    }
                                } catch (_: Exception) {
                                    status = "移转失败，请重试。"
                                } finally {
                                    writing = false
                                    confirmationInFlight = false
                                    pendingImport = null
                                    importPreview = null
                                }
                                try {
                                    preview = repository.previewTrackTransfer(track.trackId)
                                } catch (_: Exception) {
                                    // The commit result is already clear; a failed count refresh
                                    // must not replace it with a misleading transfer failure.
                                }
                            }
                        }, enabled = !writing,
                            modifier = Modifier.testTag("user_content_import_confirm")) {
                            Text(if (writing) "正在移转…" else "确认移转")
                        }
                    }
                }
                if (writing) Text("正在保存本曲内容…", modifier = Modifier.testTag("user_content_transfer_writing"))
                status?.let {
                    Text(
                        it,
                        modifier = Modifier
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("user_content_transfer_status"),
                    )
                }
                TextButton(onClick = onDismiss, enabled = !writing,
                    modifier = Modifier.testTag("user_content_transfer_close")) {
                    Text("关闭")
                }
            }
        }
    }
}

/**
 * T13: hand-off for a Grammar Pack request.
 *
 * The app never uploads lyrics and never calls a model (spec: "Do not
 * automatically upload lyrics or call an LLM from the application"). What it
 * does is write a versioned request file, which the learner may take to an
 * external model themselves — hence the plaintext warning right above the
 * button. The request names the track by its external UUID and carries the
 * track/lyrics fingerprints and the stable line keys, so the returned pack can
 * be matched back (T14 does the validation and import; this ticket only exports).
 *
 * The export needs a library identity: a search/review entry point opens the
 * song by row id alone, and a request built from that could never be matched
 * again, so the button is disabled there with the reason spelled out.
 *
 * T15 adds the two controls that only exist once a pack is imported: "重新导出"
 * and "删除语法提示". Re-export reuses this exact builder and hand-off — a pack
 * whose lyrics changed is stale, and the cure is a fresh request over the
 * current lyrics, not a second export implementation. Both remain enabled in the
 * STALE state; deletion goes through the app-level controller, which removes the
 * displayed version's pack row (and, by cascade, its lines and points) plus that
 * version's hidden markers. Because that is irreversible and sits next to
 * "重新导出", the delete takes two taps on the same button: the first arms it and
 * spells out what goes.
 */
@Composable
private fun GrammarPackExportControls(
    track: TrackDetailIdentity,
    /** Displayed lyric version captured for the request; blank disables export. */
    versionUuid: String?,
    lyricLines: List<LyricLineEntity>?,
    now: () -> Long,
    sink: ((String) -> Unit)? = null,
    /** T15: a pack is stored for this song, so re-export/delete are offered. */
    hasPack: Boolean = false,
    onDeletePack: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    // T15: deletion is irreversible, so it takes two taps on the same button.
    // Local to this control, and deliberately not reset by unrelated taps: the
    // only ways out are the confirming tap or leaving the song.
    var deleteArmed by remember { mutableStateOf(false) }
    val unavailableReason = when {
        track.externalUuid == null || track.sourceFingerprint == null ->
            "暂时无法为这首歌创建语法请求，请返回曲库重新打开歌曲后重试。"
        versionUuid.isNullOrBlank() -> "无法导出语法请求：歌词版本尚未就绪。"
        lyricLines == null -> "无法导出语法请求：歌词仍在加载。"
        lyricLines.isEmpty() -> "无法导出语法请求：该歌曲没有歌词行。"
        else -> null
    }
    // One builder for both paths, so the test seam cannot drift from the file.
    fun requestPayload(): Pair<String, String> {
        val built = buildRequest(
            trackExternalUuid = track.externalUuid.orEmpty(),
            versionUuid = versionUuid.orEmpty(),
            trackTitle = track.title,
            primaryLanguage = track.primaryLanguage,
            trackFingerprint = track.sourceFingerprint.orEmpty(),
            lines = lyricLines.orEmpty(),
            generatedAt = now(),
            batchSize = GRAMMAR_PACK_BATCH_SIZE,
            explanationLanguage = GRAMMAR_PACK_EXPLANATION_LANGUAGE,
        )
        val summary = "已导出语法请求：${built.batches.size} 批 / " +
            "${built.batches.sumOf { it.lines.size }} 行歌词。"
        return encode(built) to summary
    }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(GRAMMAR_PACK_REQUEST_MIME_TYPE),
    ) { uri ->
        if (uri == null) {
            status = "已取消导出"
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            status = runCatching {
                // Hashing and the file write are both blocking: keep them off
                // the main thread. Nothing here touches the network.
                val (json, summary) = withContext(Dispatchers.Default) { requestPayload() }
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    stream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                summary
            }.getOrElse { "导出失败，请重试。" }
        }
    }
    // One action for both buttons below: "导出" and "重新导出" differ only in
    // when they are offered, never in what they hand over.
    fun beginExport() {
        val target = sink
        if (target != null) {
            // Same hand-off as the SAF branch: building the request hashes
            // every line, so it must not run on the main thread just because the
            // destination is a test sink.
            scope.launch {
                status = runCatching {
                    val (json, summary) =
                        withContext(Dispatchers.Default) { requestPayload() }
                    target(json)
                    summary
                }.getOrElse { "导出失败，请重试。" }
            }
        } else {
            createDocument.launch(GRAMMAR_PACK_REQUEST_FILE_NAME)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "语法提示需由外部模型生成：导出文件包含完整歌词，可能被发送给外部模型；" +
                "应用不会上传或调用任何 LLM。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("grammar_pack_export_warning"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(
                onClick = { beginExport() },
                enabled = unavailableReason == null,
                modifier = Modifier.testTag("grammar_pack_export"),
            ) {
                Text("导出语法请求")
            }
            if (hasPack) {
                // T15 AC5: the same request, offered again — the normal answer to
                // a stale pack, and never disabled by the state, only by a
                // missing library identity like the first export.
                TextButton(
                    onClick = { beginExport() },
                    enabled = unavailableReason == null,
                    modifier = Modifier.testTag("grammar_reexport"),
                ) {
                    Text("重新导出语法请求")
                }
                // Two-step delete: the pack is gone for good and the button sits
                // right next to re-export, so one stray tap must not remove it.
                // The first tap only arms the button (same tag, new label); the
                // second tap on the same tag performs the delete.
                PrimaryStudyButton(
                    onClick = {
                        if (deleteArmed) {
                            deleteArmed = false
                            onDeletePack()
                        } else {
                            deleteArmed = true
                        }
                    },
                    modifier = Modifier.testTag("grammar_delete_pack"),
                ) {
                    Text(if (deleteArmed) "确认删除语法提示？" else "删除语法提示")
                }
            }
        }
        if (hasPack && deleteArmed) {
            Text(
                text = "删除后该歌曲的语法提示与隐藏标记都会被清除",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("grammar_delete_pack_hint"),
            )
        }
        unavailableReason?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("grammar_pack_export_unavailable"),
            )
        }
        status?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("grammar_pack_export_status"),
            )
        }
    }
}

/**
 * The shared lyric-context card, one lexeme per card.
 *
 * Collapsed it shows only the canonical learning unit (head form, pronunciation, part of
 * speech, occurrence count). Expanded in place it adds the original line with
 * the exact sung occurrence highlighted, the meaning with its source and
 * the grammar state — the same card shape the global review screen will reuse.
 *
 * Only the header is the expand/collapse target: the expanded card contains its
 * own buttons, and keeping the toggle off them means pressing "试听原句" can
 * never collapse the card it belongs to.
 *
 * Ticket 17 adds a speaker that is its own control: a tap plays one local
 * recording of this exact entry, and never opens, expands or collapses the card.
 * With nothing playable the same control says 暂无发音 and opens the personal
 * import and pronunciation library routes instead of starting any audio.
 *
 * Expansion is state-driven ([expanded]) rather than an animated container, so
 * the expanded content is present in the semantics tree immediately.
 */
@Composable
private fun LexemeContextCard(
    lexeme: BrowsedLexeme,
    expanded: Boolean,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    userContent: LexemeUserContent?,
    studyRow: StudyScopeRow? = null,
    actions: LexemeCardActions?,
    importedFieldsLookup: ImportedFieldsLookup? = null,
    grammarPack: GrammarPackEntity? = null,
    grammarState: GrammarPackState = GrammarPackState.NONE,
    onOpenLexemeDetail: ((Long) -> Unit)? = null,
    onToggle: () -> Unit,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
    onReassignOccurrence: ((LineLexeme) -> Unit)? = null,
    practiceHost: PracticeHost? = null,
    practiceTrackId: Long = 0L,
    pronunciation: LexemePronunciation? = null,
    pronunciationPreferences: LexemePronunciationPreferences? = null,
    speakerActive: Boolean = false,
    onOpenPersonalPronunciationImport: (String) -> Unit = {},
    onOpenPronunciationLibrary: (String) -> Unit = {},
) {
    // Keyed by the stable lexeme id, not the surface form: homographs across
    // languages or scripts can share a normalized form, so the id is the only
    // unique card key.
    val tagSuffix = lexeme.lexemeId
    val lexemeLanguage = lexeme.occurrences.firstOrNull()?.language ?: "en"
    // Ticket 06: imported dictionary fallback is observed per K and never
    // copied into the built-in lexeme columns.
    val importedFields by remember(
        importedFieldsLookup,
        lexemeLanguage,
        lexeme.normalizedForm,
        lexeme.learnerCreated,
    ) {
        if (lexeme.learnerCreated) {
            flowOf(null)
        } else {
            importedFieldsLookup?.fields(lexemeLanguage, lexeme.normalizedForm) ?: flowOf(null)
        }
    }.collectAsState(initial = null)
    // Ticket 15: the collapsed card shows the effective meaning (correction,
    // built-in, then imported fallback) and the projection-derived study
    // status, so both are readable without expanding the card.
    val resolvedFields = resolveLexemeFields(
        language = lexemeLanguage,
        builtInMeaning = lexeme.dictionaryMeaning,
        builtInIpa = lexeme.ipa,
        builtInReading = lexeme.reading,
        builtInPartOfSpeech = lexeme.partOfSpeech,
        meaningOverride = userContent?.meaningOverride,
        ipaOverride = userContent?.ipaOverride,
        readingOverride = userContent?.readingOverride,
        imported = importedFields,
        learnerCreated = lexeme.learnerCreated,
    )
    val effectiveMeaning = resolvedFields.meaning.value?.takeIf { it.isNotBlank() }
    val effectiveMeaningOrigin = when (resolvedFields.meaning.origin) {
        FieldOrigin.USER_CORRECTION -> "（我的纠正）"
        FieldOrigin.IMPORTED -> "（导入词典）"
        else -> ""
    }
    // Ticket 17: the speaker acts on the entry's identity and its effective
    // written reading, never on the spelling alone. Availability below is only
    // what the card shows; a tap asks the library again.
    val effectiveReading = resolvedFields.pronunciation.value
        ?.takeIf { !resolvedFields.pronunciation.isMissing }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val pronunciationOwner = remember(
        lexeme.lexemeId,
        lexemeLanguage,
        lexeme.normalizedForm,
        effectiveReading,
    ) {
        LexemePronunciationOwner(
            lexemeId = lexeme.lexemeId,
            language = lexemeLanguage,
            normalizedForm = lexeme.normalizedForm,
            reading = effectiveReading,
        )
    }
    var playableCount by remember(pronunciationOwner, pronunciation) {
        mutableStateOf<Int?>(null)
    }
    var speakerStatus by remember(pronunciationOwner) { mutableStateOf<String?>(null) }
    var missingAudioOpen by remember(pronunciationOwner) { mutableStateOf(false) }
    var choiceSheetOpen by remember(pronunciationOwner) { mutableStateOf(false) }
    var choiceRows by remember(pronunciationOwner) { mutableStateOf<List<LexemePronunciationChoice>>(emptyList()) }
    val speakerScope = rememberCoroutineScope()
    suspend fun refreshPronunciationAvailability() {
        playableCount = pronunciation?.candidates(pronunciationOwner)?.size
        if (choiceSheetOpen) {
            choiceRows = pronunciation?.choices(pronunciationOwner).orEmpty()
        }
    }
    // Ticket 18: leaving the screen (scrolled away, hidden or disposed) ends
    // speech for this entry, so a pending request can never sound from a card
    // the learner can no longer see.
    DisposableEffect(pronunciationOwner, pronunciation) {
        onDispose { pronunciation?.onCardHidden(pronunciationOwner) }
    }
    val pronunciationState by (
        pronunciation?.state
            ?: remember { MutableStateFlow<LexemePronunciationState>(LexemePronunciationState.Idle) }
        ).collectAsState()
    val preparing = (pronunciationState as? LexemePronunciationState.Preparing)
        ?.owner == pronunciationOwner
    val speaking = (pronunciationState as? LexemePronunciationState.Speaking)
        ?.owner == pronunciationOwner
    LaunchedEffect(pronunciationOwner, pronunciation) {
        // Reading availability is silent: it starts no audio and writes nothing.
        refreshPronunciationAvailability()
    }
    LaunchedEffect(choiceSheetOpen, pronunciationOwner, pronunciation) {
        if (choiceSheetOpen && pronunciation != null) {
            choiceRows = pronunciation.choices(pronunciationOwner)
        }
    }
    val showChooser = (playableCount ?: 0) >= 2
    val speakingUuid = (pronunciationState as? LexemePronunciationState.Speaking)
        ?.takeIf { it.owner == pronunciationOwner }
        ?.recordingUuid
    StudySectionCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .testTag("lexeme_card_$tagSuffix"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = lexeme.normalizedForm,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .then(
                                if (onOpenLexemeDetail != null) {
                                    Modifier.clickable { onOpenLexemeDetail(lexeme.lexemeId) }
                                } else {
                                    Modifier
                                },
                            )
                            .testTag("lexeme_headword_$tagSuffix")
                            .semantics {
                                if (onOpenLexemeDetail != null) {
                                    contentDescription = "打开词条详情 ${lexeme.normalizedForm}"
                                }
                            },
                    )
                    Text(
                        text = lexemePronunciation(lexeme, userContent, importedFields),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (pronunciation != null) {
                        LexemeSpeakerPair(
                            headword = lexeme.normalizedForm,
                            reading = effectiveReading,
                            missing = playableCount == 0,
                            showChooser = showChooser,
                            active = speakerActive,
                            preparing = preparing,
                            speaking = speaking,
                            tagSuffix = tagSuffix,
                            onSpeakerClick = {
                                if (playableCount == 0) {
                                    missingAudioOpen = true
                                } else {
                                    speakerScope.launch {
                                        when (val result = pronunciation.play(pronunciationOwner)) {
                                            is PronunciationPlayResult.None -> {
                                                playableCount = 0
                                                speakerStatus = null
                                                missingAudioOpen = true
                                            }
                                            is PronunciationPlayResult.Failed -> {
                                                playableCount = 0
                                                speakerStatus = result.reason
                                            }
                                            is PronunciationPlayResult.Played -> {
                                                speakerStatus = null
                                            }
                                            PronunciationPlayResult.Cancelled -> Unit
                                        }
                                    }
                                }
                            },
                            onChooserClick = { choiceSheetOpen = true },
                        )
                    }
                }
                Text(
                    text = "${
                        resolvedFields.partOfSpeech.value?.takeIf { it.isNotBlank() }
                            ?: "词性未标注"
                    } · 在这首歌出现 ${lexeme.occurrenceCount} 次",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "释义：${effectiveMeaning ?: "暂无释义"}$effectiveMeaningOrigin",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("lexeme_card_meaning_$tagSuffix"),
                )
                if (studyRow != null) {
                    Text(
                        text = "学习状态：${studyStatusLabel(studyRow)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_study_status_$tagSuffix"),
                    )
                }
                Text(
                    text = if (expanded) "▴ 收起歌词原句" else "▾ 查看歌词原句",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                speakerStatus?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .testTag("lexeme_speaker_status_$tagSuffix")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                // Ticket 18: readiness and takeover are stated on the card, so a
                // learner sees that the song keeps playing while preparing and is
                // parked once the recording sounds.
                if (preparing) {
                    Text(
                        text = "正在准备发音（整曲继续播放）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_speaker_preparing_$tagSuffix"),
                    )
                } else if (speaking) {
                    Text(
                        text = "正在朗读发音（整曲已暂停，可手动恢复）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_speaker_speaking_$tagSuffix"),
                    )
                }
                if (onOpenLexemeDetail != null) {
                    TextButton(
                        onClick = { onOpenLexemeDetail(lexeme.lexemeId) },
                        modifier = Modifier.testTag("lexeme_open_detail_$tagSuffix"),
                    ) {
                        Text("详情")
                    }
                }
                if (userContent?.hidden == true) {
                    // Hidden cards are still reachable while "显示已隐藏" is on, so
                    // the state is written out instead of only changing the list.
                    Text(
                        text = "已隐藏（可在展开卡中恢复）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_hidden_marker"),
                    )
                }
            }
            if (expanded) {
                LexemeContextExpansion(
                    lexeme = lexeme,
                    canPlayLine = canPlayLine,
                    previewingLineId = previewingLineId,
                    userContent = userContent,
                    actions = actions,
                    importedFields = importedFields,
                    grammarPack = grammarPack,
                    grammarState = grammarState,
                    onPlayLine = onPlayLine,
                    onBackToLyrics = onBackToLyrics,
                    onReassignOccurrence = onReassignOccurrence,
                    practiceHost = practiceHost,
                    practiceTrackId = practiceTrackId,
                )
            }
        }
    }
    if (missingAudioOpen && pronunciation != null) {
        MissingPronunciationDialog(
            headword = lexeme.normalizedForm,
            onImportPersonal = {
                missingAudioOpen = false
                onOpenPersonalPronunciationImport(lexemeLanguage)
            },
            onOpenLibrary = {
                missingAudioOpen = false
                onOpenPronunciationLibrary(lexemeLanguage)
            },
            onDismiss = { missingAudioOpen = false },
        )
    }
    if (choiceSheetOpen && pronunciation != null) {
        LexemePronunciationChoiceSheet(
            headword = lexeme.normalizedForm,
            reading = effectiveReading,
            choices = choiceRows,
            speakingRecordingUuid = speakingUuid,
            preferencesEnabled = pronunciationPreferences != null,
            onPreview = { recordingUuid ->
                speakerScope.launch {
                    when (val result = pronunciation.play(pronunciationOwner, recordingUuid)) {
                        is PronunciationPlayResult.Failed -> speakerStatus = result.reason
                        is PronunciationPlayResult.Played -> speakerStatus = null
                        is PronunciationPlayResult.None -> {
                            choiceSheetOpen = false
                            missingAudioOpen = true
                        }
                        PronunciationPlayResult.Cancelled -> Unit
                    }
                }
            },
            onToggleStar = { choice, starred ->
                if (pronunciationPreferences == null) return@LexemePronunciationChoiceSheet
                speakerScope.launch {
                    val result = if (starred) {
                        pronunciationPreferences.setPreferred(
                            pronunciationOwner,
                            choice.recordingUuid,
                        )
                    } else {
                        pronunciationPreferences.clearPreferred(
                            pronunciationOwner,
                            choice.recordingUuid,
                        )
                    }
                    if (result is PreferenceMutationResult.Failed) {
                        speakerStatus = result.reason
                    } else {
                        refreshPronunciationAvailability()
                    }
                }
            },
            onManagePronunciation = {
                choiceSheetOpen = false
                onOpenPronunciationLibrary(lexemeLanguage)
            },
            onDismiss = { choiceSheetOpen = false },
        )
    }
}

/**
 * Ticket 17: the compact card's speaker. It is deliberately a separate control
 * from the card header so a tap can never toggle the card, and its label names
 * the entry (headword and written reading) instead of only saying "play".
 *
 * Ticket 18: while the decoder is preparing the recording the song keeps
 * playing and the label says so; once the recording took the audio it says it
 * is sounding. Nothing here starts audio by itself.
 */
@Composable
private fun LexemeSpeakerPair(
    headword: String,
    reading: String?,
    missing: Boolean,
    showChooser: Boolean,
    active: Boolean,
    preparing: Boolean,
    speaking: Boolean,
    tagSuffix: Long,
    onSpeakerClick: () -> Unit,
    onChooserClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        LexemeSpeakerControl(
            headword = headword,
            reading = reading,
            missing = missing,
            active = active,
            preparing = preparing,
            speaking = speaking,
            tagSuffix = tagSuffix,
            onClick = onSpeakerClick,
        )
        if (showChooser && !missing) {
            IconButton(
                onClick = onChooserClick,
                modifier = Modifier
                    .testTag("lexeme_pronunciation_choose_$tagSuffix")
                    .semantics {
                        contentDescription = "选择发音"
                    },
            ) {
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
private fun LexemeSpeakerControl(
    headword: String,
    reading: String?,
    missing: Boolean,
    active: Boolean,
    preparing: Boolean,
    speaking: Boolean,
    tagSuffix: Long,
    onClick: () -> Unit,
) {
    val label = when {
        missing -> "暂无发音"
        preparing -> "准备中"
        speaking -> "朗读中"
        else -> "朗读"
    }
    val description = buildString {
        if (missing) append("暂无发音「$headword」") else append("朗读词头「$headword」")
        reading?.let { append(" 读音 $it") }
    }
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .testTag("lexeme_speaker_$tagSuffix")
            .semantics {
                contentDescription = description
                when {
                    preparing -> stateDescription = "正在准备发音"
                    speaking -> stateDescription = "正在朗读"
                    active -> stateDescription = "当前句词条"
                }
            },
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (active || preparing || speaking) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

/**
 * Ticket 17: nothing playable for this entry. The dialog offers the two honest
 * routes (personal import and the pronunciation library) and starts no audio,
 * so missing media never turns into a network request or a playback change.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LexemePronunciationChoiceSheet(
    headword: String,
    reading: String?,
    choices: List<LexemePronunciationChoice>,
    speakingRecordingUuid: String?,
    preferencesEnabled: Boolean,
    onPreview: (String) -> Unit,
    onToggleStar: (LexemePronunciationChoice, starred: Boolean) -> Unit,
    onManagePronunciation: () -> Unit,
    onDismiss: () -> Unit,
) {
    val subtitle = buildString {
        append(headword)
        reading?.let { append(" · ").append(it) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("lexeme_pronunciation_choice_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "选择发音",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_title"),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            choices.forEach { choice ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lexeme_pronunciation_choice_row_${choice.recordingUuid}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = choice.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "${choice.sourceLabel} · ${formatPronunciationDuration(choice.durationMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (speakingRecordingUuid == choice.recordingUuid) {
                            Text(
                                text = "试听中",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag(
                                    "lexeme_pronunciation_choice_previewing_${choice.recordingUuid}",
                                ),
                            )
                        }
                    }
                    TextButton(
                        onClick = { onPreview(choice.recordingUuid) },
                        modifier = Modifier.testTag(
                            "lexeme_pronunciation_choice_preview_${choice.recordingUuid}",
                        ),
                    ) {
                        Text("试听")
                    }
                    IconButton(
                        onClick = {
                            if (preferencesEnabled) {
                                onToggleStar(choice, !choice.preferred)
                            }
                        },
                        enabled = preferencesEnabled,
                        modifier = Modifier.testTag(
                            "lexeme_pronunciation_choice_star_${choice.recordingUuid}",
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = if (choice.preferred) {
                                "取消默认发音"
                            } else {
                                "设为默认发音"
                            },
                            tint = if (choice.preferred) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            },
                        )
                    }
                }
            }
            Text(
                text = "点播放试听，点星标设为默认。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = { },
                enabled = false,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_flag"),
            ) { Text("发音存疑") }
            TextButton(
                onClick = { },
                enabled = false,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_add_file"),
            ) { Text("添加发音文件") }
            TextButton(
                onClick = onManagePronunciation,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_manage"),
            ) { Text("管理发音") }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("lexeme_pronunciation_choice_close"),
            ) { Text("关闭") }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private fun formatPronunciationDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "时长未知"
    val seconds = durationMs / 1000.0
    return if (seconds < 10.0) {
        String.format("%.1f 秒", seconds)
    } else {
        "${(durationMs + 500L) / 1000L} 秒"
    }
}

@Composable
private fun MissingPronunciationDialog(
    headword: String,
    onImportPersonal: () -> Unit,
    onOpenLibrary: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.testTag("lexeme_missing_pronunciation_sheet")) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "暂无发音",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_title"),
                )
                Text(
                    text = "「$headword」当前没有可播放的本地录音。可以导入个人录音，" +
                        "或在发音库中安装、启用发音包。",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(
                    onClick = onImportPersonal,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_import"),
                ) { Text("导入个人录音") }
                TextButton(
                    onClick = onOpenLibrary,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_manage"),
                ) { Text("管理发音") }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("lexeme_missing_pronunciation_close"),
                ) { Text("关闭") }
            }
        }
    }
}

@Composable
private fun LexemeContextExpansion(
    lexeme: BrowsedLexeme,
    canPlayLine: Boolean,
    previewingLineId: Long?,
    userContent: LexemeUserContent?,
    actions: LexemeCardActions?,
    importedFields: ImportedLexemeFields? = null,
    grammarPack: GrammarPackEntity? = null,
    grammarState: GrammarPackState = GrammarPackState.NONE,
    onPlayLine: (LineLexeme) -> Unit,
    onBackToLyrics: (LineLexeme) -> Unit,
    onReassignOccurrence: ((LineLexeme) -> Unit)? = null,
    practiceHost: PracticeHost? = null,
    practiceTrackId: Long = 0L,
) {
    // The first occurrence is the representative context; a repeated word keeps
    // its other occurrences' ranges available for the review screen.
    val occurrence = lexeme.occurrences.first()
    val previewing = previewingLineId == occurrence.lyricLineId
    // The clip range is the one playback uses; a line with no usable range is
    // reported as unplayable instead of starting a silent zero-length preview.
    val playable = canPlayLine && occurrence.lineEndMs > occurrence.lineStartMs
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val highlightedLine = remember(
        occurrence.lineText,
        occurrence.utf16Start,
        occurrence.utf16End,
        highlightStyle,
    ) {
        buildHighlightedLine(
            text = occurrence.lineText.ifBlank { "（空行）" },
            spans = listOf(
                LexemeHighlightSpan(
                    utf16Start = occurrence.utf16Start,
                    utf16End = occurrence.utf16End,
                ),
            ),
            style = highlightStyle,
        )
    }
    // The base gloss and a genuine per-line sense are separate lines: the
    // dictionary meaning is what T06 wrote, while "此处（语境义）" only appears
    // when a GENERATED sense actually exists. A dictionary-sourced
    // occurrence meaning never renders as a contextual one.
    //
    // A user correction is shown *instead of* the dictionary gloss and marked
    // as such; the stored `lexemes.baseMeaning` is untouched, so clearing the
    // correction restores the dictionary text byte for byte.
    val resolvedFields = resolveLexemeFields(
        language = occurrence.language,
        builtInMeaning = lexeme.dictionaryMeaning,
        builtInIpa = lexeme.ipa,
        builtInReading = lexeme.reading,
        builtInPartOfSpeech = lexeme.partOfSpeech,
        meaningOverride = userContent?.meaningOverride,
        ipaOverride = userContent?.ipaOverride,
        readingOverride = userContent?.readingOverride,
        imported = importedFields,
        learnerCreated = lexeme.learnerCreated,
    )
    val recognizedSpans = remember(occurrence, lexeme, resolvedFields.pronunciation.value) {
        listOf(
            RecognizedSelectionSpan(
                lexemeId = lexeme.lexemeId,
                occurrenceId = occurrence.occurrenceId,
                surface = occurrence.surface,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
                headword = lexeme.normalizedForm.takeIf { it.isNotBlank() }
                    ?: lexeme.displayForm,
                reading = resolvedFields.pronunciation.value
                    ?.takeIf { !resolvedFields.pronunciation.isMissing }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() },
            ),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_expanded"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "歌词原句 · 第 ${occurrence.lineOrder} 句",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("lexeme_context_label"),
        )
        if (occurrence.lineText.isBlank()) {
            Text(
                text = highlightedLine,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("lexeme_context_line"),
            )
        } else {
            SelectableSurfaceText(
                text = highlightedLine,
                languageTag = occurrence.language,
                recognized = recognizedSpans,
                textModifier = Modifier.testTag("lexeme_context_line"),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Bold,
            )
        }
        val shownBaseMeaning = resolvedFields.meaning.value
        val meaningOrigin = resolvedFields.meaning.origin
        shownBaseMeaning?.let { base ->
            SelectableSurfaceText(
                text = when (meaningOrigin) {
                    FieldOrigin.USER_CORRECTION -> "基础释义：$base（我的纠正）"
                    FieldOrigin.IMPORTED -> "基础释义：$base（导入词典）"
                    FieldOrigin.LEARNER_CREATED -> "基础释义：$base（自建词条）"
                    else -> "基础释义：$base"
                },
                languageTag = occurrence.language,
                textModifier = Modifier.testTag("lexeme_base_meaning"),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val pronunciationText = when (resolvedFields.pronunciation.origin) {
            FieldOrigin.MISSING -> "暂无读音"
            FieldOrigin.USER_CORRECTION ->
                "${resolvedFields.pronunciation.value} · ${resolvedFields.pronunciation.origin.label}"
            else -> "${resolvedFields.pronunciation.value} · ${resolvedFields.pronunciation.origin.label}"
        }
        Text(
            text = "读音：$pronunciationText",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("lexeme_pronunciation"),
        )
        lexeme.contextualMeaning?.let { context ->
            SelectableSurfaceText(
                text = "此处（语境义）：$context",
                languageTag = occurrence.language,
                textModifier = Modifier.testTag("lexeme_context_meaning"),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            // The contextual sense still labels its own line; otherwise a
            // correction outranks the source label it replaces.
            text = "释义来源：" + when {
                meaningOrigin == FieldOrigin.USER_CORRECTION -> FieldOrigin.USER_CORRECTION.label
                meaningOrigin == FieldOrigin.IMPORTED -> FieldOrigin.IMPORTED.label
                meaningOrigin == FieldOrigin.LEARNER_CREATED -> FieldOrigin.LEARNER_CREATED.label
                lexeme.contextualMeaning != null -> LexemeMeaningSource.CONTEXTUAL.label
                else -> lexeme.meaningSource.label
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("lexeme_meaning_source"),
        )
        // With no pack the absence is a normal, neutral state. With a pack, the
        // card shows where it came from plus the T14.10 derived state. The state
        // is not guessed from provenance: a pack can be here and still be stale
        // or only partly cover the current lyrics.
        if (grammarPack != null) {
            val importedText = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(grammarPack.importedAt))
            val modelText = grammarPack.model
                ?.takeIf { it.isNotBlank() }
                ?.let { " · model=$it" }
                .orEmpty()
            val promptText = grammarPack.promptVersion
                ?.takeIf { it.isNotBlank() }
                ?: "未记录"
            Text(
                text = "语法提示来源：${grammarPack.source}$modelText" +
                    " · prompt 版本=$promptText · 导入时间=$importedText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("grammar_provenance"),
            )
        }
        when {
            // Any informative state wins: it is the one line the learner acts on,
            // and a stale/rejected pack must stay visible next to its provenance.
            grammarState != GrammarPackState.NONE ->
                GrammarPackStateText(state = grammarState, tag = "grammar_state")
            // Only with no pack at all is "not generated" the whole truth; with a
            // pack, NONE would contradict the provenance line right above it.
            grammarPack == null -> Text(
                text = GrammarHintState.NOT_GENERATED.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("grammar_state_none"),
            )
            // A pack exists but yields no usable hint for the current lines. Stay
            // silent and the provenance above would have no explanation, so say
            // plainly that the imported pack shows nothing yet.
            else -> GrammarPackStateText(state = GrammarPackState.NONE, tag = "grammar_state")
        }
        if (actions != null) {
            LexemeUserContentEditor(
                lexemeId = lexeme.lexemeId,
                content = userContent,
                actions = actions,
                language = occurrence.language,
                learnerCreated = lexeme.learnerCreated,
                recallCue = lexeme.recallCue,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = { onPlayLine(occurrence) },
                enabled = playable || previewing,
                modifier = Modifier.testTag("lexeme_play_line"),
            ) {
                Text(if (previewing) "停止试听" else "试听原句")
            }
            TextButton(
                onClick = { onBackToLyrics(occurrence) },
                modifier = Modifier.testTag("lexeme_back_to_lyrics"),
            ) {
                Text("回到歌词")
            }
        }
        if (onReassignOccurrence != null) {
            // Ticket 08: every repetition is its own reassignment target; the
            // second 生 in a line is never selected by spelling alone.
            Text(
                text = "出现位置（${lexeme.occurrences.size} 处）",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.testTag("lexeme_occurrences_header"),
            )
            lexeme.occurrences.forEachIndexed { index, item ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("lexeme_occurrence_${item.occurrenceId}"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "第 ${index + 1} 处 · 第 ${item.lineOrder} 句 · " +
                            "偏移 ${item.utf16Start}–${item.utf16End} · 「${item.surface}」",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("lexeme_occurrence_context_${item.occurrenceId}"),
                    )
                    TextButton(
                        onClick = { onReassignOccurrence(item) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("lexeme_occurrence_reassign_${item.occurrenceId}"),
                    ) {
                        Text("更换关联词条")
                    }
                }
            }
        }
        if (practiceHost != null) {
            // Ticket 08: the same editor sits under the chosen occurrence's
            // original line. The occurrence and lyric line identities are only
            // projected, never rewritten.
            PracticeContextCard(
                host = practiceHost.copy(
                    clipOccurrenceId = occurrence.occurrenceId,
                    clipUtf16Start = occurrence.utf16Start,
                    clipUtf16End = occurrence.utf16End,
                    clipSelectedText = occurrence.surface,
                    lineLexemes = lexeme.occurrences,
                ),
                line = practiceLineOf(
                    trackId = practiceTrackId,
                    lyricLineId = occurrence.lyricLineId,
                    lineOrder = occurrence.lineOrder,
                    language = occurrence.language,
                    lineText = occurrence.lineText,
                    startMs = occurrence.lineStartMs,
                    endMs = occurrence.lineEndMs,
                    // Ticket 29: the chosen occurrence's original LRC evidence,
                    // not a re-derived copy, drives timed-word recovery here.
                    rawText = occurrence.lineRawText ?: occurrence.lineText,
                    rawStartTimeMs = occurrence.lineRawStartMs ?: occurrence.lineStartMs,
                    rawEndTimeMs = occurrence.lineRawEndMs,
                    inlineTimingMs = occurrence.lineInlineTimingMs,
                    timingSource = occurrence.lineTimingSource
                        ?: com.lyricautopsy.app.data.LyricTimingSource.DERIVED.storageKey,
                    // Ticket 14: keep the live line's version/key so clip saves
                    // and word timing stay on this exact active version line.
                    versionUuid = occurrence.versionUuid,
                    lineKey = occurrence.lineKey,
                ),
                contextKey = "lexeme_${lexeme.lexemeId}_${occurrence.occurrenceId}",
                tagPrefix = "lexeme${lexeme.lexemeId}",
                previewingThisLine = previewing,
            )
        }
        if (!playable && !previewing) {
            Text(
                text = "未关联音频或该句时间轴不可用，无法试听原句" +
                    "（歌词与学习进度不受影响）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("lexeme_play_unavailable"),
            )
        }
    }
}

/**
 * The one colour every T14.10 grammar state is rendered in, shared by the detail
 * card and the library badge so the two screens cannot disagree.
 *
 * A stale pack uses the tertiary (warning) colour rather than the error colour:
 * its hints are still readable, they are only known to be out of date. A
 * rejected import is an error; everything else (including [GrammarPackState.NONE])
 * stays in the neutral on-surface colour.
 */
@Composable
internal fun grammarPackStateColor(state: GrammarPackState): Color = when (state) {
    GrammarPackState.STALE -> MaterialTheme.colorScheme.tertiary
    GrammarPackState.REJECTED -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * One line of T14.10 grammar state text.
 *
 * The wording comes from [GrammarPackState.label] alone, so the detail card and
 * the library badge can never describe the same state two different ways, and
 * the colour comes from [grammarPackStateColor] for the same reason.
 *
 * [GrammarPackState.NONE] is only rendered here when a pack actually exists but
 * has no usable hint; with no pack at all the screen shows its own neutral
 * "not generated" line instead.
 */
@Composable
private fun GrammarPackStateText(
    state: GrammarPackState,
    tag: String,
) {
    Text(
        text = state.label,
        style = MaterialTheme.typography.bodySmall,
        color = grammarPackStateColor(state),
        modifier = Modifier.testTag(tag),
    )
}

/**
 * The learner-owned part of an expanded card: note, tags, hidden flag,
 * familiarity and a meaning correction.
 *
 * Drafts are local (`rememberSaveable`) so typing survives recomposition; a save
 * button hands the value to the repository, which is the only writer. The card
 * still renders the source values it always did — this block only *adds* the
 * learner's layer beside them.
 *
 * Internal rather than private so the editor's own controls (long, form-like
 * content that does not fit in one screenful of a lazy card) can be driven
 * directly by a focused UI test.
 */
@Composable
internal fun LexemeUserContentEditor(
    lexemeId: Long,
    content: LexemeUserContent?,
    actions: LexemeCardActions,
    language: String = "en",
    onDismiss: (() -> Unit)? = null,
    /** Ticket 04: corrections resolve over the saved creation snapshot, including blanks. */
    learnerCreated: Boolean = false,
    /** Ticket 04/07: learner-written recall cue stored on the lexeme row. */
    recallCue: String? = null,
) {
    val japanese = language == "ja"
    val pronunciationField = if (japanese) UserOverrideField.READING else UserOverrideField.IPA
    val storedPronunciation = if (japanese) content?.readingOverride else content?.ipaOverride
    // null = "not edited in this session", so the stored value is shown.
    var noteDraft by rememberSaveable(lexemeId) { mutableStateOf<String?>(null) }
    var tagDraft by rememberSaveable(lexemeId) { mutableStateOf("") }
    var overrideDraft by rememberSaveable(lexemeId) { mutableStateOf<String?>(null) }
    var pronunciationDraft by rememberSaveable(lexemeId) { mutableStateOf<String?>(null) }
    var recallCueDraft by rememberSaveable(lexemeId) { mutableStateOf<String?>(null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_user_content"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "我的内容",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
        )
        StudyTextField(
            value = noteDraft ?: content?.note.orEmpty(),
            onValueChange = { noteDraft = it },
            label = "笔记",
            minLines = 2,
            imeAction = ImeAction.Done,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lexeme_note_field"),
        )
        PrimaryStudyButton(
            onClick = {
                actions.setNote(lexemeId, noteDraft ?: content?.note)
                noteDraft = null
            },
            modifier = Modifier.testTag("lexeme_note_save"),
        ) {
            Text("保存笔记")
        }
        Text(
            text = "标签",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (content?.tags.isNullOrEmpty()) {
            Text(
                text = "还没有标签",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("lexeme_tags_empty"),
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                content?.tags.orEmpty().forEach { tag ->
                    InputChip(
                        selected = true,
                        onClick = { actions.removeTag(lexemeId, tag) },
                        label = { Text("$tag ✕", fontWeight = FontWeight.Bold) },
                        modifier = Modifier.testTag("lexeme_tag_remove_$tag"),
                        colors = InputChipDefaults.inputChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            2.dp,
                            MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            StudyTextField(
                value = tagDraft,
                onValueChange = { tagDraft = it },
                label = "添加标签",
                singleLine = true,
                imeAction = ImeAction.Done,
                onImeAction = {
                    actions.addTag(lexemeId, tagDraft)
                    tagDraft = ""
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("lexeme_tag_input"),
            )
            SecondaryStudyButton(
                onClick = {
                    actions.addTag(lexemeId, tagDraft)
                    tagDraft = ""
                },
                enabled = tagDraft.isNotBlank(),
                modifier = Modifier.testTag("lexeme_tag_add"),
            ) {
                Text("添加")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "隐藏该词条",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = content?.hidden == true,
                onCheckedChange = { hidden -> actions.setHidden(lexemeId, hidden) },
                modifier = Modifier.testTag("lexeme_hidden_toggle"),
            )
        }
        Text(
            text = "熟悉度",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FamiliarityChip(
                familiarity = Familiarity.UNKNOWN,
                label = "未知",
                testTag = "lexeme_familiarity_unknown",
                selected = content?.familiarity ?: Familiarity.UNKNOWN,
                onClick = { actions.setFamiliarity(lexemeId, Familiarity.UNKNOWN) },
            )
            FamiliarityChip(
                familiarity = Familiarity.LEARNING,
                label = "学习中",
                testTag = "lexeme_familiarity_learning",
                selected = content?.familiarity ?: Familiarity.UNKNOWN,
                onClick = { actions.setFamiliarity(lexemeId, Familiarity.LEARNING) },
            )
            FamiliarityChip(
                familiarity = Familiarity.KNOWN,
                label = "已掌握",
                testTag = "lexeme_familiarity_known",
                selected = content?.familiarity ?: Familiarity.UNKNOWN,
                onClick = { actions.setFamiliarity(lexemeId, Familiarity.KNOWN) },
            )
        }
        // Ticket 07: every learning entry may carry its own learner-written cue,
        // including extracted same-headword peers.
        StudyTextField(
            value = recallCueDraft ?: recallCue.orEmpty(),
            onValueChange = { recallCueDraft = it },
            label = "区分提示（仅用于区分同名词条）",
            imeAction = ImeAction.Done,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lexeme_recall_cue_field"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TertiaryStudyButton(
                onClick = {
                    actions.setRecallCue(lexemeId, recallCueDraft ?: recallCue)
                    recallCueDraft = null
                },
                enabled = recallCueDraft != null && recallCueDraft != recallCue.orEmpty(),
                modifier = Modifier.testTag("lexeme_recall_cue_save"),
            ) {
                Text("保存区分提示")
            }
        }
        StudyTextField(
            value = overrideDraft ?: content?.meaningOverride.orEmpty(),
            onValueChange = { overrideDraft = it },
            label = if (learnerCreated) {
                "修改释义（不改动创建时的值）"
            } else {
                "纠正释义（不改动词典原文）"
            },
            imeAction = ImeAction.Done,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lexeme_meaning_override_field"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TertiaryStudyButton(
                onClick = {
                    actions.clearOverride(lexemeId, UserOverrideField.MEANING)
                    overrideDraft = null
                },
                enabled = !content?.meaningOverride.isNullOrEmpty() || !overrideDraft.isNullOrEmpty(),
                modifier = Modifier.testTag("lexeme_meaning_override_clear"),
            ) {
                Text(if (learnerCreated) "恢复创建时的释义" else "恢复默认释义")
            }
        }
        StudyTextField(
            value = pronunciationDraft ?: storedPronunciation.orEmpty(),
            onValueChange = { pronunciationDraft = it },
            label = if (japanese) {
                if (learnerCreated) {
                    "修改读音（假名，不改动创建时的值）"
                } else {
                    "纠正读音（假名，不改动词典原文）"
                }
            } else {
                if (learnerCreated) {
                    "修改读音（IPA，不改动创建时的值）"
                } else {
                    "纠正读音（IPA，不改动词典原文）"
                }
            },
            imeAction = ImeAction.Done,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("lexeme_pronunciation_override_field"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TertiaryStudyButton(
                onClick = {
                    actions.clearOverride(lexemeId, pronunciationField)
                    pronunciationDraft = null
                },
                enabled = !storedPronunciation.isNullOrEmpty() || !pronunciationDraft.isNullOrEmpty(),
                modifier = Modifier.testTag("lexeme_pronunciation_override_clear"),
            ) {
                Text(if (learnerCreated) "恢复创建时的读音" else "恢复默认读音")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PrimaryStudyButton(
                onClick = {
                    val storedMeaning = content?.meaningOverride.orEmpty()
                    val newMeaning = overrideDraft ?: storedMeaning
                    if (overrideDraft != null && newMeaning.trim() != storedMeaning.trim()) {
                        actions.setOverride(
                            lexemeId,
                            UserOverrideField.MEANING,
                            newMeaning,
                        )
                    }
                    val newPronunciation = pronunciationDraft ?: storedPronunciation.orEmpty()
                    if (pronunciationDraft != null &&
                        newPronunciation.trim() != storedPronunciation.orEmpty().trim()
                    ) {
                        actions.setOverride(lexemeId, pronunciationField, newPronunciation)
                    }
                    overrideDraft = null
                    pronunciationDraft = null
                },
                modifier = Modifier.testTag("lexeme_meaning_override_save"),
            ) {
                Text("保存纠正")
            }
            if (onDismiss != null) {
                SecondaryStudyButton(
                    onClick = {
                        overrideDraft = null
                        pronunciationDraft = null
                        onDismiss()
                    },
                    modifier = Modifier.testTag("lexeme_correction_cancel"),
                ) {
                    Text("取消")
                }
            }
        }
    }
}

@Composable
private fun FamiliarityChip(
    familiarity: Familiarity,
    label: String,
    testTag: String,
    selected: Familiarity,
    onClick: () -> Unit,
) {
    StudyChoiceChip(
        label = label,
        selected = selected == familiarity,
        onClick = onClick,
        modifier = Modifier.testTag(testTag),
    )
}

/** Head form pronunciation with a Ticket 10 correction or Ticket 06 imported fallback applied, or an explicit dash. */
private fun lexemePronunciation(
    lexeme: BrowsedLexeme,
    content: LexemeUserContent? = null,
    imported: ImportedLexemeFields? = null,
): String {
    val language = lexeme.occurrences.firstOrNull()?.language ?: "en"
    val resolved = resolveLexemeFields(
        language = language,
        builtInMeaning = lexeme.dictionaryMeaning,
        builtInIpa = lexeme.ipa,
        builtInReading = lexeme.reading,
        builtInPartOfSpeech = lexeme.partOfSpeech,
        meaningOverride = content?.meaningOverride,
        ipaOverride = content?.ipaOverride,
        readingOverride = content?.readingOverride,
        imported = imported,
    )
    val value = resolved.pronunciation.value ?: return "—"
    val marker = when (resolved.pronunciation.origin) {
        FieldOrigin.USER_CORRECTION -> " · ${resolved.pronunciation.origin.label}"
        FieldOrigin.IMPORTED -> " · ${resolved.pronunciation.origin.label}"
        else -> ""
    }
    return if (language == "ja") "（$value$marker）" else "$value$marker"
}

/**
 * Header row: back, the screen title and the mode switch.
 *
 * Both modes live in one row so switching never costs vertical space — the
 * lyric browser below is height-sensitive and must keep its T04 layout.
 */
@Composable
private fun TrackDetailHeader(
    identity: TrackDetailIdentity,
    exportMenuExpanded: Boolean,
    onExportMenuExpandedChange: (Boolean) -> Unit,
    onExportGrammar: () -> Unit,
    onExportAnkiCsv: () -> Unit,
    hasAnkiCsvExport: Boolean,
    hasUserContentTransfer: Boolean,
    onTransferUserContent: () -> Unit,
    hasPracticeClips: Boolean = false,
    onOpenPracticeClips: () -> Unit = {},
    onOpenExternalAnnotation: () -> Unit,
    onOpenPracticeSettings: () -> Unit,
    onBack: () -> Unit,
    onOpenLyricManagement: () -> Unit = {},
    onOpenReextractionPreview: () -> Unit = {},
    onOpenLearningScope: (() -> Unit)? = null,
    onRelinkAudio: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The id stays in a test tag only; it is never rendered as text.
            .testTag("track_detail_track_${identity.trackId}"),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier.testTag("track_detail_back"),
            ) {
                Text("返回曲库")
            }
            Text(
                text = identity.displayTitle,
                style = MaterialTheme.typography.titleLarge,
                // The song title stays in the fixed top bar and yields width to
                // the back action on narrow screens and at larger font scales.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("track_detail_song_title")
                    .semantics { heading() },
            )
            androidx.compose.material3.IconButton(
                onClick = { onExportMenuExpandedChange(true) },
                modifier = Modifier
                    .testTag("track_detail_overflow")
                    .semantics { contentDescription = "本曲更多操作" },
            ) {
                Text("⋮", style = MaterialTheme.typography.titleLarge)
            }
            DropdownMenu(
                expanded = exportMenuExpanded,
                onDismissRequest = { onExportMenuExpandedChange(false) },
            ) {
                if (onRelinkAudio != null) {
                    DropdownMenuItem(text = { Text("更换音频") }, onClick = {
                        onExportMenuExpandedChange(false)
                        onRelinkAudio()
                    }, modifier = Modifier.testTag("menu_replace_audio"))
                }
                // Ticket 18: version switching/management lives in Song details
                // under ⋮ → 歌词管理, never in the reader or title bar.
                DropdownMenuItem(
                    text = { Text("歌词管理") },
                    onClick = {
                        onExportMenuExpandedChange(false)
                        onOpenLyricManagement()
                    },
                    modifier = Modifier.testTag("menu_lyric_management"),
                )
                // Ticket 19: read-only comparison of refreshed language data
                // against this Song's active Lyric version.
                DropdownMenuItem(
                    text = { Text("重新提取词条") },
                    onClick = {
                        onExportMenuExpandedChange(false)
                        onOpenReextractionPreview()
                    },
                    modifier = Modifier.testTag("menu_reextraction_preview"),
                )
                if (onOpenLearningScope != null) {
                    DropdownMenuItem(
                        text = { Text("学习范围") },
                        onClick = {
                            onExportMenuExpandedChange(false)
                            onOpenLearningScope()
                        },
                        modifier = Modifier.testTag("menu_learning_scope"),
                    )
                }
                DropdownMenuItem(
                    text = { Text("外部标注") },
                    onClick = {
                        onExportMenuExpandedChange(false)
                        onOpenExternalAnnotation()
                    },
                    modifier = Modifier.testTag("menu_external_annotation"),
                )
                DropdownMenuItem(
                    text = { Text("精听设置") },
                    onClick = {
                        onExportMenuExpandedChange(false)
                        onOpenPracticeSettings()
                    },
                    modifier = Modifier.testTag("menu_practice_settings"),
                )
                if (hasPracticeClips) {
                    DropdownMenuItem(
                        text = { Text("练习片段") },
                        onClick = {
                            onExportMenuExpandedChange(false)
                            onOpenPracticeClips()
                        },
                        modifier = Modifier.testTag("menu_practice_clips"),
                    )
                }
                if (hasUserContentTransfer) {
                    DropdownMenuItem(
                        text = { Text("移转本曲用户内容") },
                        onClick = {
                            onExportMenuExpandedChange(false)
                            onTransferUserContent()
                        },
                        modifier = Modifier.testTag("menu_transfer_user_content"),
                    )
                }
                DropdownMenuItem(
                    text = { Text("导出语法请求") },
                    onClick = {
                        onExportMenuExpandedChange(false)
                        onExportGrammar()
                    },
                    modifier = Modifier.testTag("menu_export_grammar"),
                )
                if (hasAnkiCsvExport) {
                    DropdownMenuItem(
                        text = { Text("导出 Anki/CSV") },
                        onClick = {
                            onExportMenuExpandedChange(false)
                            onExportAnkiCsv()
                        },
                        modifier = Modifier.testTag("menu_export_anki_csv"),
                    )
                }
            }
        }
        LabeledValueRow(
            label = "歌手",
            value = identity.displayArtist,
            modifier = Modifier.testTag("track_detail_artist"),
        )
    }
}

/**
 * Main-player controls plus explicit text state. A missing or unusable audio
 * source disables playback and says which next step to take, instead of a
 * button that silently does nothing.
 */
@Composable
private fun TrackPlaybackBar(
    track: TrackDetailIdentity,
    decision: MediaHealthDecision,
    hasMediaSource: Boolean,
    audioUri: String?,
    playback: PlaybackController?,
    state: PlaybackState,
    followPlayback: Boolean,
    positionMs: Long,
    durationMs: Long,
    seekEnabled: Boolean,
    onToggleFollow: () -> Unit,
    onSeek: (Long) -> Unit,
    onRelinkAudio: (() -> Unit)? = null,
    /** Ticket 17: the reader keeps these texts in its body to stay compact. */
    showDiagnostics: Boolean = true,
    /**
     * Ticket 17 · layout A at large text or a short viewport: the transport keeps
     * the same controls and tags but drops to two tight rows so the pinned
     * current lyric and the line list keep a usable viewport.
     */
    compact: Boolean = false,
) {
    val blocked = decision.isUnavailable
    val parked = state as? PlaybackState.MainPausedForPreview
    val mainLabel = when {
        state is PlaybackState.PlayingMain && state.trackId == track.trackId -> "暂停整曲"
        parked?.trackId == track.trackId && parked.wasPlaying -> "恢复全曲"
        else -> "播放整曲"
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("track_playback_bar"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = {
                        when {
                            state is PlaybackState.PlayingMain && state.trackId == track.trackId ->
                                playback?.pauseMain()
                            parked?.trackId == track.trackId && parked.wasPlaying ->
                                playback?.restoreMainIfAppropriate()
                            audioUri != null ->
                                playback?.playTrack(track.trackId, audioUri)
                        }
                    },
                    enabled = playback != null && audioUri != null && !blocked,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = if (compact) 40.dp else 48.dp)
                        .testTag("main_play_pause")
                        .semantics { contentDescription = mainLabel },
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (mainLabel == "暂停整曲") "Ⅱ" else "▶")
                        if (!compact) Text(mainLabel)
                    }
                }
                Text(
                    text = if (audioUri == null || blocked) "音频不可用" else mainStateLabel(state),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("main_play_state")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                androidx.compose.material3.TextButton(
                    onClick = onToggleFollow,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = if (compact) 40.dp else 48.dp)
                        .testTag("follow_playback")
                        .semantics { this[androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] =
                            if (followPlayback) androidx.compose.ui.state.ToggleableState.On
                            else androidx.compose.ui.state.ToggleableState.Off },
                ) {
                    Text(
                        text = if (compact) {
                            if (followPlayback) "跟随：开" else "跟随：关"
                        } else {
                            if (followPlayback) "跟随播放：开" else "跟随播放：关"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = formatPlaybackTime(positionMs),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("playback_elapsed"),
                )
                Slider(
                    value = positionMs.coerceIn(0L, durationMs.coerceAtLeast(1L)).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    enabled = seekEnabled && durationMs > 0L,
                    valueRange = 0f..durationMs.coerceAtLeast(1L).toFloat(),
                    modifier = Modifier
                        .weight(1f)
                        .then(if (compact) Modifier.height(28.dp) else Modifier)
                        .testTag("playback_seek")
                        .semantics { contentDescription = "播放进度" },
                )
                Text(
                    text = formatPlaybackTime(durationMs),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("playback_duration"),
                )
            }
            if (showDiagnostics) {
                TrackPlaybackDiagnostics(
                    decision = decision,
                    hasMediaSource = hasMediaSource,
                    state = state,
                )
            }
            if (blocked || audioUri == null) {
                // Ticket 17 · layout A: this state stays compact. The transport is
                // pinned above the current lyric and the card list, and a tall
                // unavailable panel would leave no reading space at all. The
                // recovery action moves onto the reason's own row.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("audio_unavailable_card"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = MEDIA_UNAVAILABLE_TITLE,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .testTag("main_play_unavailable")
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        Text(
                            text = MEDIA_UNAVAILABLE_MESSAGE,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("main_play_unavailable_detail"),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "原因：${decision.unavailableReason}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("main_play_unavailable_reason"),
                        )
                        if (onRelinkAudio != null) {
                            TextButton(
                                onClick = onRelinkAudio,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("track_relink_audio"),
                            ) { Text("重新关联音频") }
                        }
                    }
                }
            }
            if (state is PlaybackState.Error) {
                StudyStateBanner(
                    text = "播放失败（${stageLabel(state.stage)}）：${state.message}。" +
                        "请重试或重新关联音频；歌词与学习进度未被修改。",
                    modifier = Modifier
                        .testTag("playback_error")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state is PlaybackState.Error && state.stage == PlaybackStage.MAIN) {
                // A failed player is idle: the retry must re-prepare the media,
                // not just seek and play, or the retry stays silent.
                SecondaryStudyButton(
                    onClick = { audioUri?.let { playback?.retryMain(it) } },
                    enabled = playback != null && audioUri != null && !blocked,
                    modifier = Modifier.testTag("main_retry"),
                ) {
                    Text("重试整曲")
                }
            }
            if (state is PlaybackState.Error && state.stage == PlaybackStage.PREVIEW) {
                // The failing player is the preview one, so the retry replays the
                // last clip instead of restarting the whole song.
                SecondaryStudyButton(
                    onClick = { playback?.retryPreview() },
                    enabled = playback != null && audioUri != null && !blocked,
                    modifier = Modifier.testTag("preview_retry"),
                ) {
                    Text("重试本句")
                }
            }
        }
    }
}

/**
 * Ticket 17 · layout A: the transport's text diagnostics. The reader keeps them
 * in the scrolling body below the pinned controls so the transport stays short;
 * other call sites render them inside the bar itself.
 */
@Composable
private fun TrackPlaybackDiagnostics(
    decision: MediaHealthDecision,
    hasMediaSource: Boolean,
    state: PlaybackState,
) {
    Text(
        text = "音频状态：${if (!hasMediaSource) "未关联音频" else mediaHealthLabel(decision)}",
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("track_media_health"),
    )
    if (decision.isTemporary) {
        Text(
            text = decision.warning ?: MEDIA_TEMPORARY_WARNING,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier
                .testTag("track_media_temporary_warning")
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    Text(
        text = previewStatusLabel(state),
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .testTag("preview_status")
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun LyricLineBrowser(
    onLookup: ((LexemeLookupTarget) -> Unit)?,
    focusedOccurrence: Long?,
    modifier: Modifier = Modifier,
    /**
     * Ticket 17 · layout A: the waveform and transport, rendered above the
     * pinned current lyric, its translation and the line list so they stay in
     * view. Empty keeps a caller's list-only header.
     */
    topContent: @Composable () -> Unit = {},
    /**
     * Ticket 17 · layout A at large text or a short viewport: the pinned
     * current-line card converges to a one-line summary with an expand entry,
     * so the line list keeps a viewport a row can actually use.
     */
    compactFixed: Boolean = false,
    /** Ticket 15: projection-backed underline rendering (off keeps pre-marker behavior). */
    studyMode: Boolean = false,
    showStudyMarkers: Boolean = false,
    markedLexemeIds: Set<Long> = emptySet(),
    lineLexemesByLine: Map<Long, List<LineLexeme>> = emptyMap(),
    contexts: List<LyricLineContext>?,
    selectedIndex: Int,
    revealSelectedContextOnOpen: Boolean,
    onSelectedContextRevealed: () -> Unit,
    /** Ticket 10: screen-only visibility passed down to every lyric row. */
    translationUi: TranslationUiState = TranslationUiState(),
    onToggleTranslation: (Long) -> Unit = {},
    onToggleShowTranslations: () -> Unit = {},
    headerContent: @Composable () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onPreviewLine: (Int) -> Unit,
    trackDurationMs: Long?,
    canPlayAudio: Boolean,
    playbackState: PlaybackState,
    practiceLineId: Long,
    practiceStartMs: Long,
    practiceEndMs: Long,
    practiceFocusEnd: Boolean,
    practiceFullRange: Boolean,
    onTogglePracticeFullRange: () -> Unit,
    showPracticeMarkers: Boolean,
    practiceMarkError: String,
    practiceDraftSyncVersion: Long,
    practiceDraftSyncEndpoint: Boolean?,
    dragStepMs: Long,
    nudgeStepMs: Long,
    practiceLayout: PracticeLayout,
    practiceAudioUri: String?,
    waveformPlayheadMs: Long?,
    waveformLoader: PracticeWaveformLoader?,
    /** Ticket 22: the screen's one preparation seam, shared by every line. */
    waveformRepository: PracticeWaveformRepository?,
    onSelectPracticeLayout: (PracticeLayout) -> Unit,
    practiceSpeed: Float,
    practiceRepeatCount: Int,
    practiceGapMs: Long,
    onChangePracticeSpeed: (Float) -> Unit,
    onChangePracticeRepeatCount: (Int) -> Unit,
    onChangePracticeGapMs: (Long) -> Unit,
    practiceAutoAudition: Boolean,
    onChangePracticeAutoAudition: (Boolean) -> Unit,
    onOpenPracticeSettings: () -> Unit,
    onMarkPracticeEndpoint: (Boolean) -> Unit,
    onPracticeFocusEnd: (Boolean) -> Unit,
    onOpenPractice: (LyricLineEntity) -> Unit,
    onClosePractice: () -> Unit,
    onPracticeRangeChange: (Long, Long) -> Unit,
    onBoundaryEdit: (Boolean, Long, Long) -> Unit,
    onPracticePlayback: (LyricLineEntity, Boolean) -> Unit,
    onPracticeLinePlayback: (LyricLineEntity, Boolean) -> Unit,
    onPracticeStop: () -> Unit,
    onPracticeSave: (() -> Unit)? = null,
    onToggleLoop: (LyricLineEntity) -> Unit,
    lexemeDataSource: LexemeDataSource? = null,
    wordTimingSource: PracticeWordTimingSource = PracticeWordTimingSource.Empty,
    wordGesture: PracticeWordGesture = PracticeWordGesture(),
    wordHint: String = PRACTICE_WORD_HINT_START,
    wordTokenization: PracticeTokenization = PracticeTokenization(emptyList(), false, false),
    onWordTap: (Int) -> Unit = {},
    onWordCandidateAudition: (PracticeWordCandidate) -> Unit = {},
    onWordCandidateChoose: (PracticeWordCandidate) -> Unit = {},
    onManualWordEdit: () -> Unit = {},
    onWordReset: () -> Unit = {},
) {
    val selected = contexts?.getOrNull(selectedIndex)
    val selectedLineId = selected?.current?.lyricLineId
    val lexemeFlow = remember(selectedLineId, lexemeDataSource) {
        if (selectedLineId == null) flowOf(emptyList())
        else lexemeDataSource?.observeLineLexemes(selectedLineId) ?: flowOf(emptyList())
    }
    val rawLineLexemes by lexemeFlow.collectAsState(initial = emptyList())
    val selectedVersion = selected?.current?.versionUuid
    val lineLexemes = remember(rawLineLexemes, selectedVersion) {
        rawLineLexemes.filter { it.belongsToVersion(selectedVersion) }
    }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val practiceImePadding = if (practiceLineId != 0L) Modifier.imePadding() else Modifier
    // A row tap selects in place, so the learner keeps the passage they were
    // reading. The current-line card stays pinned while the list scrolls.
    // Cheap recomposition: the control only appears once something sits above
    // the viewport, and hides again at the top.
    val canScrollBack by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    LaunchedEffect(contexts, revealSelectedContextOnOpen, selectedIndex) {
        if (revealSelectedContextOnOpen && !contexts.isNullOrEmpty()) {
            listState.scrollToItem(2 + selectedIndex.coerceIn(0, contexts.lastIndex))
            onSelectedContextRevealed()
        }
    }
    // The action row stays in place while the editor grows beneath it. Bring
    // that same row back near the top so the expanded controls remain visible.
    LaunchedEffect(practiceLineId) {
        val index = contexts?.indexOfFirst { it.current.lyricLineId == practiceLineId } ?: -1
        if (practiceLineId != 0L && index >= 0) {
            val longRecording = (trackDurationMs ?: 0L) > 20_000L
            if (longRecording) {
                listState.scrollToItem(2 + index)
                listState.scroll { scrollBy(360f) }
            } else {
                val actionOffset = with(density) { 96.dp.toPx().toInt() }
                listState.scrollToItem(2 + index, scrollOffset = actionOffset)
            }
        }
    }
    // The keyboard lifts the whole reading area, so the floating control keeps
    // the same bottom-right place above it instead of drifting over the text.
    Column(modifier = modifier.fillMaxSize().then(practiceImePadding)) {
        // Ticket 17: the transport is pinned above everything the learner reads.
        // It is height-capped with its own scroll so the current lyric and the
        // line list always keep room, even at large text on a narrow screen.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp)
                .verticalScroll(rememberScrollState())
                .testTag("pinned_transport"),
        ) {
            topContent()
        }
        when {
            contexts == null -> {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    headerContent()
                }
                Text(
                    text = "正在加载歌词…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("lyric_lines_loading"),
                )
            }
            contexts.isEmpty() -> {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    headerContent()
                }
                Text(
                    text = "该歌曲没有歌词行；重新导入带 LRC 的歌曲后可逐句浏览。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("lyric_lines_empty"),
                )
            }
            else -> {
                val current = requireNotNull(selected)
                val currentLine = current.current
                val lineIndex = selectedIndex.coerceIn(0, contexts.lastIndex)
                val practiceOnCurrent = practiceLineId == currentLine.lyricLineId
                // Ticket 17: at large text the pinned card starts collapsed and
                // expands on request, so the list below keeps a usable height.
                var compactCardExpanded by rememberSaveable(currentLine.lyricLineId) {
                    mutableStateOf(false)
                }
                val startTimeText = formatLyricTime(
                    LyricTimingLayers.from(currentLine).normalized.startTimeMs,
                )
                if (compactFixed && !compactCardExpanded) {
                    CompactLyricContextCard(
                        context = current,
                        lineIndex = lineIndex,
                        lineCount = contexts.size,
                        startTimeText = startTimeText,
                        translationUi = translationUi,
                        onPrevious = {
                            if (lineIndex > 0) onSelectIndex(lineIndex - 1)
                        },
                        onNext = {
                            if (lineIndex < contexts.lastIndex) onSelectIndex(lineIndex + 1)
                        },
                        onExpand = { compactCardExpanded = true },
                    )
                } else {
                    LyricContextCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (compactFixed) 220.dp else 168.dp)
                            .verticalScroll(rememberScrollState()),
                        onLookup = onLookup,
                        focusedOccurrence = focusedOccurrence,
                        context = current,
                        lineIndex = lineIndex,
                        lineCount = contexts.size,
                        onPrevious = {
                            if (lineIndex > 0) onSelectIndex(lineIndex - 1)
                        },
                        onNext = {
                            if (lineIndex < contexts.lastIndex) onSelectIndex(lineIndex + 1)
                        },
                        startTimeText = startTimeText,
                        lineLexemes = lineLexemes,
                        studyMode = studyMode,
                        showStudyMarkers = showStudyMarkers,
                        markedLexemeIds = markedLexemeIds,
                        translationUi = translationUi,
                        onToggleTranslation = onToggleTranslation,
                        practiceExpanded = practiceOnCurrent,
                        practiceAvailable = canPlayAudio &&
                            (isPracticeRange(currentLine) || (trackDurationMs ?: 0L) >= 50L) &&
                            ((trackDurationMs ?: 0L) < 1L || (trackDurationMs ?: 0L) >= 50L),
                        onOpenPractice = { onOpenPractice(currentLine) },
                        onClosePractice = onClosePractice,
                        onCollapse = if (compactFixed) {
                            { compactCardExpanded = false }
                        } else {
                            null
                        },
                    )
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("lyric_study_body"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        // Room below the final row keeps its action row clear of the floating
                        // return control, and of the keyboard when the practice editor is open.
                        contentPadding = PaddingValues(bottom = 120.dp),
                    ) {
                    item(key = "lyric_study_controls") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            headerContent()
                        }
                    }
                    item(key = "lyric_line_list_title") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "全部歌词（点击任意一句设为当前句）",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lyric_line_list_title"),
                            )
                            // Storyboard S3: the compact 译文 toggle sits beside
                            // the sentence count. A file with no translations
                            // has nothing to toggle, so no control is shown.
                            if (contexts.any { !it.current.translationText.isNullOrBlank() }) {
                                TextButton(
                                    onClick = onToggleShowTranslations,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("translation_global_toggle")
                                        .semantics {
                                            contentDescription = "译文开关"
                                            stateDescription = if (translationUi.showGlobally) {
                                                "全曲显示"
                                            } else {
                                                "全曲隐藏"
                                            }
                                        },
                                ) { Text("译文", style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }
                    itemsIndexed(
                        items = contexts,
                        key = { _, context -> context.current.lyricLineId },
                    ) { index, context ->
                        val line = context.current
                        val preview = playbackState as? PlaybackState.Previewing
                        // Ticket 13: one match for the row's line and managed
                        // pass plan; pass, total and gap all read from it.
                        val managedPassPreview = preview?.takeIf {
                            it.lineId == line.lyricLineId &&
                                it.purpose.usesManagedPasses()
                        }
                        val previewing = preview?.lineId == line.lyricLineId &&
                            preview.purpose.isReaderPreview()
                        LyricLineRow(
                            context = context,
                            trackDurationMs = trackDurationMs,
                            lineIndex = index,
                            lineCount = contexts.size,
                            selected = index == selectedIndex,
                            lexemeDataSource = lexemeDataSource,
                            // A row tap selects in place and updates the pinned
                            // current-line card without moving the list.
                            onClick = { onSelectIndex(index) },
                            translationUi = translationUi,
                            onToggleTranslation = onToggleTranslation,
                            studyMode = studyMode,
                            showStudyMarkers = showStudyMarkers,
                            markedLexemeIds = markedLexemeIds,
                            lexemes = lineLexemesByLine[line.lyricLineId].orEmpty(),
                            previewEnabled = canPlayAudio && isPreviewable(line) && isLyricRangeAvailable(line, trackDurationMs),
                            previewing = previewing,
                            practicePlaying = preview?.lineId == line.lyricLineId &&
                                (preview.purpose == PlaybackPurpose.PRACTICE ||
                                    preview.purpose == PlaybackPurpose.AUDITION ||
                                    // Ticket 02: expanded 原句/单句循环 still show 停止.
                                    preview.purpose == PlaybackPurpose.CURRENT_LINE),
                            loopEnabled = preview?.let {
                                it.lineId == line.lyricLineId &&
                                    it.loop &&
                                    it.startMs == line.startTimeMs &&
                                    it.endMs == line.endTimeMs
                            } == true,
                            onPreview = { onPreviewLine(index) },
                            onToggleLoop = { onToggleLoop(line) },
                            practiceExpanded = practiceLineId == line.lyricLineId,
                            practiceStartMs = practiceStartMs,
                            practiceEndMs = practiceEndMs,
                            practiceFocusEnd = practiceFocusEnd,
                            practiceFullRange = practiceFullRange,
                            onTogglePracticeFullRange = onTogglePracticeFullRange,
                            showPracticeMarkers = showPracticeMarkers,
                            practiceMarkError = practiceMarkError,
                            practiceDraftSyncVersion = practiceDraftSyncVersion,
                            practiceDraftSyncEndpoint = practiceDraftSyncEndpoint,
                            dragStepMs = dragStepMs,
                            nudgeStepMs = nudgeStepMs,
                            practiceLayout = practiceLayout,
                            practiceAudioUri = practiceAudioUri,
                            waveformPlayheadMs = waveformPlayheadMs,
                            waveformLoader = waveformLoader,
                            waveformRepository = waveformRepository,
                            onSelectPracticeLayout = onSelectPracticeLayout,
                            wordTokens = wordTokenization.tokens,
                            wordHint = wordHint,
                            wordPartialEvidence = wordTokenization.partialEvidence,
                            wordAnchor = wordGesture.anchorTokenIndex,
                            wordSelected = wordGesture.selection,
                            wordCandidates = wordTokenization.tokens.firstOrNull {
                                it.utf16Start == wordGesture.selection?.utf16Start &&
                                    it.utf16End == wordGesture.selection?.utf16End
                            }?.candidates.orEmpty(),
                            onWordTap = onWordTap,
                            onWordCandidateAudition = onWordCandidateAudition,
                            onWordCandidateChoose = onWordCandidateChoose,
                            onManualWordEdit = onManualWordEdit,
                            onWordReset = onWordReset,
                            practiceSpeed = practiceSpeed,
                            practiceRepeatCount = practiceRepeatCount,
                            practiceGapMs = practiceGapMs,
                            onChangePracticeSpeed = onChangePracticeSpeed,
                            onChangePracticeRepeatCount = onChangePracticeRepeatCount,
                            onChangePracticeGapMs = onChangePracticeGapMs,
                            practiceAutoAudition = practiceAutoAudition,
                            onChangePracticeAutoAudition = onChangePracticeAutoAudition,
                            onOpenPracticeSettings = onOpenPracticeSettings,
                            onMarkPracticeEndpoint = onMarkPracticeEndpoint,
                            onPracticeFocusEnd = onPracticeFocusEnd,
                            practiceAvailable = canPlayAudio &&
                                (isPracticeRange(line) || (trackDurationMs ?: 0L) >= 50L) &&
                                ((trackDurationMs ?: 0L) < 1L || (trackDurationMs ?: 0L) >= 50L),
                            onOpenPractice = {
                                if (index != selectedIndex) onSelectIndex(index)
                                onOpenPractice(line)
                            },
                            onClosePractice = onClosePractice,
                            onPracticeRangeChange = onPracticeRangeChange,
                            onBoundaryEdit = onBoundaryEdit,
                            onPracticePlayback = { loop -> onPracticePlayback(line, loop) },
                            onPracticeLinePlayback = { loop -> onPracticeLinePlayback(line, loop) },
                            onPracticeStop = onPracticeStop,
                            onPracticeSave = onPracticeSave,
                            // Ticket 02: the reader's current-line loop counts
                            // passes and gaps exactly like the practice plan.
                            practicePass = managedPassPreview?.pass ?: 1,
                            practiceTotalPasses = managedPassPreview?.totalPasses ?: practiceRepeatCount,
                            waitingGapMs = managedPassPreview?.gapWaitMs ?: 0L,
                        )
                    }
                    }
                    // A deliberate return to the first lyric row. Selection, audio
                    // and the pending editor stay put; the current line stays pinned.
                    if (canScrollBack && practiceLineId == 0L) {
                        FilledTonalButton(
                            onClick = { scope.launch { listState.animateScrollToItem(0) } },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp)
                                .testTag("back_to_top"),
                        ) {
                            Text("回到顶部")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricContextCard(
    onLookup: ((LexemeLookupTarget) -> Unit)?,
    focusedOccurrence: Long?,
    context: LyricLineContext,
    lineIndex: Int,
    lineCount: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    startTimeText: String,
    modifier: Modifier = Modifier,
    lineLexemes: List<LineLexeme> = emptyList(),
    studyMode: Boolean = false,
    showStudyMarkers: Boolean = false,
    markedLexemeIds: Set<Long> = emptySet(),
    translationUi: TranslationUiState = TranslationUiState(),
    onToggleTranslation: (Long) -> Unit = {},
    practiceExpanded: Boolean = false,
    practiceAvailable: Boolean = false,
    onOpenPractice: () -> Unit = {},
    onClosePractice: () -> Unit = {},
    /** Ticket 17: non-null only when the expanded card can fold back to a summary. */
    onCollapse: (() -> Unit)? = null,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .testTag("lyric_context_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (onCollapse != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onCollapse,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .testTag("lyric_context_collapse"),
                    ) { Text("收起当前句", style = MaterialTheme.typography.labelSmall) }
                }
            }
            LyricContextLine(
                label = "上一句",
                text = context.previous?.normalizedText ?: "（无上一句）",
                tagPrefix = "previous",
            )
            CurrentLineBlock(
                onLookup = onLookup,
                focusedOccurrence = focusedOccurrence,
                line = context.current,
                startTimeText = startTimeText,
                lexemes = lineLexemes,
                studyMode = studyMode,
                showStudyMarkers = showStudyMarkers,
                markedLexemeIds = markedLexemeIds,
                translationUi = translationUi,
                onToggleTranslation = onToggleTranslation,
                modifier = Modifier.testTag("current_lyric_line"),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SecondaryStudyButton(
                    onClick = onPrevious,
                    enabled = lineIndex > 0,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("line_previous")
                        .semantics { contentDescription = "上一句" },
                ) { Text("‹") }
                SecondaryStudyButton(
                    onClick = if (practiceExpanded) onClosePractice else onOpenPractice,
                    enabled = practiceAvailable,
                    modifier = Modifier
                        .weight(2f)
                        .testTag("current_line_practice")
                        .semantics {
                            contentDescription = if (practiceExpanded) {
                                "精听本句，已展开"
                            } else {
                                "精听本句"
                            }
                        },
                ) { Text("精听本句") }
                SecondaryStudyButton(
                    onClick = onNext,
                    enabled = lineIndex < lineCount - 1,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("line_next")
                        .semantics { contentDescription = "下一句" },
                ) { Text("›") }
            }
            LyricContextLine(
                label = "下一句",
                text = context.next?.normalizedText ?: "（无下一句）",
                tagPrefix = "next",
            )
        }
    }
}

/**
 * Ticket 17 · layout A at large text: the pinned current line as one summary row
 * with its own expand entry. It keeps the same tags as the full card, so the
 * line, its clock, the neighbour actions and 精听 remain reachable, while the
 * scrolling list below keeps a viewport a row can actually use.
 */
@Composable
private fun CompactLyricContextCard(
    context: LyricLineContext,
    lineIndex: Int,
    lineCount: Int,
    startTimeText: String,
    translationUi: TranslationUiState,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onExpand: () -> Unit,
) {
    val line = context.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .testTag("lyric_context_card"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "▶ 当前句",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("current_line_marker"),
                )
                Text(
                    text = startTimeText,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag("current_line_time"),
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onPrevious,
                    enabled = lineIndex > 0,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("line_previous")
                        .semantics { contentDescription = "上一句" },
                ) { Text("‹") }
                TextButton(
                    onClick = onNext,
                    enabled = lineIndex < lineCount - 1,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("line_next")
                        .semantics { contentDescription = "下一句" },
                ) { Text("›") }
                TextButton(
                    onClick = onExpand,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("lyric_context_expand")
                        .semantics { contentDescription = "展开当前句全文" },
                ) { Text("展开", style = MaterialTheme.typography.labelSmall) }
            }
            Text(
                text = line.normalizedText.ifBlank { "（空行）" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("current_lyric_text"),
            )
            val translation = line.translationText?.takeIf { it.isNotBlank() }
            if (translation != null && translationUi.shows(line.lyricLineId)) {
                Text(
                    text = translation,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("current_line_translation"),
                )
            }
        }
    }
}

@Composable
private fun LyricContextLine(
    label: String,
    text: String,
    tagPrefix: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_lyric_line"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag("${tagPrefix}_lyric_text"),
        )
    }
}

/** Ticket 10: a blank translation is treated as no translation at all. */
private fun hasTranslation(line: LyricLineEntity): Boolean =
    line.translationText?.isNotBlank() == true

/**
 * Ticket 10: the compact 译 target in hidden mode (S3.03/04). It is a sibling
 * of the original at the row end, so hiding never leaves an empty translation
 * line. Only translated rows expose it and it is a full 48 dp target.
 */
@Composable
private fun TranslationRevealAffordance(
    lineNumber: Int,
    visible: Boolean,
    onToggle: () -> Unit,
    tag: String,
) {
    if (!visible) return
    TextButton(
        onClick = onToggle,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier
            .size(48.dp)
            .testTag(tag)
            .semantics { contentDescription = "查看第 $lineNumber 句译文" },
    ) {
        Text("译", style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Ticket 10: the translation row itself. A visible translation is tappable and
 * hides only its own line; in visible mode the collapsed line becomes 查看译文.
 * In hidden mode a non-revealed row renders nothing here — the compact 译
 * affordance lives in the original row instead.
 */
@Composable
private fun TranslationBelowOriginal(
    translation: String?,
    lineId: Long,
    translationUi: TranslationUiState,
    onToggle: () -> Unit,
    tag: String,
    viewTag: String,
    tapTag: String,
    languageTag: String? = null,
) {
    if (translation == null) return
    if (translationUi.shows(lineId)) {
        // Ticket 05: the translation is selectable and still tappable to hide.
        // A tap consumes only its up event so the surrounding lyric row does not
        // also treat it as a line selection; a long press starts text selection.
        SelectableSurfaceText(
            text = translation,
            languageTag = languageTag,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            textModifier = Modifier
                .fillMaxWidth()
                .testTag(tag),
            onConsumingTap = onToggle,
            tapTag = tapTag,
            tapLabel = "隐藏译文，$translation",
        )
    } else if (translationUi.showGlobally) {
        TextButton(
            onClick = onToggle,
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(viewTag)
                .semantics { contentDescription = "查看译文" },
        ) {
            Text("查看译文", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Current line: larger type, bold weight and a text marker, never color alone.
 *
 * Lexeme occurrences are drawn as [SpanStyle] highlights *and* listed as text
 * below the line, so "which words are learning units" never depends on color.
 * The list is keyed by lexeme, not by occurrence: a word repeated in the line is
 * one learning unit with several highlights, counted once.
 */
@Composable
private fun CurrentLineBlock(
    onLookup: ((LexemeLookupTarget) -> Unit)?,
    focusedOccurrence: Long?,
    line: LyricLineEntity,
    startTimeText: String,
    modifier: Modifier = Modifier,
    lexemes: List<LineLexeme> = emptyList(),
    studyMode: Boolean = false,
    showStudyMarkers: Boolean = false,
    markedLexemeIds: Set<Long> = emptySet(),
    translationUi: TranslationUiState = TranslationUiState(),
    onToggleTranslation: (Long) -> Unit = {},
) {
    val text = line.normalizedText.ifBlank { "（空行）" }
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val studyStyle = SpanStyle(
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
    )
    val spans = remember(lexemes) {
        lexemes.map { LexemeHighlightSpan(utf16Start = it.utf16Start, utf16End = it.utf16End) }
    }
    val recognizedSpans = remember(lexemes) { recognizedSpansOf(lexemes) }
    val markerSpans = if (studyMode && showStudyMarkers) {
        markedSpans(lexemes, markedLexemeIds, text)
    } else {
        emptyList()
    }
    val markedSurfaces = markerSpans.map { text.substring(it.utf16Start, it.utf16End) }
    val focusColor = MaterialTheme.colorScheme.tertiaryContainer
    val highlighted = androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        if (!studyMode) {
            // Pre-Ticket-15 behavior when no study projection is wired.
            for (range in validHighlightRanges(text, spans)) {
                addStyle(highlightStyle, range.first, range.last + 1)
            }
        } else {
            for (span in markerSpans) {
                addStyle(studyStyle, span.utf16Start, span.utf16End)
            }
        }
        for (word in lexemes) {
            val start = word.utf16Start
            val end = word.utf16End
            if (start < 0 || end <= start || end > text.length) continue
            if (word.occurrenceId == focusedOccurrence) {
                addStyle(SpanStyle(background = focusColor, textDecoration =
                    androidx.compose.ui.text.style.TextDecoration.Underline), start, end)
            }
            if (onLookup != null) {
                addLink(androidx.compose.ui.text.LinkAnnotation.Clickable(
                    tag = word.occurrenceId.toString(),
                    linkInteractionListener = {
                        onLookup(LexemeLookupTarget(word.lexemeId, word.occurrenceId))
                    },
                ), start, end)
            }
        }
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "▶ 当前句",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("current_line_marker"),
            )
            if (onLookup != null) {
                Text(
                    text = "点词查义",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("current_line_lookup_hint"),
                )
            }
            Text(
                text = startTimeText,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("current_line_time"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val lineTextModifier = Modifier
                .testTag("current_lyric_text")
                .then(
                    if (studyMode) {
                        Modifier.semantics { studyMarkedTexts = markedSurfaces }
                    } else {
                        Modifier
                    },
                )
            if (line.normalizedText.isBlank()) {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).then(lineTextModifier),
                )
            } else {
                SelectableSurfaceText(
                    text = highlighted,
                    languageTag = line.language,
                    recognized = recognizedSpans,
                    modifier = Modifier.weight(1f),
                    textModifier = lineTextModifier,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            TranslationRevealAffordance(
                lineNumber = line.lineOrder,
                visible = hasTranslation(line) &&
                    !translationUi.showGlobally &&
                    !translationUi.shows(line.lyricLineId),
                onToggle = { onToggleTranslation(line.lyricLineId) },
                tag = "translation_reveal_current_${line.lineOrder}",
            )
        }
        TranslationBelowOriginal(
            translation = line.translationText?.takeIf { it.isNotBlank() },
            lineId = line.lyricLineId,
            translationUi = translationUi,
            onToggle = { onToggleTranslation(line.lyricLineId) },
            tag = "current_lyric_translation",
            viewTag = "translation_view_current_${line.lineOrder}",
            tapTag = "translation_tap_current_${line.lineOrder}",
            languageTag = line.language,
        )
        // Reading and meaning live on the lexeme detail page. The current line
        // only marks recognized words so a tap can open that page.
        if (!hasCompiledLexemePack(line.language)) {
            Text(
                text = "该行语言暂不支持词条提取（当前内置英语、日语核心包）",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_language_unsupported"),
            )
        }
    }
}

/**
 * Languages whose pack is compiled into this build (see `LanguagePackRegistry`).
 * A line in any other language is never tokenized with English rules, so the UI
 * says so per line.
 */
private val COMPILED_LEXEME_LANGUAGE_TAGS = setOf("en", "ja")

private fun hasCompiledLexemePack(languageTag: String?): Boolean =
    languageTag.isNullOrBlank() || languageTag in COMPILED_LEXEME_LANGUAGE_TAGS

@Composable
private fun LyricLineRow(
    context: LyricLineContext,
    trackDurationMs: Long?,
    lineIndex: Int,
    lineCount: Int,
    selected: Boolean,
    onClick: () -> Unit,
    translationUi: TranslationUiState = TranslationUiState(),
    onToggleTranslation: (Long) -> Unit = {},
    studyMode: Boolean = false,
    showStudyMarkers: Boolean = false,
    markedLexemeIds: Set<Long> = emptySet(),
    lexemes: List<LineLexeme> = emptyList(),
    /** Ticket 05: row-local occurrences for recognized selection headword/reading. */
    lexemeDataSource: LexemeDataSource? = null,
    previewEnabled: Boolean,
    previewing: Boolean,
    practicePlaying: Boolean,
    loopEnabled: Boolean,
    onPreview: () -> Unit,
    onToggleLoop: () -> Unit,
    practiceExpanded: Boolean,
    practiceStartMs: Long,
    practiceEndMs: Long,
    practiceFocusEnd: Boolean,
    practiceFullRange: Boolean,
    onTogglePracticeFullRange: () -> Unit,
    showPracticeMarkers: Boolean,
    practiceMarkError: String,
    practiceDraftSyncVersion: Long,
    practiceDraftSyncEndpoint: Boolean?,
    dragStepMs: Long,
    nudgeStepMs: Long,
    practiceLayout: PracticeLayout,
    practiceAudioUri: String?,
    waveformPlayheadMs: Long?,
    waveformLoader: PracticeWaveformLoader?,
    /** Ticket 22: the screen's one preparation seam, shared by every line. */
    waveformRepository: PracticeWaveformRepository?,
    onSelectPracticeLayout: (PracticeLayout) -> Unit,
    practiceSpeed: Float,
    practiceRepeatCount: Int,
    practiceGapMs: Long,
    onChangePracticeSpeed: (Float) -> Unit,
    onChangePracticeRepeatCount: (Int) -> Unit,
    onChangePracticeGapMs: (Long) -> Unit,
    practiceAutoAudition: Boolean,
    onChangePracticeAutoAudition: (Boolean) -> Unit,
    onOpenPracticeSettings: () -> Unit,
    onMarkPracticeEndpoint: (Boolean) -> Unit,
    onPracticeFocusEnd: (Boolean) -> Unit,
    practiceAvailable: Boolean,
    onOpenPractice: () -> Unit,
    onClosePractice: () -> Unit,
    onPracticeRangeChange: (Long, Long) -> Unit,
    onBoundaryEdit: (Boolean, Long, Long) -> Unit,
    onPracticePlayback: (Boolean) -> Unit,
    onPracticeLinePlayback: (Boolean) -> Unit,
    onPracticeStop: () -> Unit,
    onPracticeSave: (() -> Unit)? = null,
    practicePass: Int,
    practiceTotalPasses: Int,
    waitingGapMs: Long,
    wordTokens: List<PracticeWordToken> = emptyList(),
    wordHint: String = PRACTICE_WORD_HINT_START,
    wordPartialEvidence: Boolean = false,
    wordAnchor: Int = -1,
    wordSelected: PracticeWordSelection? = null,
    wordCandidates: List<PracticeWordCandidate> = emptyList(),
    onWordTap: (Int) -> Unit = {},
    onWordCandidateAudition: (PracticeWordCandidate) -> Unit = {},
    onWordCandidateChoose: (PracticeWordCandidate) -> Unit = {},
    onManualWordEdit: () -> Unit = {},
    onWordReset: () -> Unit = {},
) {
    val line = context.current
    val displayLineText = line.normalizedText.ifBlank { "（空行）" }
    val studyStyle = SpanStyle(
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
    )
    val studyLine = if (studyMode) {
        studyMarkedAnnotatedLine(
            text = displayLineText,
            lexemes = lexemes,
            markedLexemeIds = markedLexemeIds,
            showMarkers = showStudyMarkers,
            style = studyStyle,
        )
    } else {
        androidx.compose.ui.text.AnnotatedString(displayLineText) to emptyList()
    }
    val layers = remember(line) { LyricTimingLayers.from(line) }
    // The reading list always speaks the normalized clock the editor and
    // playback use, so a row time never disagrees with the selected range.
    val startTimeText = formatLyricTime(layers.normalized.startTimeMs)
    val invalidTiming = line.validityState == LyricLineValidityState.INVALID_TIMING.storageKey
    val actionsEnabled = previewEnabled || previewing
    // In lyrics mode the full-song projection is not collected, so each composed
    // row reads its own occurrences for selection; study mode already supplies them.
    val rowLexemeFlow = remember(line.lyricLineId, lexemeDataSource, lexemes) {
        if (lexemes.isNotEmpty() || lexemeDataSource == null) {
            flowOf(emptyList())
        } else {
            lexemeDataSource.observeLineLexemes(line.lyricLineId)
        }
    }
    val fetchedRowLexemes by rowLexemeFlow.collectAsState(initial = emptyList())
    val versionRowLexemes = remember(fetchedRowLexemes, line.versionUuid) {
        fetchedRowLexemes.filter { it.belongsToVersion(line.versionUuid) }
    }
    val recognizedSpans = remember(lexemes, versionRowLexemes) {
        recognizedSpansOf(lexemes.ifEmpty { versionRowLexemes })
    }

    if (!selected) {
        // Storyboard neighbor(): the original line and its muted start time,
        // nothing else. No card outline and no per-line playback buttons.
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .observeTap(onClick),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    val lineTextModifier = Modifier
                        .testTag("lyric_line_text_${line.lineOrder}")
                        .then(
                            if (studyMode) {
                                Modifier.semantics { studyMarkedTexts = studyLine.second }
                            } else {
                                Modifier
                            },
                        )
                    if (line.normalizedText.isBlank()) {
                        Text(
                            text = studyLine.first,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f).then(lineTextModifier),
                        )
                    } else {
                        SelectableSurfaceText(
                            text = studyLine.first,
                            languageTag = line.language,
                            recognized = recognizedSpans,
                            modifier = Modifier.weight(1f),
                            textModifier = lineTextModifier,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = startTimeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.testTag("lyric_line_time_${line.lineOrder}"),
                    )
                    TranslationRevealAffordance(
                        lineNumber = line.lineOrder,
                        visible = hasTranslation(line) &&
                            !translationUi.showGlobally &&
                            !translationUi.shows(line.lyricLineId),
                        onToggle = { onToggleTranslation(line.lyricLineId) },
                        tag = "translation_reveal_line_${line.lineOrder}",
                    )
                }
                // The selectable hit area is a semantics-only sibling, so
                // merging its semantics does not hide the lyric and time tags;
                // touch taps are observed by the row above without blocking
                // long-press text selection on the lyric itself.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .semantics {
                            this.selected = false
                            role = Role.Button
                            contentDescription = "第 ${line.lineOrder} 句，${line.normalizedText}"
                            semanticsOnClick {
                                onClick()
                                true
                            }
                        }
                        .testTag("lyric_line_${line.lineOrder}"),
                )
            }
            // Ticket 10: secondary display text under the original. It owns no
            // playback interval or selection target; a tap only hides this line.
            TranslationBelowOriginal(
                translation = line.translationText?.takeIf { it.isNotBlank() },
                lineId = line.lyricLineId,
                translationUi = translationUi,
                onToggle = {
                    onToggleTranslation(line.lyricLineId)
                },
                tag = "lyric_line_translation_${line.lineOrder}",
                viewTag = "translation_view_line_${line.lineOrder}",
                tapTag = "translation_tap_line_${line.lineOrder}",
                languageTag = line.language,
            )
            if (invalidTiming) {
                Text(
                    text = "时间轴无效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .padding(horizontal = 9.dp)
                        .testTag("line_invalid_timing_${line.lineOrder}"),
                )
            }
        }
        return
    }

    // One card owns the selected line whether or not practice is expanded.
    // The action row is composed once; expanding only adds the editor below it.
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            // While 精听 is open the editor owns taps; a disabled selectable
            // overlay still merged above siblings can steal chip clicks in tests.
            if (!practiceExpanded) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .semantics {
                            this.selected = true
                            role = Role.Button
                            contentDescription = "第 ${line.lineOrder} 句，${line.normalizedText}"
                            semanticsOnClick {
                                onClick()
                                true
                            }
                        }
                        .testTag("lyric_line_${line.lineOrder}"),
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!practiceExpanded) Modifier.observeTap(onClick) else Modifier)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "%02d / %02d".format(lineIndex + 1, lineCount),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = startTimeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag("lyric_line_time_${line.lineOrder}"),
                        )
                    }
                    if (practiceExpanded) {
                        TextButton(
                            onClick = onTogglePracticeFullRange,
                            enabled = trackDurationMs?.let { it >= 50L } == true,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 4.dp,
                                vertical = 0.dp,
                            ),
                            modifier = Modifier.heightIn(min = 48.dp)
                                .widthIn(min = 48.dp)
                                .testTag("practice_full_range"),
                        ) {
                            PracticeGlyph(
                                "zoom",
                                MaterialTheme.colorScheme.onSurfaceVariant,
                                Modifier.size(13.dp),
                            )
                            Text(
                                if (practiceFullRange) "回到本句" else "全曲范围",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val lineTextModifier = Modifier
                        .testTag("lyric_line_text_${line.lineOrder}")
                        .then(
                            if (studyMode) {
                                Modifier.semantics { studyMarkedTexts = studyLine.second }
                            } else {
                                Modifier
                            },
                        )
                    if (line.normalizedText.isBlank()) {
                        Text(
                            text = studyLine.first,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .then(lineTextModifier),
                        )
                    } else {
                        SelectableSurfaceText(
                            text = studyLine.first,
                            languageTag = line.language,
                            recognized = recognizedSpans,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp),
                            textModifier = lineTextModifier,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    TranslationRevealAffordance(
                        lineNumber = line.lineOrder,
                        visible = hasTranslation(line) &&
                            !translationUi.showGlobally &&
                            !translationUi.shows(line.lyricLineId),
                        onToggle = { onToggleTranslation(line.lyricLineId) },
                        tag = "translation_reveal_line_${line.lineOrder}",
                    )
                }
                TranslationBelowOriginal(
                    translation = line.translationText?.takeIf { it.isNotBlank() },
                    lineId = line.lyricLineId,
                    translationUi = translationUi,
                    onToggle = { onToggleTranslation(line.lyricLineId) },
                    tag = "lyric_line_translation_${line.lineOrder}",
                    viewTag = "translation_view_line_${line.lineOrder}",
                    tapTag = "translation_tap_line_${line.lineOrder}",
                    languageTag = line.language,
                )
                if (invalidTiming) Text(
                    text = "时间轴无效",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("line_invalid_timing_${line.lineOrder}"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PracticeLineAction(
                        label = "原句",
                        glyph = "play",
                        onClick = if (practiceExpanded) {
                            { onPracticeLinePlayback(false) }
                        } else {
                            onPreview
                        },
                        enabled = actionsEnabled,
                        modifier = Modifier.testTag("original_line_${line.lineOrder}"),
                    )
                    PracticeLineAction(
                        label = if (loopEnabled) "单句循环：开" else "单句循环",
                        glyph = "loop",
                        onClick = if (practiceExpanded) {
                            { onPracticeLinePlayback(true) }
                        } else {
                            onToggleLoop
                        },
                        enabled = actionsEnabled,
                        modifier = Modifier.testTag("single_line_loop_${line.lineOrder}"),
                    )
                    PracticeLineAction(
                        label = "精听",
                        glyph = "headphones",
                        selected = true,
                        expanded = practiceExpanded,
                        onClick = if (practiceExpanded) onClosePractice else onOpenPractice,
                        modifier = Modifier
                            .testTag("practice_expand_${line.lineOrder}")
                            .semantics {
                                contentDescription = if (practiceExpanded) "精听，已展开" else "精听，已收起"
                                expanded = practiceExpanded
                            },
                    )
                }
                // Ticket 25: a full-line plan runs with 精听 closed too, so the
                // pass count and the speaking wait stay next to the same action
                // row that keeps the stop affordance; no second row is added.
                if (!practiceExpanded && loopEnabled) {
                    val passText = if (practiceTotalPasses == 0) {
                        "$practicePass / ∞ 次"
                    } else {
                        "$practicePass / $practiceTotalPasses 次"
                    }
                    val waitText = if (waitingGapMs > 0L) {
                        " · 跟读留白 ${formatPracticeDuration(waitingGapMs)}"
                    } else {
                        ""
                    }
                    Text(
                        text = "${formatPracticeSpeed(practiceSpeed)}× · $passText$waitText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag(
                            "single_line_loop_progress_${line.lineOrder}",
                        ),
                    )
                }
                if (!previewEnabled && invalidTiming) {
                    Text(
                        text = "时间轴无效，无法播放该句切片：请先修正该行的 LRC 时间戳。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("line_play_unavailable_${line.lineOrder}"),
                    )
                }
                lyricRangeUnavailableReason(line, trackDurationMs)?.let { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("line_play_unavailable_${line.lineOrder}"),
                    )
                }
                if (practiceExpanded) {
                    if (showPracticeMarkers) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            InputChip(
                                selected = false,
                                onClick = { onMarkPracticeEndpoint(false) },
                                label = { Text("标记起点 A", style = MaterialTheme.typography.labelSmall) },
                                shape = CircleShape,
                                colors = InputChipDefaults.inputChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                                modifier = Modifier.testTag("practice_mark_a"),
                            )
                            InputChip(
                                selected = false,
                                onClick = { onMarkPracticeEndpoint(true) },
                                label = { Text("标记终点 B", style = MaterialTheme.typography.labelSmall) },
                                shape = CircleShape,
                                colors = InputChipDefaults.inputChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ),
                                modifier = Modifier.testTag("practice_mark_b"),
                            )
                        }
                    }
                    if (practiceMarkError.isNotEmpty()) Text(
                        practiceMarkError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("practice_mark_error"),
                    )
                    androidx.compose.material3.HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    if (isPracticeRange(line) || (trackDurationMs ?: 0L) >= 50L) {
                        PracticeCompactEditor(
                            line = line,
                            startMs = practiceStartMs,
                            endMs = practiceEndMs,
                            focusEnd = practiceFocusEnd,
                            fullRange = practiceFullRange,
                            draftSyncVersion = practiceDraftSyncVersion,
                            draftSyncEndpoint = practiceDraftSyncEndpoint,
                            dragStepMs = dragStepMs,
                            nudgeStepMs = nudgeStepMs,
                            layout = practiceLayout,
                            audioUri = practiceAudioUri,
                            playheadMs = waveformPlayheadMs,
                            waveformLoader = waveformLoader,
                            waveformRepository = waveformRepository,
                            onSelectLayout = onSelectPracticeLayout,
                            speed = practiceSpeed,
                            repeatCount = practiceRepeatCount,
                            gapMs = practiceGapMs,
                            onChangeSpeed = onChangePracticeSpeed,
                            onChangeRepeatCount = onChangePracticeRepeatCount,
                            onChangeGapMs = onChangePracticeGapMs,
                            autoAudition = practiceAutoAudition,
                            onChangeAutoAudition = onChangePracticeAutoAudition,
                            pass = practicePass,
                            totalPasses = practiceTotalPasses,
                            waitingGapMs = waitingGapMs,
                            onOpenSettings = onOpenPracticeSettings,
                            enabled = practiceAvailable,
                            onFocusEndChange = onPracticeFocusEnd,
                            onRangeChange = onPracticeRangeChange,
                            onBoundaryEdit = onBoundaryEdit,
                            wordTokens = wordTokens,
                            wordHint = wordHint,
                            wordPartialEvidence = wordPartialEvidence,
                            wordAnchor = wordAnchor,
                            wordSelected = wordSelected,
                            wordCandidates = wordCandidates,
                            onWordTap = onWordTap,
                            onWordCandidateAudition = onWordCandidateAudition,
                            onWordCandidateChoose = onWordCandidateChoose,
                            onManualEdit = onManualWordEdit,
                            onPlay = { onPracticePlayback(false) },
                            onLoop = { onPracticePlayback(true) },
                            playing = practicePlaying,
                            onStop = onPracticeStop,
                            onSave = onPracticeSave,
                            timingUnavailable = !isPracticeRange(line),
                            onReset = { resetStart, resetEnd ->
                                onPracticeStop()
                                onPracticeRangeChange(resetStart, resetEnd)
                                onPracticeFocusEnd(false)
                                onWordReset()
                                if (practiceFullRange) onTogglePracticeFullRange()
                            },
                            trackDurationMs = trackDurationMs,
                        )
                    } else {
                        Text(
                            text = "该句没有至少 50 毫秒的可用播放范围，仍可阅读歌词。",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("practice_unavailable_${line.lineOrder}"),
                        )
                    }
            }
            }
        }
    }
}

@Composable
internal fun PracticeLineAction(
    label: String,
    glyph: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    expanded: Boolean = true,
) {
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val foreground = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .background(background, RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (selected) 12.dp else 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        PracticeGlyph(glyph, foreground)
        Text(label, style = MaterialTheme.typography.labelMedium, color = foreground)
        if (selected) PracticeGlyph(if (expanded) "chevron" else "chevron_down", foreground)
    }
}

@Composable
private fun PracticeGlyph(
    name: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier.size(18.dp)) {
        val stroke = 1.7.dp.toPx()
        val w = size.width
        val h = size.height
        when (name) {
            "play" -> {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * .30f, h * .18f); lineTo(w * .30f, h * .82f); lineTo(w * .82f, h * .50f); close()
                }
                drawPath(path, tint)
            }
            "loop" -> {
                drawArc(tint, 200f, 140f, false, Offset(w * .10f, h * .10f), androidx.compose.ui.geometry.Size(w * .80f, h * .80f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawArc(tint, 20f, 140f, false, Offset(w * .10f, h * .10f), androidx.compose.ui.geometry.Size(w * .80f, h * .80f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawLine(tint, Offset(w * .10f, h * .35f), Offset(w * .10f, h * .15f), stroke)
                drawLine(tint, Offset(w * .10f, h * .15f), Offset(w * .30f, h * .15f), stroke)
                drawLine(tint, Offset(w * .90f, h * .65f), Offset(w * .90f, h * .85f), stroke)
                drawLine(tint, Offset(w * .90f, h * .85f), Offset(w * .70f, h * .85f), stroke)
            }
            "headphones" -> {
                drawArc(tint, 180f, 180f, false, Offset(w * .16f, h * .12f), androidx.compose.ui.geometry.Size(w * .68f, h * .74f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawRoundRect(tint, Offset(w * .12f, h * .48f), androidx.compose.ui.geometry.Size(w * .20f, h * .34f), androidx.compose.ui.geometry.CornerRadius(stroke))
                drawRoundRect(tint, Offset(w * .68f, h * .48f), androidx.compose.ui.geometry.Size(w * .20f, h * .34f), androidx.compose.ui.geometry.CornerRadius(stroke))
            }
            "reset" -> {
                drawArc(tint, 40f, 290f, false, Offset(w * .14f, h * .14f), androidx.compose.ui.geometry.Size(w * .72f, h * .72f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawLine(tint, Offset(w * .18f, h * .14f), Offset(w * .18f, h * .38f), stroke)
                drawLine(tint, Offset(w * .18f, h * .14f), Offset(w * .42f, h * .14f), stroke)
            }
            "clock" -> {
                drawCircle(tint, radius = w * .39f, center = Offset(w / 2f, h / 2f), style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                drawLine(tint, Offset(w / 2f, h * .26f), Offset(w / 2f, h * .51f), stroke)
                drawLine(tint, Offset(w / 2f, h * .51f), Offset(w * .68f, h * .62f), stroke)
            }
            "zoom" -> {
                drawLine(tint, Offset(w * .38f, h * .13f), Offset(w * .13f, h * .13f), stroke)
                drawLine(tint, Offset(w * .13f, h * .13f), Offset(w * .13f, h * .38f), stroke)
                drawLine(tint, Offset(w * .62f, h * .13f), Offset(w * .87f, h * .13f), stroke)
                drawLine(tint, Offset(w * .87f, h * .13f), Offset(w * .87f, h * .38f), stroke)
                drawLine(tint, Offset(w * .13f, h * .62f), Offset(w * .13f, h * .87f), stroke)
                drawLine(tint, Offset(w * .13f, h * .87f), Offset(w * .38f, h * .87f), stroke)
                drawLine(tint, Offset(w * .62f, h * .87f), Offset(w * .87f, h * .87f), stroke)
                drawLine(tint, Offset(w * .87f, h * .62f), Offset(w * .87f, h * .87f), stroke)
            }
            "chevron" -> {
                drawLine(tint, Offset(w * .22f, h * .64f), Offset(w / 2f, h * .36f), stroke)
                drawLine(tint, Offset(w / 2f, h * .36f), Offset(w * .78f, h * .64f), stroke)
            }
            "chevron_down" -> {
                drawLine(tint, Offset(w * .22f, h * .36f), Offset(w / 2f, h * .64f), stroke)
                drawLine(tint, Offset(w / 2f, h * .64f), Offset(w * .78f, h * .36f), stroke)
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
internal fun PracticeCompactEditor(
    line: LyricLineEntity,
    startMs: Long,
    endMs: Long,
    focusEnd: Boolean,
    fullRange: Boolean,
    draftSyncVersion: Long,
    draftSyncEndpoint: Boolean?,
    dragStepMs: Long,
    nudgeStepMs: Long,
    speed: Float,
    repeatCount: Int,
    gapMs: Long,
    onChangeSpeed: (Float) -> Unit,
    onChangeRepeatCount: (Int) -> Unit,
    onChangeGapMs: (Long) -> Unit,
    /** Ticket 33: the same global preference the settings sheet edits. */
    autoAudition: Boolean = true,
    onChangeAutoAudition: (Boolean) -> Unit = {},
    pass: Int,
    totalPasses: Int,
    waitingGapMs: Long,
    onOpenSettings: () -> Unit,
    enabled: Boolean,
    onFocusEndChange: (Boolean) -> Unit,
    onRangeChange: (Long, Long) -> Unit,
    /** Fired once per completed edit; focus-only and invalid input never call it. */
    onBoundaryEdit: (Boolean, Long, Long) -> Unit,
    onPlay: () -> Unit,
    onLoop: () -> Unit,
    playing: Boolean,
    onStop: () -> Unit,
    onReset: (Long, Long) -> Unit,
    /** Ticket 09: null hides 保存 where no clip store is available. */
    onSave: (() -> Unit)? = null,
    trackDurationMs: Long?,
    timingUnavailable: Boolean,
    /**
     * Optional prefix for test tags when the editor is shared by several cards
     * on one screen (a reviewed answer can hold several songs). Song detail
     * keeps the original, unprefixed tags.
     */
    tagPrefix: String = "",
    /** Ticket 11: the globally preferred editor and its local recording. */
    layout: PracticeLayout = PracticeLayout.COMPACT,
    audioUri: String? = null,
    playheadMs: Long? = null,
    waveformLoader: PracticeWaveformLoader? = null,
    /**
     * Ticket 22: the process-scoped preparation seam shared by song detail, a
     * lexeme context and a revealed review answer. Null keeps previews and
     * single-editor tests on a screen-scoped instance built from
     * [waveformLoader] (or the real decoder), so no test needs a Hilt graph.
     */
    waveformRepository: PracticeWaveformRepository? = null,
    onSelectLayout: ((PracticeLayout) -> Unit)? = null,
    layoutTagPrefix: String = "practice_layout",
    /** Ticket 12: chips cut from the original lyric line at UTF-16 positions. */
    wordTokens: List<PracticeWordToken> = emptyList(),
    wordHint: String = PRACTICE_WORD_HINT_START,
    wordPartialEvidence: Boolean = false,
    wordAnchor: Int = -1,
    wordSelected: PracticeWordSelection? = null,
    wordCandidates: List<PracticeWordCandidate> = emptyList(),
    onWordTap: (Int) -> Unit = {},
    onWordCandidateAudition: (PracticeWordCandidate) -> Unit = {},
    /** Ticket 31: explicitly adopt one timing; never writes a clip here. */
    onWordCandidateChoose: (PracticeWordCandidate) -> Unit = {},
    /** A drag, nudge or typed time ends an unfinished two-tap gesture. */
    onManualEdit: () -> Unit = {},
) {
    fun editorTag(name: String): String = if (tagPrefix.isEmpty()) name else "${tagPrefix}_$name"
    val applicationContext = LocalContext.current.applicationContext
    // Ticket 22: one preparation seam for this recording. An injected
    // repository is the app-wide one, so a lyric line, a lexeme occurrence and
    // a revealed review answer all reuse the same prepared envelope; without
    // one the editor keeps a screen-scoped instance over the same loader.
    val repository = waveformRepository ?: remember(waveformLoader, applicationContext) {
        PracticeWaveformRepository(
            loader = waveformLoader ?: AndroidPracticeWaveformLoader(applicationContext),
        )
    }
    val recordingChanges by repository.changes.collectAsState()
    // Ticket 22 / P20: a card that moves to a different recording — a relink in
    // the library, or a replacement behind the same locator — supersedes the
    // decode of the previous one. The old codec is released and its late answer
    // is dropped instead of lingering for a recording nothing will show.
    var previousAudioUri by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(audioUri) {
        val previous = previousAudioUri
        previousAudioUri = audioUri
        if (previous != null && previous != audioUri) repository.invalidate(previous)
    }
    // A source change, a layout switch or a relinked recording restarts the
    // wait. The repository answers an already prepared recording without a
    // second decode and refuses peaks when the recording cannot be opened any
    // more, so the state is keyed by all three and a late result from a
    // superseded identity can never draw over the current one. The layout
    // preference itself is untouched.
    var waveformState by remember(audioUri, layout, recordingChanges) {
        mutableStateOf<PracticeWaveformState>(PracticeWaveformState.Idle)
    }
    LaunchedEffect(audioUri, layout, recordingChanges) {
        if (layout != PracticeLayout.WAVEFORM) {
            waveformState = PracticeWaveformState.Idle
            return@LaunchedEffect
        }
        val source = audioUri
        if (source == null) {
            waveformState = PracticeWaveformState.Fallback(
                waveformFallbackMessage(WaveformFailure.NO_SOURCE),
            )
            return@LaunchedEffect
        }
        waveformState = PracticeWaveformState.Loading()
        // Ticket 21: a slow decode stays a decode. After 2.5 s the wording says
        // it is still coming; the draft, focus, geometry and playback are not
        // part of this state, so none of them is touched here.
        val result = repository.prepare(
            uri = source,
            onContinuedLoading = {
                waveformState = PracticeWaveformState.Loading(continued = true)
            },
        )
        if (isActive) {
            waveformState = when (result) {
                is PracticeWaveformLoadResult.Ready -> PracticeWaveformState.Ready(
                    envelope = result.envelope,
                )
                is PracticeWaveformLoadResult.Failed -> PracticeWaveformState.Fallback(
                    waveformFallbackMessage(result.failure),
                )
            }
        }
    }
    val nudgeStepText = formatPracticeStep(nudgeStepMs)
    val nudgeStepSeconds = when {
        nudgeStepMs % 1_000L == 0L -> "${nudgeStepMs / 1_000L} 秒"
        nudgeStepMs % 100L == 0L -> "0.${nudgeStepMs / 100L} 秒"
        else -> "0.0${nudgeStepMs / 10L} 秒"
    }

    val timing = LyricTimingLayers.from(line).normalized
    val max = trackDurationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
    val rangeAvailable = max >= 50L
    val safeStart = if (rangeAvailable) startMs.coerceIn(0L, max - 50L) else 0L
    val safeEnd = if (rangeAvailable) endMs.coerceIn(safeStart + 50L, max) else max
    val resetTarget = practiceResetTarget(line, trackDurationMs)
    val windowStart = if (fullRange && max != Long.MAX_VALUE) 0f else
        saturatedAddMs(minOf(timing.startTimeMs, safeStart), -1_100L).coerceAtLeast(0L).toFloat()
    val windowEnd = if (fullRange && max != Long.MAX_VALUE) max.toFloat() else
        saturatedAddMs(maxOf(timing.endTimeMs, safeEnd), 1_100L).coerceAtMost(max).toFloat()
    var dragWindow by remember(line.lyricLineId) { mutableStateOf<Pair<Float, Float>?>(null) }
    val currentWindow = rememberUpdatedState(windowStart to windowEnd)
    val currentBounds = rememberUpdatedState(safeStart to safeEnd)
    val currentFocusEnd = rememberUpdatedState(focusEnd)
    val activeWindow = dragWindow ?: currentWindow.value
    var startText by rememberSaveable(line.lyricLineId) { mutableStateOf(formatEditorTime(safeStart)) }
    var endText by rememberSaveable(line.lyricLineId) { mutableStateOf(formatEditorTime(safeEnd)) }
    var startDirty by rememberSaveable(line.lyricLineId) { mutableStateOf(false) }
    var endDirty by rememberSaveable(line.lyricLineId) { mutableStateOf(false) }
    var inputError by rememberSaveable(line.lyricLineId) { mutableStateOf("") }
    var inputErrorEndpoint by rememberSaveable(line.lyricLineId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(draftSyncVersion) {
        if (draftSyncEndpoint == null || !draftSyncEndpoint) {
            startDirty = false
        }
        if (draftSyncEndpoint == null || draftSyncEndpoint) {
            endDirty = false
        }
        if (draftSyncEndpoint == null || inputErrorEndpoint == draftSyncEndpoint) {
            inputError = ""
            inputErrorEndpoint = null
        }
    }
    val displayedStartText = if (startDirty) startText else formatEditorTime(safeStart)
    val displayedEndText = if (endDirty) endText else formatEditorTime(safeEnd)
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    val thumbHitRadius = with(LocalDensity.current) { 24.dp.toPx() }
    fun nudge(direction: Long) {
        if (!rangeAvailable) return
        onManualEdit()
        if (focusEnd) {
            val nudged = saturatedAddMs(safeEnd, direction * nudgeStepMs).coerceIn(safeStart + 50L, max)
            endDirty = false
            onRangeChange(safeStart, nudged)
            if (nudged != safeEnd) onBoundaryEdit(true, safeStart, nudged)
        } else {
            val nudged = saturatedAddMs(safeStart, direction * nudgeStepMs).coerceIn(0L, safeEnd - 50L)
            startDirty = false
            onRangeChange(nudged, safeEnd)
            if (nudged != safeStart) onBoundaryEdit(false, nudged, safeEnd)
        }
        focusManager.clearFocus()
        if (inputErrorEndpoint == focusEnd) {
            inputError = ""
            inputErrorEndpoint = null
        }
    }
    fun commit(whichEnd: Boolean, value: String) {
        if (!rangeAvailable) {
            onManualEdit()
            inputError = "音频时间短于 0.050 秒，无法创建片段。"
            inputErrorEndpoint = whichEnd
            return
        }
        onManualEdit()
        val parsed = parsePracticeTime(value)
        val lower = if (whichEnd) safeStart + 50L else 0L
        val upper = if (whichEnd) max else safeEnd - 50L
        if (parsed == null) {
            inputError = "请输入秒数（如 62.345）或分:秒（如 1:02.345），最多三位小数。"
            inputErrorEndpoint = whichEnd
        } else if (parsed !in lower..upper) {
            inputError = if (parsed > max) "时间不能超过音频时长 ${formatEditorTime(max)}。"
            else "起点和终点之间至少保留 0.050 秒。"
            inputErrorEndpoint = whichEnd
        } else {
            if (inputErrorEndpoint == whichEnd) {
                inputError = ""
                inputErrorEndpoint = null
            }
            if (whichEnd) onRangeChange(safeStart, parsed) else onRangeChange(parsed, safeEnd)
            val previous = if (whichEnd) safeEnd else safeStart
            if (parsed != previous) {
                if (whichEnd) onBoundaryEdit(true, safeStart, parsed)
                else onBoundaryEdit(false, parsed, safeEnd)
            }
            if (whichEnd) {
                endDirty = false
            } else {
                startDirty = false
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag(editorTag("practice_editor_${line.lineOrder}")),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
            if (onSelectLayout != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "练习布局",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag(editorTag("practice_layout_heading")),
                    )
                    PracticeLayoutSelector(
                        current = layout,
                        onSelect = onSelectLayout,
                        tagPrefix = layoutTagPrefix,
                    )
                }
            }
            if (layout == PracticeLayout.WORDS) {
                // Ticket 12: the chips are exact substrings of the original
                // line. Translation text and head forms never appear here, and
                // duplicates are separate chips addressed by position.
                Text(
                    text = wordHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.testTag(editorTag("practice_words_hint")),
                )
                if (wordPartialEvidence || wordTokens.none { it.timed } ||
                    (wordSelected != null && !wordSelected.timed)
                ) {
                    Text(
                        text = "部分原词没有可靠时间，保留当前 A/B 范围；可直接用下方滑杆微调。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag(editorTag("practice_words_manual_notice")),
                    )
                }
                if (wordTokens.isEmpty()) {
                    Text(
                        text = "这一句没有可选原词；仍可手动设定 A/B。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag(editorTag("practice_words_empty")),
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().testTag(editorTag("practice_words")),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        wordTokens.forEachIndexed { index, token ->
                            val active = index == wordAnchor || (
                                wordAnchor < 0 && wordSelected?.utf16Start == token.utf16Start &&
                                    wordSelected.utf16End == token.utf16End
                                )
                            FilterChip(
                                selected = active,
                                onClick = { onWordTap(index) },
                                label = {
                                    Column {
                                        Text(token.text, style = MaterialTheme.typography.bodySmall)
                                        if (token.timed) {
                                            val timingLabel = buildString {
                                                append(formatPracticeDuration(token.endMs!! - token.startMs!!))
                                                if (token.estimated) append(" · 估计")
                                                // Ticket 29: make provenance visible on every
                                                // card, including revealed answers.
                                                if (token.source.isNotBlank()) append(" · ${token.source}")
                                            }
                                            Text(
                                                timingLabel,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.onSurfaceVariant,
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .testTag("${editorTag("practice_word")}_$index")
                                    .semantics {
                                        contentDescription = "选择 ${token.text}" +
                                            if (token.timed) "，${formatPracticeDuration(token.endMs!! - token.startMs!!)}" else "，时间未标注"
                                    },
                            )
                        }
                    }
                }
                if (wordCandidates.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "候选时间",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                        )
                        wordCandidates.forEachIndexed { index, candidate ->
                            val chosen = wordSelected?.candidateId == candidate.id
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("${editorTag("practice_word_candidate_row")}_$index"),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                // Ticket 31: both bounds, provenance and the
                                // estimate flag are visible for every timing.
                                Text(
                                    text = buildString {
                                        append(formatEditorTime(candidate.startMs))
                                        append(" – ")
                                        append(formatEditorTime(candidate.endMs))
                                        if (candidate.source.isNotBlank()) {
                                            append(" · ${candidate.source}")
                                        }
                                        if (candidate.estimated) append(" · 估计")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.testTag(
                                        "${editorTag("practice_word_candidate_detail")}_$index",
                                    ),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = { onWordCandidateAudition(candidate) },
                                        modifier = Modifier.testTag(
                                            "${editorTag("practice_word_candidate")}_$index",
                                        ),
                                    ) {
                                        Text("试听")
                                    }
                                    TextButton(
                                        onClick = { onWordCandidateChoose(candidate) },
                                        modifier = Modifier
                                            .testTag(
                                                "${editorTag("practice_word_candidate_choose")}_$index",
                                            )
                                            .semantics {
                                                contentDescription = "采用候选时间 ${index + 1}"
                                            },
                                    ) {
                                        Text(if (chosen) "已选" else "选择")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // The decode is asynchronous. Keep this slot at a fixed height so
            // a late result cannot resize the slider during a drag or nudge.
            if (layout == PracticeLayout.WAVEFORM) {
                Box(Modifier.fillMaxWidth().height(22.dp)) {
                    when (val waveform = waveformState) {
                        is PracticeWaveformState.Loading -> Text(
                            text = if (waveform.continued) {
                                "波形仍在生成，可继续拖动、输入和试听…"
                            } else {
                                "正在从所选录音生成波形…"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .testTag(editorTag("practice_waveform_loading"))
                                .semantics {
                                    if (waveform.continued) {
                                        stateDescription = "波形仍在生成"
                                    }
                                },
                        )
                        is PracticeWaveformState.Fallback -> Text(
                            waveform.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .testTag(editorTag("practice_waveform_fallback"))
                                .semantics { contentDescription = waveform.message },
                        )
                        is PracticeWaveformState.Ready -> Text(
                            "已显示所选录音的振幅波形。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag(editorTag("practice_waveform_status")),
                        )
                        PracticeWaveformState.Idle -> Unit
                    }
                }
            }
            if (timingUnavailable) Text(
                "原句时间不可用；请手动设置 A/B 边界。",
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                modifier = Modifier.testTag(editorTag("practice_manual_timing_notice")),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                PracticeEndpoint(
                    caption = "A  起点", value = displayedStartText, focused = !focusEnd,
                    error = inputError.isNotEmpty() && inputErrorEndpoint == false,
                    tag = editorTag("practice_start_time"),
                    inputTag = editorTag("practice_start_time_input"),
                    onFocus = { onFocusEndChange(false) },
                    modifier = Modifier.weight(1f),
                    timeMs = safeStart, lowerMs = 0L, upperMs = (safeEnd - 50L).coerceAtLeast(0L),
                    onSetProgress = {
                        onFocusEndChange(false)
                        onManualEdit()
                        if (rangeAvailable) {
                            val nextStart = it.coerceIn(0L, safeEnd - 50L)
                            startDirty = false
                            if (inputErrorEndpoint == false) {
                                inputError = ""
                                inputErrorEndpoint = null
                            }
                            onRangeChange(nextStart, safeEnd)
                        }
                    },
                    onText = {
                        startText = it
                        startDirty = true
                        if (inputErrorEndpoint == false) {
                            inputError = ""
                            inputErrorEndpoint = null
                        }
                    },
                    onFocused = { if (it) onFocusEndChange(false) },
                    onCommit = { if (startDirty) commit(false, startText) },
                )
                Spacer(Modifier.width(8.dp))
                PracticeEndpoint(
                    caption = "B  终点", value = displayedEndText, focused = focusEnd,
                    error = inputError.isNotEmpty() && inputErrorEndpoint == true,
                    tag = editorTag("practice_end_time"),
                    inputTag = editorTag("practice_end_time_input"),
                    onFocus = { onFocusEndChange(true) },
                    modifier = Modifier.weight(1f),
                    timeMs = safeEnd, lowerMs = (safeStart + 50L).coerceAtMost(max), upperMs = max,
                    onSetProgress = {
                        onFocusEndChange(true)
                        onManualEdit()
                        if (rangeAvailable) {
                            val nextEnd = it.coerceIn(safeStart + 50L, max)
                            endDirty = false
                            if (inputErrorEndpoint == true) {
                                inputError = ""
                                inputErrorEndpoint = null
                            }
                            onRangeChange(safeStart, nextEnd)
                        }
                    },
                    onText = {
                        endText = it
                        endDirty = true
                        if (inputErrorEndpoint == true) {
                            inputError = ""
                            inputErrorEndpoint = null
                        }
                    },
                    onFocused = { if (it) onFocusEndChange(true) },
                    onCommit = { if (endDirty) commit(true, endText) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                OutlinedButton(
                    onClick = { nudge(-1L) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag(editorTag("practice_minus")).semantics {
                        contentDescription = "${if (focusEnd) "终点" else "起点"}减 $nudgeStepSeconds"
                    },
                ) { Text("−$nudgeStepText", style = MaterialTheme.typography.labelSmall) }
                Canvas(
                    modifier = Modifier
                        .weight(1f)
                        // Ticket 01: only the waveform layout grows into the
                        // agreed 64–72 dp range; the compact slider and the
                        // word-selection layout keep their 48 dp canvas.
                        .height(
                            if (layout == PracticeLayout.WAVEFORM) {
                                waveformCanvasHeightDp().dp
                            } else {
                                48.dp
                            },
                        )
                        .pointerInput(line.lyricLineId, max, dragStepMs) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val window = currentWindow.value
                                val bounds = currentBounds.value
                                val timelineSpan = (window.second - window.first).coerceAtLeast(1f)
                                // The drag hit-test reads the same mapping the
                                // handles and peaks are drawn with.
                                val widthPx = size.width.toFloat()
                                val aX = waveformTimeToX(
                                    bounds.first.toDouble(), window.first.toDouble(),
                                    window.second.toDouble(), widthPx,
                                )
                                val bX = waveformTimeToX(
                                    bounds.second.toDouble(), window.first.toDouble(),
                                    window.second.toDouble(), widthPx,
                                )
                                val overlap = kotlin.math.abs(aX - bX) < thumbHitRadius
                                val verticalOffset = down.position.y - size.height / 2f
                                val moveEnd = if (overlap) {
                                    when {
                                        verticalOffset < -with(density) { 3.dp.toPx() } -> false
                                        verticalOffset > with(density) { 3.dp.toPx() } -> true
                                        else -> currentFocusEnd.value
                                    }
                                } else {
                                    kotlin.math.abs(down.position.x - bX) < kotlin.math.abs(down.position.x - aX)
                                }
                                onFocusEndChange(moveEnd)
                                dragWindow = window
                                val originMs = if (moveEnd) bounds.second else bounds.first
                                val otherBoundMs = if (moveEnd) bounds.first else bounds.second
                                var lastStartMs = bounds.first
                                var lastEndMs = bounds.second
                                var dragChanged = false
                                var dragCompleted = false
                                fun moveTo(deltaX: Float) {
                                    if (!rangeAvailable) return
                                    val deltaMs = deltaX * timelineSpan / size.width
                                    val step = dragStepMs.toFloat()
                                    val steps = kotlin.math.round(deltaMs / step).toLong()
                                    val stepDelta = when {
                                        steps > Long.MAX_VALUE / dragStepMs -> Long.MAX_VALUE
                                        steps < Long.MIN_VALUE / dragStepMs -> Long.MIN_VALUE
                                        else -> steps * dragStepMs
                                    }
                                    val snapped = saturatedAddMs(originMs, stepDelta)
                                    if (moveEnd) {
                                        val nextEnd = snapped.coerceIn(otherBoundMs + 50L, max)
                                        endDirty = false
                                        if (inputErrorEndpoint == true) {
                                            inputError = ""
                                            inputErrorEndpoint = null
                                        }
                                        if (nextEnd != lastEndMs) {
                                            if (!dragChanged) onManualEdit()
                                            dragChanged = true
                                        }
                                        lastEndMs = nextEnd
                                        onRangeChange(otherBoundMs, nextEnd)
                                    } else {
                                        val nextStart = snapped.coerceIn(0L, otherBoundMs - 50L)
                                        startDirty = false
                                        if (inputErrorEndpoint == false) {
                                            inputError = ""
                                            inputErrorEndpoint = null
                                        }
                                        if (nextStart != lastStartMs) {
                                            if (!dragChanged) onManualEdit()
                                            dragChanged = true
                                        }
                                        lastStartMs = nextStart
                                        onRangeChange(nextStart, otherBoundMs)
                                    }
                                }
                                try {
                                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                                        change.consume()
                                        moveTo(change.position.x - down.position.x)
                                    }
                                    if (drag != null) {
                                        horizontalDrag(drag.id) { change ->
                                            moveTo(change.position.x - down.position.x)
                                            change.consume()
                                        }
                                        dragCompleted = true
                                    }
                                } finally {
                                    dragWindow = null
                                    // Only a finished gesture that actually moved a
                                    // boundary is a completed edit (storyboard).
                                    if (dragCompleted && dragChanged) {
                                        onBoundaryEdit(moveEnd, lastStartMs, lastEndMs)
                                    }
                                }
                            }
                        }
                        .semantics {
                            contentDescription = "时间轴，${if (fullRange && max != Long.MAX_VALUE) "全曲 ${formatEditorTime(0L)}–${formatEditorTime(max)}" else "本句附近 ${formatEditorTime(activeWindow.first.toLong())}–${formatEditorTime(activeWindow.second.toLong())}"}，A 起点 ${formatEditorTime(safeStart)}，B 终点 ${formatEditorTime(safeEnd)}" +
                                if (layout == PracticeLayout.WAVEFORM && playheadMs != null) {
                                    "，播放头 ${formatEditorTime(playheadMs!!)}"
                                } else ""
                        }
                        .testTag(editorTag("practice_range_slider")),
                ) {
                    val trackY = size.height / 2f
                    val window = activeWindow
                    val windowStart = window.first.toDouble()
                    val windowEnd = window.second.toDouble()
                    // Peaks, handles and the playhead use one time-to-pixel
                    // mapping, so a sound and its boundary never disagree.
                    val startX = waveformTimeToX(safeStart.toDouble(), windowStart, windowEnd, size.width)
                    val endX = waveformTimeToX(safeEnd.toDouble(), windowStart, windowEnd, size.width)
                    val inactive = colors.outlineVariant
                    val accent = colors.primary
                    // Ticket 01: in the waveform layout the track is drawn
                    // underneath the bars and stays clearly thinner than a bar,
                    // so it can no longer flatten the amplitude in the selection.
                    if (layout == PracticeLayout.WAVEFORM) {
                        val trackThickness = with(density) { waveformTrackThicknessDp().dp.toPx() }
                        drawLine(
                            inactive,
                            Offset(0f, trackY),
                            Offset(size.width, trackY),
                            strokeWidth = trackThickness,
                        )
                        drawLine(
                            accent,
                            Offset(startX, trackY),
                            Offset(endX, trackY),
                            strokeWidth = trackThickness,
                        )
                    } else {
                        // The compact slider and the word-selection layout keep
                        // their existing track drawing unchanged.
                        drawLine(inactive, Offset(0f, trackY), Offset(size.width, trackY), strokeWidth = 4.dp.toPx())
                        drawLine(accent.copy(alpha = 0.18f), Offset(startX, trackY), Offset(endX, trackY), strokeWidth = 11.dp.toPx())
                        drawLine(accent, Offset(startX, trackY), Offset(endX, trackY), strokeWidth = 5.dp.toPx())
                    }
                    // Real amplitude peaks of the chosen recording: the visible
                    // window is sliced first, then reduced to one maximum per
                    // display column, so a short late passage keeps its detail.
                    val readyWave = waveformState as? PracticeWaveformState.Ready
                    if (layout == PracticeLayout.WAVEFORM && readyWave != null &&
                        readyWave.envelope.intervalCount > 0 && readyWave.envelope.durationMs > 0L
                    ) {
                        val envelope = readyWave.envelope
                        // Ticket 01: columns follow the canvas width at the column
                        // pitch, and a bar is strictly narrower than that pitch so
                        // neighbouring bars leave a visible gap.
                        val pitchPx = with(density) { waveformColumnPitchDp().dp.toPx() }
                        val barWidthPx = with(density) { waveformBarWidthDp().dp.toPx() }
                        val columns = waveformColumnCount(size.width, pitchPx)
                        val projected = projectWaveformColumns(
                            envelope = envelope,
                            windowStartMs = windowStart,
                            windowEndMs = windowEnd,
                            columnCount = columns,
                        )
                        val windowSpan = (windowEnd - windowStart).coerceAtLeast(1.0)
                        for (column in projected.indices) {
                            val peak = projected[column].coerceIn(0f, 1f)
                            if (peak <= 0f) continue
                            val columnCenterMs = windowStart +
                                windowSpan * (column + 0.5) / columns
                            val x = waveformTimeToX(columnCenterMs, windowStart, windowEnd, size.width)
                            val halfHeight = peak * size.height * 0.42f
                            val insideSelection = columnCenterMs >= safeStart && columnCenterMs <= safeEnd
                            drawLine(
                                color = if (insideSelection) accent else inactive,
                                start = Offset(x, trackY - halfHeight),
                                end = Offset(x, trackY + halfHeight),
                                strokeWidth = barWidthPx,
                            )
                        }
                    }
                    val handlesOverlap = kotlin.math.abs(startX - endX) < thumbHitRadius
                    val handleOffset = if (handlesOverlap) 5.dp.toPx() else 0f
                    val startCenter = Offset(startX, trackY - handleOffset)
                    val endCenter = Offset(endX, trackY + handleOffset)
                    drawCircle(
                        accent.copy(alpha = 0.2f),
                        radius = 13.dp.toPx(),
                        center = if (focusEnd) endCenter else startCenter,
                    )
                    val startRadius = if (focusEnd) 6.dp.toPx() else 8.dp.toPx()
                    val endRadius = if (focusEnd) 8.dp.toPx() else 6.dp.toPx()
                    drawCircle(colors.surface, radius = startRadius + 3.dp.toPx(), center = startCenter)
                    drawCircle(accent.copy(alpha = if (focusEnd) 0.75f else 1f), radius = startRadius, center = startCenter)
                    drawCircle(colors.surface, radius = endRadius + 3.dp.toPx(), center = endCenter)
                    drawCircle(accent.copy(alpha = if (focusEnd) 1f else 0.75f), radius = endRadius, center = endCenter)
                    val head = playheadMs
                    if (layout == PracticeLayout.WAVEFORM && head != null &&
                        head >= window.first && head <= window.second
                    ) {
                        val x = waveformTimeToX(head.toDouble(), windowStart, windowEnd, size.width)
                        drawLine(
                            colors.secondary,
                            Offset(x, 2.dp.toPx()),
                            Offset(x, size.height - 2.dp.toPx()),
                            strokeWidth = 2.dp.toPx(),
                        )
                        drawCircle(colors.secondary, radius = 4.dp.toPx(), center = Offset(x, 2.dp.toPx()))
                    }
                }
                OutlinedButton(
                    onClick = { nudge(1L) },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag(editorTag("practice_plus")).semantics {
                        contentDescription = "${if (focusEnd) "终点" else "起点"}加 $nudgeStepSeconds"
                    },
                ) { Text("+$nudgeStepText", style = MaterialTheme.typography.labelSmall) }
            }
            if (inputError.isNotEmpty()) {
                Text(inputError, color = colors.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag(editorTag("practice_time_error")))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Button(
                    onClick = onPlay, enabled = enabled && safeEnd - safeStart >= 50L,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.primary),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .testTag(editorTag("practice_audition")),
                ) { PracticeGlyph("play", colors.onPrimary); Text("试听") }
                Button(
                    onClick = onLoop, enabled = enabled && safeEnd - safeStart >= 50L,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                        .testTag(editorTag("practice_loop")),
                ) { PracticeGlyph("loop"); Text("循环") }
                if (playing) SecondaryStudyButton(
                    onClick = onStop,
                    modifier = Modifier.testTag(editorTag("stop_practice_${line.lineOrder}")),
                ) { Text("停止") }
                if (onSave != null) {
                    Button(
                        onClick = onSave,
                        enabled = safeEnd - safeStart >= 50L,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceContainerHighest,
                            contentColor = colors.onSurface,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 48.dp)
                            .testTag(editorTag("practice_save")),
                    ) { Text("保存") }
                }
            }
            // Ticket 33 / P01–P02: Compact folds speed, repeats, gaps and
            // automatic audition behind one control. The other layouts keep
            // their playback choices inline. Every chip edits the same global
            // preference the settings sheet observes.
            val compactOptionsCollapsible = layout == PracticeLayout.COMPACT
            var optionsExpanded by remember(line.lyricLineId) { mutableStateOf(false) }
            if (compactOptionsCollapsible) {
                TextButton(
                    onClick = { optionsExpanded = !optionsExpanded },
                    modifier = Modifier.heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .testTag(editorTag("practice_options_toggle"))
                        .semantics {
                            contentDescription = if (optionsExpanded) {
                                "跟读选项，已展开"
                            } else {
                                "跟读选项，已收起"
                            }
                            stateDescription = if (optionsExpanded) "已展开" else "已收起"
                        },
                ) {
                    PracticeGlyph(if (optionsExpanded) "chevron" else "chevron_down")
                    Text("跟读选项", style = MaterialTheme.typography.labelSmall)
                }
            }
            if (!compactOptionsCollapsible || optionsExpanded) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("速度", style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    PracticePreferences.SPEED_CHOICES.forEach { value ->
                        FilterChip(
                            selected = value == speed,
                            onClick = { onChangeSpeed(value) },
                            label = {
                                Text("${formatPracticeSpeed(value)}×",
                                    style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.weight(1f)
                                .testTag(editorTag("practice_speed_${formatPracticeSpeed(value)}")),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("循环", style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    PracticePreferences.REPEAT_COUNT_CHOICES.forEach { value ->
                        FilterChip(
                            selected = value == repeatCount,
                            onClick = { onChangeRepeatCount(value) },
                            label = {
                                Text(formatRepeatCount(value),
                                    style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.weight(1f)
                                .testTag(editorTag("practice_count_$value")),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text("留白", style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                    PracticePreferences.GAP_CHOICES.forEach { value ->
                        FilterChip(
                            selected = value == gapMs,
                            onClick = { onChangeGapMs(value) },
                            label = {
                                Text(formatPracticeGap(value),
                                    style = MaterialTheme.typography.labelSmall)
                            },
                            modifier = Modifier.weight(1f)
                                .testTag(editorTag("practice_gap_$value")),
                        )
                    }
                }
                if (compactOptionsCollapsible) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("微调后自动试听", style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant)
                        Switch(
                            checked = autoAudition,
                            onCheckedChange = onChangeAutoAudition,
                            modifier = Modifier.testTag(editorTag("practice_auto")),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    PracticeGlyph("clock")
                    val passText = if (totalPasses == 0) {
                        "$pass / ∞ 次"
                    } else {
                        "$pass / $totalPasses 次"
                    }
                    val waitText = if (waitingGapMs > 0L) {
                        " · 跟读留白 ${formatPracticeDuration(waitingGapMs)}"
                    } else {
                        ""
                    }
                    Text("${formatPracticeSpeed(speed)}× · ${formatPracticeDuration(safeEnd - safeStart)} · $passText$waitText",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag(editorTag("practice_duration")),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag(editorTag("practice_settings_entry_editor")),
                    ) { Text("精听设置", style = MaterialTheme.typography.labelSmall) }
                    TextButton(
                        enabled = resetTarget != null,
                        onClick = {
                            val target = resetTarget ?: return@TextButton
                            startDirty = false
                            endDirty = false
                            startText = formatEditorTime(target.first)
                            endText = formatEditorTime(target.second)
                            inputError = ""
                            inputErrorEndpoint = null
                            focusManager.clearFocus()
                            onRangeChange(target.first, target.second)
                            onReset(target.first, target.second)
                        },
                        modifier = Modifier.testTag(editorTag("practice_reset"))) {
                        PracticeGlyph("reset"); Text("重置")
                    }
                }
            }
            if (!rangeAvailable) Text("音频时间太短，无法创建至少 0.050 秒的片段。", color = colors.error)
            else if (!enabled) Text("音频暂不可用，歌词和所选时间仍可查看。", color = colors.error)
    }
}

@Composable
private fun PracticeEndpoint(
    caption: String,
    value: String,
    focused: Boolean,
    error: Boolean,
    tag: String,
    inputTag: String,
    timeMs: Long,
    lowerMs: Long,
    upperMs: Long,
    onSetProgress: (Long) -> Unit,
    onFocus: () -> Unit,
    onText: (String) -> Unit,
    onFocused: (Boolean) -> Unit,
    onCommit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var hadFocus by remember(inputTag) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val color = if (error) MaterialTheme.colorScheme.error else if (focused) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.onSurfaceVariant
    val dotColor = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onFocus)
            .semantics {
                role = Role.Button
                contentDescription = "$caption $value"
                selected = focused
                progressBarRangeInfo = ProgressBarRangeInfo(timeMs.toFloat(), lowerMs.toFloat()..upperMs.toFloat())
                setProgress { progress -> onSetProgress(progress.toLong()); true }
            }
            .testTag(tag),
    ) {
        Canvas(Modifier.size(7.dp)) {
            drawCircle(dotColor)
        }
        Text(
            caption.substringBefore("  "),
            style = MaterialTheme.typography.labelSmall.copy(
                textDecoration = if (focused) TextDecoration.Underline else TextDecoration.None,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
            ),
            color = color,
            maxLines = 1,
        )
        BasicTextField(
            value = value,
            onValueChange = onText,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                color = color,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
                lineHeight = 16.sp,
            ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                onCommit()
                keyboard?.hide()
                focusManager.clearFocus()
            }),
            modifier = Modifier.weight(1f).onFocusChanged {
                onFocused(it.isFocused)
                if (!it.isFocused && hadFocus) onCommit()
                hadFocus = it.isFocused
            }
                .semantics { contentDescription = "$caption 时间，$value" }
                .testTag(inputTag),
        )
    }
}

internal fun formatEditorTime(timeMs: Long): String {
    val absolute = timeMs.coerceAtLeast(0L)
    val minutes = absolute / 60_000L
    val seconds = (absolute / 1_000L) % 60L
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}." +
        (absolute % 1_000L).toString().padStart(3, '0')
}

private fun formatPracticeDuration(durationMs: Long): String =
    String.format(Locale.ROOT, "%.3fs", durationMs.coerceAtLeast(0L) / 1_000.0)

private fun parsePracticeTime(raw: String): Long? {
    val value = raw.trim()
    val minuteMatch = Regex("^(\\d+):([0-5]?\\d)(?:[.,](\\d{1,3}))?$").matchEntire(value)
    if (minuteMatch != null) {
        val minutes = minuteMatch.groupValues[1].toLongOrNull() ?: return null
        val seconds = minuteMatch.groupValues[2].toLongOrNull() ?: return null
        val fraction = minuteMatch.groupValues[3].padEnd(3, '0').ifEmpty { "000" }.toLong()
        return try {
            Math.addExact(Math.addExact(Math.multiplyExact(minutes, 60_000L), seconds * 1_000L), fraction)
        } catch (_: ArithmeticException) {
            null
        }
    }
    val secondMatch = Regex("^\\d+(?:[.,](\\d{1,3}))?$").matchEntire(value) ?: return null
    val parts = value.replace(',', '.').split('.')
    val seconds = parts[0].toLongOrNull() ?: return null
    val fraction = parts.getOrNull(1).orEmpty().padEnd(3, '0').ifEmpty { "000" }.toLong()
    return try {
        Math.addExact(Math.multiplyExact(seconds, 1_000L), fraction)
    } catch (_: ArithmeticException) {
        null
    }
}

/** A line can be clipped only with a usable, non-empty normalized range. */
internal fun isPreviewable(line: LyricLineEntity): Boolean =
    line.validityState != LyricLineValidityState.INVALID_TIMING.storageKey &&
        line.endTimeMs > line.startTimeMs

internal fun isPracticeRange(line: LyricLineEntity): Boolean =
    isPreviewable(line) && line.endTimeMs - line.startTimeMs >= 50L

/** Returns the single normalized range used by reset text and playback state. */
internal fun practiceResetTarget(
    line: LyricLineEntity,
    trackDurationMs: Long?,
): Pair<Long, Long>? {
    val max = trackDurationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
    if (max < 50L) return null
    if (!isPracticeRange(line)) {
        return trackDurationMs?.takeIf { it >= 50L }?.let { 0L to it }
    }
    val timing = LyricTimingLayers.from(line).normalized
    val start = timing.startTimeMs.coerceIn(0L, max - 50L)
    val end = timing.endTimeMs.coerceIn(start + 50L, max)
    return start to end
}

private fun saturatedAddMs(value: Long, delta: Long): Long = try {
    Math.addExact(value, delta)
} catch (_: ArithmeticException) {
    if (delta >= 0L) Long.MAX_VALUE else Long.MIN_VALUE
}

private fun mediaHealthLabel(decision: MediaHealthDecision): String = when {
    decision.isUnavailable -> when (decision.healthState) {
        MediaHealthState.STALE_PERMISSION -> "权限失效"
        MediaHealthState.ERROR -> "文件错误"
        MediaHealthState.PENDING -> "待检查"
        else -> "不可用"
    }
    decision.isTemporary -> "仅临时可读"
    else -> "可用"
}

/**
 * Position is only meaningful where playback is stopped: while the full song is
 * playing the state carries the position it started from, not the live one, so
 * showing it would freeze the label at the resume point.
 */
private fun mainStateLabel(state: PlaybackState): String = when (state) {
    PlaybackState.Idle -> "全曲：未播放"
    is PlaybackState.PlayingMain -> "全曲：播放中"
    is PlaybackState.MainPaused ->
        "全曲：已暂停（${formatLyricTime(state.positionMs)}）"
    is PlaybackState.MainPausedForPreview ->
        "全曲：已暂停（${formatLyricTime(state.resumePositionMs)}）"
    is PlaybackState.Previewing -> "全曲：已暂停（预览中）"
    is PlaybackState.Error -> "全曲：播放出错"
}

private fun PlaybackState.mainTrackIdOrNull(): Long? = when (this) {
    is PlaybackState.PlayingMain -> trackId
    is PlaybackState.MainPaused -> trackId
    is PlaybackState.MainPausedForPreview -> trackId
    else -> null
}

private fun PlaybackState.positionTrackId(contexts: List<LyricLineContext>?): Long? =
    if (this is PlaybackState.Previewing) {
        contexts
            ?.firstOrNull { it.current.lyricLineId == lineId }
            ?.current
            ?.trackId
    } else {
        mainTrackIdOrNull()
    }

private fun formatPlaybackTime(positionMs: Long): String {
    val totalSeconds = (positionMs.coerceAtLeast(0L) / 1_000L)
    return "%02d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
}

/**
 * Ticket 02: purposes that identify the reader's current line in the reader.
 * Ordinary lexeme previews keep LYRIC_PREVIEW, so both show the same state.
 */
private fun PlaybackPurpose.isReaderPreview(): Boolean =
    this == PlaybackPurpose.CURRENT_LINE || this == PlaybackPurpose.LYRIC_PREVIEW

private fun previewStatusLabel(state: PlaybackState): String {
    val previewing = state as? PlaybackState.Previewing ?: return "未在预览"
    val range = "${formatLyricTime(previewing.startMs)} → ${formatLyricTime(previewing.endMs)}"
    if (previewing.waiting) {
        return "跟读留白 ${formatPracticeDuration(previewing.gapWaitMs)}：请重复本句（$range）"
    }
    return if (previewing.loop) "预览中：循环（$range）" else "预览中：单句（$range）"
}

private fun stageLabel(stage: PlaybackStage): String = when (stage) {
    PlaybackStage.MAIN -> "整曲"
    PlaybackStage.PREVIEW -> "原句切片"
}

private fun clipListAudioUnavailableReason(canPlayAudio: Boolean): String? =
    if (canPlayAudio) null else
        "音频当前不可播放；歌词、片段列表和重新关联仍然可用，学习记录不会被改动。"
