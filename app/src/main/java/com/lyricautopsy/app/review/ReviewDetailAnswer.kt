package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.SongDisplayName
import com.lyricautopsy.app.library.GrammarHintState
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.LexemeCardActions
import com.lyricautopsy.app.library.LocalSelectionClipboard
import com.lyricautopsy.app.library.LocalSelectionCoordinator
import com.lyricautopsy.app.library.LocalSelectionCreateHost
import com.lyricautopsy.app.library.NewLexemePrefill
import com.lyricautopsy.app.library.RecognizedSelectionSpan
import com.lyricautopsy.app.library.SelectionClipboard
import com.lyricautopsy.app.library.SelectionCoordinator
import com.lyricautopsy.app.library.SelectionCreateHost
import com.lyricautopsy.app.library.SelectionNewLexemeDialog
import com.lyricautopsy.app.library.SelectableSurfaceText
import com.lyricautopsy.app.library.effectiveReading
import com.lyricautopsy.app.library.LexemeHighlightSpan
import com.lyricautopsy.app.library.LexemeMeaningSource
import com.lyricautopsy.app.library.LexemeUserContentEditor
import com.lyricautopsy.app.library.PracticeHost
import com.lyricautopsy.app.library.PracticeContextCard
import com.lyricautopsy.app.library.PracticePreferencesStore
import com.lyricautopsy.app.library.practiceLineOf
import com.lyricautopsy.app.library.rememberPracticePreferencesStore
import com.lyricautopsy.app.library.LexemeSpeakerControls
import com.lyricautopsy.app.library.lexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import com.lyricautopsy.app.library.buildHighlightedLine
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import com.lyricautopsy.app.playback.PracticeAuditionCoordinator
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The answer body of T12. It is rendered only by [ReviewDetailScreen] after a
 * judgement has been selected, never by the recall stage.
 *
 * Everything here is read through Flows supplied by the data layer: this
 * composable never queries Room or builds a player during recomposition.
 */
@Composable
internal fun ReviewDetailAnswer(
    lexemeId: Long,
    languageTag: String,
    contextsFlow: Flow<List<ReviewLexemeContext>>,
    modifier: Modifier = Modifier,
    userContentRepository: UserContentRepository? = null,
    mediaSourceDataSource: TrackMediaSourceDataSource? = null,
    /** Ticket 32: each context's recording duration, from the library row. */
    trackDurations: Flow<Map<Long, Long>> = flowOf(emptyMap()),
    playback: PlaybackController? = null,
    mixedReview: Boolean = false,
    /** Ticket 08 seam: the same global store song detail uses; default is app-wide. */
    practicePreferencesStore: PracticePreferencesStore? = null,
    /** Ticket 17 seam: a settings file hand-off; null opens the SAF picker. */
    practicePreferencesTransfer: com.lyricautopsy.app.library.PracticePreferencesTransfer? = null,
    /** Ticket 09 seam: saving from a revealed answer writes only clip storage. */
    practiceClipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
    /** Ticket 12 seam: validated word timings for this answer's song. */
    practiceWordTimingSource: com.lyricautopsy.app.library.PracticeWordTimingSource =
        com.lyricautopsy.app.library.EnhancedLrcWordTimingSource,
    /**
     * Ticket 22: the app-wide preparation seam. The revealed answer reopens the
     * recording song detail already prepared (P19) instead of decoding it
     * again; null keeps previews/tests on a card-scoped instance.
     */
    practiceWaveformRepository: com.lyricautopsy.app.library.PracticeWaveformRepository? = null,
    /** Ticket 37 seam: one audition debouncer shared by every context card. */
    boundaryAuditionScheduler: BoundaryAuditionScheduler? = null,
    /** Ticket 06: head form of the bound lexeme, for the imported fallback overlay. */
    normalizedForm: String? = null,
    /** Ticket 06: reactive imported-dictionary fallback; null keeps built-in values. */
    importedFieldsLookup: ImportedFieldsLookup? = null,
    /** Ticket 04: the bound lexeme row, so a created entry shows its snapshot without contexts. */
    lexemeRecordFlow: Flow<LexemeEntity?> = flowOf(null),
    /** Ticket 04: writes the learner-written recall cue of a created entry. */
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
    /** Ticket 05 seam: tests observe selection copies; production uses the platform clipboard. */
    selectionClipboard: SelectionClipboard? = null,
    onBackToLyrics: (ReviewLexemeContext) -> Unit = {},
    onOpenGrammarPack: (ReviewLexemeContext) -> Unit = {},
    lexemePronunciation: LexemePronunciation? = null,
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    onOpenPersonalPronunciationImport: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationManagement: (com.lyricautopsy.app.pronunciation.LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onOpenPronunciationLibrary: (String) -> Unit = {},
    onPersonalAudioAttached: () -> Unit = {},
) {
    val contexts by remember(contextsFlow, languageTag) {
        contextsFlow.map { rows -> orderReviewContexts(rows, languageTag) }
    }.collectAsState(initial = emptyList())
    val lexemeRecord by remember(lexemeRecordFlow) { lexemeRecordFlow }
        .collectAsState(initial = null)
    val learnerCreated = lexemeRecord?.learnerCreated == true
    val headNormalizedForm = normalizedForm ?: contexts.firstOrNull()?.normalizedForm
    val importedFields by remember(importedFieldsLookup, languageTag, headNormalizedForm) {
        if (importedFieldsLookup == null || headNormalizedForm.isNullOrBlank()) {
            flowOf<ImportedLexemeFields?>(null)
        } else {
            importedFieldsLookup.fields(languageTag, headNormalizedForm)
        }
    }.collectAsState(initial = null)
    val audio by remember(contextsFlow, mediaSourceDataSource, trackDurations) {
        observeReviewTrackAudio(contextsFlow, mediaSourceDataSource, trackDurations)
    }.collectAsState(initial = emptyMap())
    val userContent by remember(userContentRepository, lexemeId) {
        observeReviewUserContent(userContentRepository, lexemeId)
    }.collectAsState(initial = null)
    val playbackStates = remember(playback) {
        playback?.state ?: MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    }
    val playbackState by playbackStates.collectAsState()
    val previewingLineId = (playbackState as? PlaybackState.Previewing)?.lineId
    // A failed line preview is the answer's own recoverable state: the verdict
    // already recorded, the lyrics and the review schedule are untouched, so it
    // only needs a retry here (T19).
    val previewError = (playbackState as? PlaybackState.Error)
        ?.takeIf { it.stage == PlaybackStage.PREVIEW }
    val scope = rememberCoroutineScope()
    val practiceStore = rememberPracticePreferencesStore(practicePreferencesStore)
    val practicePreferences by practiceStore.preferences.collectAsState()
    // Ticket 22 / P17: with Waveform preferred, prepare the recording of the
    // context this answer shows first, so expanding 精听 reuses it. Another
    // preferred layout waits for the editor to ask for peaks.
    LaunchedEffect(practiceWaveformRepository, audio, practicePreferences.layout) {
        val source = contexts.firstOrNull()
            ?.let { (audio[it.trackId] as? ReviewTrackAudio.Available)?.uri }
        practiceWaveformRepository?.prewarm(source, practicePreferences.layout)
    }
    var activePracticeKey by rememberSaveable { mutableStateOf<String?>(null) }
    val requestPracticeOwnership: (String) -> Unit = remember {
        { key -> activePracticeKey = key }
    }
    // Ticket 37: the review answer shares one audition coordinator across all
    // of its cross-song context cards so a playback start on one cancels a
    // queued boundary audition on another, without touching the provisional
    // rating or any scheduling state.
    val auditionCoordinator = remember(boundaryAuditionScheduler) {
        PracticeAuditionCoordinator(boundaryAuditionScheduler ?: BoundaryAuditionScheduler())
    }

    val head = contexts.firstOrNull()
    val contextualMeaningEntry = contexts.firstOrNull { it.contextualSense() != null }
    val contextualMeaning = contextualMeaningEntry?.contextualSense()
    // Ticket 04: with a stored row the saved columns are authoritative; a
    // learner-created entry never falls back to an occurrence copy or imported data.
    val hasRecord = lexemeRecord != null
    val resolvedFields = resolveLexemeFields(
        language = languageTag,
        // A created entry uses only its saved snapshot; an extracted entry keeps
        // the existing occurrence-gloss fallback when its base column is empty.
        builtInMeaning = if (learnerCreated) {
            lexemeRecord?.baseMeaning
        } else {
            lexemeRecord?.baseMeaning ?: head?.dictionaryGloss()
        },
        builtInIpa = if (hasRecord) lexemeRecord?.ipa else head?.ipa,
        builtInReading = if (hasRecord) lexemeRecord?.reading else head?.reading,
        builtInPartOfSpeech = if (hasRecord) lexemeRecord?.partOfSpeech else head?.partOfSpeech,
        meaningOverride = userContent?.meaningOverride,
        ipaOverride = userContent?.ipaOverride,
        readingOverride = userContent?.readingOverride,
        imported = importedFields,
        learnerCreated = learnerCreated,
    )
    val baseMeaning = resolvedFields.meaning.value
    val displayMeaning = baseMeaning ?: contextualMeaning
    val meaningSourceLabel = when {
        resolvedFields.meaning.origin == FieldOrigin.USER_CORRECTION ->
            FieldOrigin.USER_CORRECTION.label
        resolvedFields.meaning.origin == FieldOrigin.LEARNER_CREATED ->
            FieldOrigin.LEARNER_CREATED.label
        resolvedFields.meaning.origin == FieldOrigin.BUILT_IN ->
            LexemeMeaningSource.DICTIONARY.label
        resolvedFields.meaning.origin == FieldOrigin.IMPORTED ->
            FieldOrigin.IMPORTED.label
        contextualMeaning != null -> LexemeMeaningSource.CONTEXTUAL.label
        else -> null
    }
    val selectionPrefillState = remember(lexemeId) { mutableStateOf<NewLexemePrefill?>(null) }
    val selectionCoordinator = remember(lexemeId) { SelectionCoordinator() }
    val selectionCreateHost = remember(lexemeLibraryRepository, lexemeId) {
        lexemeLibraryRepository?.let { repository ->
            SelectionCreateHost { prefill -> selectionPrefillState.value = prefill }
        }
    }
    val answerHeadword = (headNormalizedForm ?: head?.normalizedForm).orEmpty()
        .takeIf { it.isNotBlank() }
    val answerReading = resolvedFields.pronunciation.value
        ?.takeIf { !resolvedFields.pronunciation.isMissing }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val actions = remember(userContentRepository, lexemeLibraryRepository, scope) {
        userContentRepository?.let { repository ->
            LexemeCardActions(
                setNote = { id, note -> scope.launch { repository.setNote(id, note) } },
                setFamiliarity = { id, familiarity ->
                    scope.launch { repository.setFamiliarity(id, familiarity) }
                },
                setHidden = { id, hidden -> scope.launch { repository.setHidden(id, hidden) } },
                addTag = { id, name -> scope.launch { repository.addTag(id, name) } },
                removeTag = { id, name -> scope.launch { repository.removeTag(id, name) } },
                setMeaningOverride = { id, value ->
                    scope.launch {
                        repository.setOverride(id, UserOverrideField.MEANING, value)
                    }
                },
                setOverride = { id, field, value ->
                    scope.launch { runCatching { repository.setOverride(id, field, value) } }
                },
                clearOverride = { id, field ->
                    scope.launch { runCatching { repository.clearOverride(id, field) } }
                },
                setRecallCue = { id, cue ->
                    lexemeLibraryRepository?.let { library ->
                        scope.launch { runCatching { library.setRecallCue(id, cue) } }
                    }
                },
            )
        }
    }

    CompositionLocalProvider(
        LocalSelectionClipboard provides selectionClipboard,
        LocalSelectionCreateHost provides selectionCreateHost,
        LocalSelectionCoordinator provides selectionCoordinator,
    ) {
    Column(
        modifier = modifier.fillMaxWidth().testTag("review_detail_answer"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "词条详情",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("review_answer_title"),
        )
        if (learnerCreated) {
            Text(
                text = "自建词条",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("review_detail_learner_created"),
            )
        }
        lexemeRecord?.recallCue?.takeIf { it.isNotBlank() }?.let { cue ->
            Text(
                text = "区分提示：$cue",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("review_detail_recall_cue"),
            )
        }
        if (previewError != null) {
            Text(
                text = "试听失败：${previewError.message}。歌词与复习进度未被修改。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("review_playback_error")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(
                onClick = { playback?.retryPreview() },
                enabled = playback != null,
                modifier = Modifier.testTag("review_playback_retry"),
            ) {
                Text("重试试听")
            }
        }
        if (mixedReview) {
            // Mixed review is an explicit mode: the language badge above plus
            // this line say exactly which partition the contexts came from.
            Text(
                text = "混合复习：本词只展示所选语言（$languageTag）的语境。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_mixed_notice"),
            )
        }
        SelectableSurfaceText(
            text = if (displayMeaning == null) "暂无释义" else "释义：$displayMeaning",
            languageTag = languageTag,
            textModifier = Modifier.testTag("review_detail_base_meaning"),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (meaningSourceLabel != null) {
            Text(
                text = "释义来源：$meaningSourceLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_meaning_source"),
            )
        }
        if (head == null) {
            Text(
                text = "当前语言暂无歌词语境。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_detail_contexts_empty"),
            )
        }
        // Ticket 07: a stored lexeme row carries its own part of speech even
        // when the answer has no active lyric example.
        if (head != null || hasRecord) {
            SelectableSurfaceText(
                text = "词性：${resolvedFields.partOfSpeech.value ?: "词性未标注"}",
                languageTag = languageTag,
                textModifier = Modifier.testTag("review_detail_part_of_speech"),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectableSurfaceText(
                text = resolvedPronunciationLabel(
                    language = languageTag,
                    builtInIpa = if (hasRecord) lexemeRecord?.ipa else head?.ipa,
                    builtInReading = if (hasRecord) lexemeRecord?.reading else head?.reading,
                    override = userContent?.pronunciationOverride(languageTag),
                    imported = importedFields,
                    learnerCreated = learnerCreated,
                ),
                languageTag = languageTag,
                textModifier = Modifier
                    .weight(1f)
                    .testTag("review_detail_pronunciation"),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (lexemePronunciation != null && answerHeadword != null) {
                LexemeSpeakerControls(
                    headword = answerHeadword,
                    owner = lexemePronunciationOwner(
                        lexemeId = lexemeId,
                        language = languageTag,
                        normalizedForm = answerHeadword,
                        reading = answerReading,
                    ),
                    tagSuffix = lexemeId,
                    pronunciation = lexemePronunciation,
                    pronunciationPreferences = lexemePronunciationPreferences,
                    showStatusLine = false,
                    onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                    onOpenPronunciationManagement = onOpenPronunciationManagement,
                    onOpenPronunciationLibrary = onOpenPronunciationLibrary,
                )
            }
        }

        contexts.forEach { context ->
            val chosenAudio = audio[context.trackId] as? ReviewTrackAudio.Available
            ReviewDetailContextCard(
                context = context,
                audio = audio[context.trackId],
                playback = playback,
                previewing = previewingLineId == context.lyricLineId,
                resolvedMeaning = displayMeaning,
                answerHeadword = answerHeadword,
                answerReading = answerReading,
                practiceHost = PracticeHost(
                    uri = chosenAudio?.uri,
                    audioAvailable = chosenAudio != null,
                    // Ticket 32: marking and full-scale editing use this
                    // context's recording, never the parked main player.
                    trackDurationMs = chosenAudio?.durationMs,
                    showMarkers = chosenAudio != null &&
                        (playbackState as? PlaybackState.PlayingMain)?.trackId == context.trackId,
                    playback = playback,
                    preferenceStore = practiceStore,
                    preferencesTransfer = practicePreferencesTransfer,
                    activeKey = activePracticeKey,
                    onRequestOwnership = requestPracticeOwnership,
                    clipDao = practiceClipDao,
                    clipOccurrenceId = context.occurrenceId,
                    clipUtf16Start = context.utf16Start,
                    clipUtf16End = context.utf16End,
                    clipSelectedText = context.surface,
                    wordTimingSource = practiceWordTimingSource,
                    waveformRepository = practiceWaveformRepository,
                    auditionCoordinator = auditionCoordinator,
                ),
                onBackToLyrics = onBackToLyrics,
                onOpenGrammarPack = onOpenGrammarPack,
            )
        }

        if (actions != null) {
            LexemeUserContentEditor(
                lexemeId = lexemeId,
                content = userContent,
                actions = actions,
                language = languageTag,
                learnerCreated = learnerCreated,
                recallCue = lexemeRecord?.recallCue,
            )
        }
    }
    val pendingSelectionPrefill = selectionPrefillState.value
    if (pendingSelectionPrefill != null && lexemeLibraryRepository != null) {
        SelectionNewLexemeDialog(
            prefill = pendingSelectionPrefill,
            repository = lexemeLibraryRepository,
            onCancel = { selectionPrefillState.value = null },
            onCreated = { selectionPrefillState.value = null },
            onPersonalAudioAttached = onPersonalAudioAttached,
        )
    }
    }
}

/** One cross-song occurrence: original line, meaning source and three actions. */
@Composable
private fun ReviewDetailContextCard(
    context: ReviewLexemeContext,
    audio: ReviewTrackAudio?,
    playback: PlaybackController?,
    previewing: Boolean,
    resolvedMeaning: String?,
    answerHeadword: String?,
    answerReading: String?,
    practiceHost: PracticeHost,
    onBackToLyrics: (ReviewLexemeContext) -> Unit,
    onOpenGrammarPack: (ReviewLexemeContext) -> Unit,
) {
    val playable = playback != null && audio is ReviewTrackAudio.Available &&
        context.lineEndMs > context.lineStartMs
    val highlightStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val highlightedLine: AnnotatedString = remember(
        context.lineText,
        context.utf16Start,
        context.utf16End,
        highlightStyle,
    ) {
        buildHighlightedLine(
            text = context.lineText.ifBlank { "（空行）" },
            spans = listOf(
                LexemeHighlightSpan(
                    utf16Start = context.utf16Start,
                    utf16End = context.utf16End,
                ),
            ),
            style = highlightStyle,
        )
    }
    val recognizedSpans = remember(context, answerHeadword, answerReading) {
        listOf(
            RecognizedSelectionSpan(
                lexemeId = context.lexemeId,
                occurrenceId = context.occurrenceId,
                surface = context.surface,
                utf16Start = context.utf16Start,
                utf16End = context.utf16End,
                headword = answerHeadword?.takeIf { it.isNotBlank() }
                    ?: context.normalizedForm,
                reading = answerReading ?: effectiveReading(
                    context.languageTag,
                    context.reading,
                    context.ipa,
                ),
            ),
        )
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("review_detail_context_${context.occurrenceId}"),
    ) {
        // Read once: both the sense line and the source label depend on it.
        val sense = context.contextualSense()
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "歌曲：${SongDisplayName.title(context.trackTitle)} · 第 ${context.lineOrder} 句",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_context_track"),
            )
            if (context.lineText.isBlank()) {
                Text(
                    text = highlightedLine,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("review_context_line"),
                )
            } else {
                SelectableSurfaceText(
                    text = highlightedLine,
                    languageTag = context.languageTag,
                    recognized = recognizedSpans,
                    textModifier = Modifier.testTag("review_context_line"),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            sense?.takeIf { it != resolvedMeaning }?.let { meaning ->
                SelectableSurfaceText(
                    text = "此处（语境义）：$meaning",
                    languageTag = context.languageTag,
                    textModifier = Modifier.testTag("review_context_meaning"),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text(
                text = GrammarHintState.NOT_GENERATED.label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("review_context_grammar_state"),
            )
            // Ticket 08: the chosen occurrence supplies its own song and
            // original lyric line, even when another song was open earlier.
            PracticeContextCard(
                host = practiceHost,
                line = practiceLineOf(
                    trackId = context.trackId,
                    lyricLineId = context.lyricLineId,
                    lineOrder = context.lineOrder,
                    language = context.languageTag,
                    lineText = context.lineText,
                    startMs = context.lineStartMs,
                    endMs = context.lineEndMs,
                    // Ticket 29: the chosen context's own original LRC data, so
                    // two songs with identical text keep their own word times.
                    rawText = context.lineRawText ?: context.lineText,
                    rawStartTimeMs = context.lineRawStartMs ?: context.lineStartMs,
                    rawEndTimeMs = context.lineRawEndMs,
                    inlineTimingMs = context.lineInlineTimingMs,
                    timingSource = context.lineTimingSource
                        ?: com.lyricautopsy.app.data.LyricTimingSource.DERIVED.storageKey,
                    // Ticket 14: keep the live line's version/key so saved clips
                    // and word timing stay bound to this exact version line.
                    versionUuid = context.versionUuid,
                    lineKey = context.lineKey,
                ),
                contextKey = "review_${context.occurrenceId}",
                tagPrefix = "review${context.occurrenceId}",
                previewingThisLine = previewing,
                originalLinePlayTag = "review_context_play",
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = { onBackToLyrics(context) },
                    modifier = Modifier.testTag("review_context_back_to_lyrics"),
                ) {
                    Text("回到歌词")
                }
                TextButton(
                    onClick = { onOpenGrammarPack(context) },
                    modifier = Modifier.testTag("review_context_grammar"),
                ) {
                    Text("语法提示")
                }
            }
            val availableAudio = audio as? ReviewTrackAudio.Available
            availableAudio?.warning?.let { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("review_context_audio_warning")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (!playable && !previewing) {
                Text(
                    text = "未关联音频或该句时间轴不可用，无法试听原句" +
                        "（歌词与学习进度不受影响）。${audio?.let { (it as? ReviewTrackAudio.Unavailable)?.reason ?: "" } ?: ""}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("review_context_play_unavailable"),
                )
            }
        }
    }
}
