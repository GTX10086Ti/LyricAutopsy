package com.lyricautopsy.app.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.NewLexemeDialog
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.playback.BackgroundPlaybackAvailability
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.study.LexemeStudyDetail
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.study.StudyPreferenceOutcome
import com.lyricautopsy.app.study.StudyPreferenceRepository
import com.lyricautopsy.app.ui.StudyChoiceChip
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.ResolvedLexemeField
import com.lyricautopsy.app.usercontent.ResolvedLexemeFields
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import com.lyricautopsy.app.pronunciation.LexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPreferences
import com.lyricautopsy.app.pronunciation.PronunciationFlagRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keep the originating reader/search composed beneath this destination. */
@Composable
internal fun LexemeLookup(
    id: Long,
    dao: LexemeDao,
    lyrics: LyricLineDataSource?,
    media: TrackMediaSourceDataSource?,
    playback: PlaybackController?,
    userContentRepository: UserContentRepository?,
    // Ticket 14: optional study-preference seam. Null keeps older previews and
    // tests read-only (no study controls are rendered or written).
    studyRepository: StudyPreferenceRepository? = null,
    now: Long? = null,
    initialOccurrenceId: Long? = null,
    /** Ticket 04: writes the learner-written recall cue of a created entry. */
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
    /** Ticket 09: safe deletion preview/commit for learner-created entries. */
    lexemeDeletionRepository: com.lyricautopsy.app.lexicon.LexemeDeletionRepository? = null,
    /** Ticket 05 seam: tests observe selection copies; production uses the platform clipboard. */
    selectionClipboard: SelectionClipboard? = null,
    /** Ticket 06: opens the saved detail of a lexeme created from a dictionary sense. */
    onOpenLexeme: ((Long) -> Unit)? = null,
    /** Ticket 19: language-wide pronunciation pack library. */
    onOpenPronunciationLibrary: ((String) -> Unit)? = null,
    /** Ticket 21: per-entry personal recording management. */
    onOpenPronunciationManagement: ((LexemePronunciationOwner, String) -> Unit)? = null,
    lexemePronunciation: LexemePronunciation? = null,
    lexemePronunciationPreferences: LexemePronunciationPreferences? = null,
    pronunciationFlagRepository: PronunciationFlagRepository? = null,
    onOpenPersonalPronunciationImport: (LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    /** Ticket 22: refresh speakers after creation saves a personal file. */
    onPersonalAudioAttached: () -> Unit = {},
    close: () -> Unit,
) {
    val record by remember(id, dao) { dao.observeHeadword(id) }.collectAsState(null)
    val content by remember(id, userContentRepository) {
        observeReviewUserContent(userContentRepository, id)
    }.collectAsState(null)
    // Observe the dictionary fallback and active contexts in this screen's own
    // composition rather than inside the Dialog content: a Dialog window may be
    // composed before it receives frames on a freshly focused test window, so
    // effects started inside it could otherwise wait forever for their first
    // Room emission.
    val wordRecord = record
    val referenceNow = remember(id, now) { now ?: System.currentTimeMillis() }
    val studyDetail by remember(id, studyRepository, referenceNow) {
        studyRepository?.observeLexemeDetail(id, referenceNow) ?: flowOf(null)
    }.collectAsState(initial = null)
    val memberGroupNames by remember(id, dao, wordRecord?.language, wordRecord?.normalizedForm) {
        val headword = wordRecord
        if (headword == null) {
            flowOf<List<String>?>(null)
        } else {
            dao.observeHeadwordGroups(headword.language, headword.normalizedForm)
        }
    }.collectAsState(initial = null)
    val importedFields by remember(
        id,
        dao,
        wordRecord?.language,
        wordRecord?.normalizedForm,
        wordRecord?.learnerCreated,
    ) {
        if (wordRecord == null || wordRecord.learnerCreated) {
            flowOf<ImportedLexemeFields?>(null)
        } else {
            dao.observeImportedSenseRows(wordRecord.language, wordRecord.normalizedForm)
                .map { rows -> importedLexemeFields(rows) }
        }
    }.collectAsState(initial = null)
    val examples by remember(id, dao, wordRecord?.language) {
        if (wordRecord == null) {
            flowOf<List<ReviewLexemeContext>?>(null)
        } else {
            dao.observeLexemeContexts(id, wordRecord.language)
        }
    }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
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
    var preferenceError by remember(id) { mutableStateOf<String?>(null) }
    val selectPreference: (StudyPreference) -> Unit = { target ->
        val repository = studyRepository
        if (repository != null) {
            preferenceError = null
            scope.launch {
                when (val outcome = repository.setPreference(id, target)) {
                    is StudyPreferenceOutcome.Saved -> preferenceError = null
                    is StudyPreferenceOutcome.Failed -> preferenceError = outcome.reason
                }
            }
        }
    }
    var selected by rememberSaveable(id) { mutableStateOf<Long?>(null) }
    val context = LocalContext.current
    val focusedOccurrenceId = initialOccurrenceId
    var previewLine by remember { mutableStateOf<Long?>(null) }
    var showCorrectionEditor by rememberSaveable(id) { mutableStateOf(false) }
    var showDeletion by rememberSaveable(id) { mutableStateOf(false) }
    var detailMenuExpanded by remember(id) { mutableStateOf(false) }
    DisposableEffect(playback) {
        onDispose {
            val state = playback?.state?.value
            if (state is com.lyricautopsy.app.playback.PlaybackState.Previewing &&
                state.lineId == previewLine
            ) playback?.stopPreview()
        }
    }
    val list = rememberLazyListState()
    val selectionPrefillState = remember(id) { mutableStateOf<NewLexemePrefill?>(null) }
    // Ticket 06: a chosen dictionary sense opens the same editable form; only an
    // explicit save writes the new independent lexeme.
    val sensePrefillState = remember(id) { mutableStateOf<NewLexemePrefill?>(null) }
    var senseCreatedNotice by remember(id) { mutableStateOf<String?>(null) }
    val selectionCoordinator = remember(id) { SelectionCoordinator() }
    val selectionCreateHost = remember(lexemeLibraryRepository, id) {
        lexemeLibraryRepository?.let { repository ->
            SelectionCreateHost { prefill -> selectionPrefillState.value = prefill }
        }
    }
    val back = { if (selected != null) selected = null else close() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(
            LocalSelectionClipboard provides selectionClipboard,
            LocalSelectionCreateHost provides selectionCreateHost,
            LocalSelectionCoordinator provides selectionCoordinator,
        ) {
        Box(Modifier.fillMaxSize()) {
        Surface(Modifier.fillMaxSize()) {
            val word = record
            if (word == null) {
                TextButton(onClick = close) { Text("返回") }
                return@Surface
            }
            // Ticket 06: imported dictionary fallback observed separately from
            // built-in columns and learner corrections; import/removal updates
            // the effective fields without moving any study record.
            val target = examples?.firstOrNull { it.occurrenceId == selected }
            LaunchedEffect(target, examples) {
                if (examples != null && target == null) selected = null
            }
            if (target != null && lyrics != null) {
                key(target.occurrenceId) {
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = target.trackId, title = target.trackTitle,
                            initialLineId = target.lyricLineId,
                        ),
                        lyricLineDataSource = lyrics,
                        lexemeDataSource = dao,
                        mediaSourceDataSource = media,
                        playback = playback,
                        focusedOccurrence = target.occurrenceId,
                        // Ticket 05: the example reader obeys the same
                        // background availability rule as the main reader.
                        backgroundPlaybackAvailable = {
                            BackgroundPlaybackAvailability.canContinue(context)
                        },
                        userContentRepository = userContentRepository,
                        importedFieldsLookup = remember(dao) { RoomImportedFieldsLookup(dao) },
                        lexemeLibraryRepository = lexemeLibraryRepository,
                        selectionClipboard = selectionClipboard,
                        onBack = back,
                    )
                }
                return@Surface
            }
            val resolved = resolveLexemeFields(
                language = word.language,
                builtInMeaning = word.baseMeaning,
                builtInIpa = word.ipa,
                builtInReading = word.reading,
                builtInPartOfSpeech = word.partOfSpeech,
                meaningOverride = content?.meaningOverride,
                ipaOverride = content?.ipaOverride,
                readingOverride = content?.readingOverride,
                imported = importedFields,
                learnerCreated = word.learnerCreated,
            )
            LazyColumn(
                state = list,
                modifier = Modifier.testTag("lexeme_detail_list"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Explicit keys keep the lazy list stable when the observed
                // context rows arrive after the first measure (mixing keyed
                // occurrence rows with unkeyed header items could otherwise
                // measure one item past a stale 3-item interval list).
                item(key = "lexeme_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(
                            onClick = close,
                            modifier = Modifier.testTag("lexeme_detail_back"),
                        ) { Text("返回") }
                        if (word.learnerCreated && lexemeDeletionRepository != null) {
                            Box {
                                TextButton(
                                    onClick = { detailMenuExpanded = true },
                                    modifier = Modifier
                                        .testTag("lexeme_detail_more")
                                        .semantics { contentDescription = "词条操作" },
                                ) { Text("⋯") }
                                DropdownMenu(
                                    expanded = detailMenuExpanded,
                                    onDismissRequest = { detailMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("删除自建词条") },
                                        onClick = {
                                            detailMenuExpanded = false
                                            showDeletion = true
                                        },
                                        modifier = Modifier.testTag("lexeme_detail_delete"),
                                    )
                                }
                            }
                        }
                    }
                    Text("词条详情", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            word.normalizedForm,
                            style = MaterialTheme.typography.headlineLarge,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("lexeme_detail_headword"),
                        )
                        val detailReading = resolved.pronunciation.value
                            ?.takeIf { !resolved.pronunciation.isMissing }
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        if (lexemePronunciation != null) {
                            LexemeSpeakerControls(
                                headword = word.normalizedForm,
                                owner = lexemePronunciationOwner(
                                    lexemeId = id,
                                    language = word.language,
                                    normalizedForm = word.normalizedForm,
                                    reading = detailReading,
                                ),
                                tagSuffix = id,
                                pronunciation = lexemePronunciation,
                                pronunciationPreferences = lexemePronunciationPreferences,
                                pronunciationFlagRepository = pronunciationFlagRepository,
                                onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                                onOpenPronunciationManagement = { owner, form ->
                                    onOpenPronunciationManagement?.invoke(owner, form)
                                },
                                onOpenPronunciationLibrary = { language ->
                                    onOpenPronunciationLibrary?.invoke(language)
                                },
                                showStatusLine = false,
                                showDetailManagePronunciation = onOpenPronunciationManagement != null,
                            )
                        }
                    }
                    val effectiveGroups = studyDetail?.explanation?.groupBadges
                        ?: memberGroupNames.orEmpty()
                    Text(
                        text = (if (word.language == "ja") "日语" else "英语") + " · " +
                            groupLabel(effectiveGroups),
                        modifier = Modifier.testTag("lexeme_detail_groups"),
                    )
                    if (word.learnerCreated) {
                        Text(
                            text = "自建词条",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("lexeme_detail_learner_created"),
                        )
                    }
                    word.recallCue?.takeIf { it.isNotBlank() }?.let { cue ->
                        Text(
                            text = "区分提示：$cue",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("lexeme_detail_recall_cue"),
                        )
                    }
                    senseCreatedNotice?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("lexeme_sense_created_notice"),
                        )
                    }
                }
                item(key = "lexeme_summary") {
                    LexemeDetailSummaryCard(
                        language = word.language,
                        resolved = resolved,
                    )
                }
                if (pronunciationFlagRepository != null) {
                    item(key = "lexeme_pronunciation_flag") {
                        val flagReading = resolved.pronunciation.value
                            ?.takeIf { !resolved.pronunciation.isMissing }
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        PronunciationFlagDetailRow(
                            owner = lexemePronunciationOwner(
                                lexemeId = id,
                                language = word.language,
                                normalizedForm = word.normalizedForm,
                                reading = flagReading,
                            ),
                            headword = word.displayForm.ifBlank { word.normalizedForm },
                            reading = flagReading,
                            repository = pronunciationFlagRepository,
                        )
                    }
                }
                item(key = "lexeme_alternatives") {
                    val senseHeadword = word.displayForm.ifBlank { word.normalizedForm }
                    LexemeAlternativesCard(
                        language = word.language,
                        builtInMeaning = word.baseMeaning,
                        builtInIpa = word.ipa,
                        builtInReading = word.reading,
                        builtInPartOfSpeech = word.partOfSpeech,
                        content = content,
                        imported = importedFields,
                        learnerCreated = word.learnerCreated,
                        onCreateFromSense = if (lexemeLibraryRepository != null &&
                            !word.learnerCreated
                        ) {
                            { option ->
                                sensePrefillState.value = option.prefill(
                                    language = word.language,
                                    headword = senseHeadword,
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
                val detail = studyDetail
                if (studyRepository != null && detail != null) {
                    item(key = "lexeme_study_preferences") {
                        LexemeStudyControls(
                            detail = detail,
                            preferenceError = preferenceError,
                            canEditFamiliarity = actions != null,
                            onSelectPreference = selectPreference,
                            onSelectFamiliarity = { familiarity ->
                                actions?.setFamiliarity(id, familiarity)
                            },
                        )
                    }
                }
                if (actions != null) {
                    item(key = "lexeme_actions") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            IconButton(
                                onClick = { showCorrectionEditor = true },
                                modifier = Modifier
                                    .testTag("lexeme_detail_edit")
                                    .semantics { contentDescription = "编辑纠正释义与读音" },
                            ) {
                                Text("✎", style = MaterialTheme.typography.titleLarge)
                            }
                            TextButton(
                                onClick = { showCorrectionEditor = true },
                                modifier = Modifier.testTag("lexeme_detail_correct"),
                            ) {
                                Text("纠正释义与读音")
                            }
                        }
                    }
                }
                val rows = examples
                if (rows != null) {
                    item(key = "lexeme_contexts_header") {
                        Text("歌词语境（${rows.size} 处）", style = MaterialTheme.typography.titleMedium)
                        if (rows.isEmpty()) Text("暂无歌词语境。当前歌词版本中没有这个词，学习记录已保留。")
                    }
                    items(rows, key = { "lexeme_context_${it.occurrenceId}" }) { example ->
                        ExampleCard(
                            example = example,
                            media = media,
                            playback = playback,
                            focused = example.occurrenceId == focusedOccurrenceId,
                            onPreview = { previewLine = example.lyricLineId },
                        ) {
                            if (lyrics != null) selected = example.occurrenceId
                        }
                    }
                }
            }
            if (showDeletion && lexemeDeletionRepository != null) {
                LexemeDeletionDialog(
                    lexemeId = id,
                    source = lexemeDeletionRepository,
                    lexemeLibraryRepository = lexemeLibraryRepository,
                    onDismiss = { showDeletion = false },
                    onDeleted = {
                        showDeletion = false
                        close()
                    },
                )
            }
            if (showCorrectionEditor && actions != null) {
                Dialog(onDismissRequest = { showCorrectionEditor = false }) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 560.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "纠正释义与读音",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                TextButton(
                                    onClick = { showCorrectionEditor = false },
                                    modifier = Modifier.testTag("lexeme_correction_close"),
                                ) { Text("关闭") }
                            }
                            LexemeUserContentEditor(
                                lexemeId = id,
                                content = content,
                                actions = actions,
                                language = word.language,
                                onDismiss = { showCorrectionEditor = false },
                                learnerCreated = word.learnerCreated,
                                recallCue = word.recallCue,
                            )
                        }
                    }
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
                onPersonalAudioAttached = onPersonalAudioAttached,
                playback = playback,
            )
        }
        val pendingSensePrefill = sensePrefillState.value
        if (pendingSensePrefill != null && lexemeLibraryRepository != null) {
            NewLexemeDialog(
                initialLanguage = pendingSensePrefill.language,
                prefill = pendingSensePrefill,
                repository = lexemeLibraryRepository,
                onCancel = { sensePrefillState.value = null },
                onCreated = { created ->
                    sensePrefillState.value = null
                    senseCreatedNotice = lexemeCreationNotice(created)
                    onOpenLexeme?.invoke(created.lexemeId)
                },
            )
        }
        }
        }
    }
}

/**
 * Ticket 07: read-only detail for an imported dictionary head that has no
 * learning record (dictionary-only). It resolves effective fields from the
 * ordered imported senses and shows every alternative with its source, but
 * omits editing, preference and review controls per spec 03.
 */
@Composable
internal fun LexemeLookup(
    language: String,
    normalizedForm: String,
    displayForm: String,
    dao: LexemeDao,
    onBack: () -> Unit,
    /** Ticket 06: explicit creation from a dictionary sense; null keeps the list read-only. */
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
    /** Ticket 06: opens the saved detail of the newly created lexeme. */
    onOpenLexeme: ((Long) -> Unit)? = null,
    lexemePronunciation: LexemePronunciation? = null,
    pronunciationFlagRepository: PronunciationFlagRepository? = null,
    onOpenPronunciationLibrary: ((String) -> Unit)? = null,
    onOpenPronunciationManagement: ((LexemePronunciationOwner, String) -> Unit)? = null,
    onOpenPersonalPronunciationImport: (LexemePronunciationOwner, String) -> Unit = { _, _ -> },
    onPersonalAudioAttached: () -> Unit = {},
) {
    val groups by remember(language, normalizedForm, dao) {
        dao.observeHeadwordGroups(language, normalizedForm)
    }.collectAsState(initial = emptyList())
    val importedFields by remember(language, normalizedForm, dao) {
        dao.observeImportedSenseRows(language, normalizedForm)
            .map { rows -> importedLexemeFields(rows) }
    }.collectAsState(initial = null)
    val builtIn = remember(language, normalizedForm) {
        builtInLexemeFields(language, normalizedForm)
    }
    val resolved = resolveLexemeFields(
        language = language,
        builtInMeaning = builtIn.meaning,
        builtInIpa = builtIn.ipa,
        builtInReading = builtIn.reading,
        builtInPartOfSpeech = builtIn.partOfSpeech,
        meaningOverride = null,
        ipaOverride = null,
        readingOverride = null,
        imported = importedFields,
    )
    var sensePrefill by remember(language, normalizedForm) {
        mutableStateOf<NewLexemePrefill?>(null)
    }
    var createdNotice by remember(language, normalizedForm) { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize()) {
            Surface(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.testTag("lexeme_detail_list"),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        TextButton(
                            onClick = onBack,
                            modifier = Modifier.testTag("lexeme_detail_back"),
                        ) { Text("返回") }
                        Text("词条详情", style = MaterialTheme.typography.titleMedium)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                displayForm,
                                style = MaterialTheme.typography.headlineLarge,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lexeme_detail_headword"),
                            )
                            val detailReading = resolved.pronunciation.value
                                ?.takeIf { !resolved.pronunciation.isMissing }
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                            if (lexemePronunciation != null) {
                                LexemeSpeakerControls(
                                    headword = displayForm,
                                    owner = lexemePronunciationOwner(
                                        lexemeId = 0L,
                                        language = language,
                                        normalizedForm = normalizedForm,
                                        reading = detailReading,
                                    ),
                                    tagSuffix = dictionaryPronunciationTagSuffix(
                                        language,
                                        normalizedForm,
                                    ),
                                    pronunciation = lexemePronunciation,
                                    pronunciationFlagRepository = pronunciationFlagRepository,
                                    onOpenPersonalPronunciationImport = onOpenPersonalPronunciationImport,
                                    onOpenPronunciationManagement = { owner, form ->
                                        onOpenPronunciationManagement?.invoke(owner, form)
                                    },
                                    onOpenPronunciationLibrary = { lang ->
                                        onOpenPronunciationLibrary?.invoke(lang)
                                    },
                                    showStatusLine = false,
                                    showDetailManagePronunciation = onOpenPronunciationManagement != null,
                                )
                            }
                        }
                        Text(
                            text = languageLabel(language) + " · " + groupLabel(groups),
                            modifier = Modifier.testTag("lexeme_detail_groups"),
                        )
                        Text(
                            text = "仅导入词典数据，没有学习记录；浏览只读，不提供纠正、偏好或复习操作。" +
                                "可从任一义项创建独立词条，只有显式保存才会写入学习记录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("lexeme_detail_dictionary_only"),
                        )
                        createdNotice?.let { notice ->
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("lexeme_sense_created_notice"),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.testTag("lexeme_detail_song_context"),
                        ) {
                            Text(
                                text = "♫",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.semantics { contentDescription = "歌曲" },
                            )
                            Text(
                                text = "无歌曲",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("lexeme_detail_song_count"),
                            )
                        }
                        Text(
                            text = "当前没有任何歌曲的当前歌词版本包含该词条，暂无歌词语境。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("lexeme_detail_no_context"),
                        )
                    }
                    item {
                        LexemeDetailSummaryCard(
                            language = language,
                            resolved = resolved,
                        )
                    }
                    if (pronunciationFlagRepository != null) {
                        item {
                            val flagReading = resolved.pronunciation.value
                                ?.takeIf { !resolved.pronunciation.isMissing }
                                ?.trim()
                                ?.takeIf { it.isNotEmpty() }
                            PronunciationFlagDetailRow(
                                owner = lexemePronunciationOwner(
                                    lexemeId = 0L,
                                    language = language,
                                    normalizedForm = normalizedForm,
                                    reading = flagReading,
                                ),
                                headword = displayForm,
                                reading = flagReading,
                                repository = pronunciationFlagRepository,
                            )
                        }
                    }
                    item {
                        LexemeAlternativesCard(
                            language = language,
                            builtInMeaning = builtIn.meaning,
                            builtInIpa = builtIn.ipa,
                            builtInReading = builtIn.reading,
                            builtInPartOfSpeech = builtIn.partOfSpeech,
                            content = null,
                            imported = importedFields,
                            onCreateFromSense = if (lexemeLibraryRepository != null) {
                                { option ->
                                    sensePrefill = option.prefill(
                                        language = language,
                                        headword = displayForm,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
            val pending = sensePrefill
            if (pending != null && lexemeLibraryRepository != null) {
                NewLexemeDialog(
                    initialLanguage = language,
                    prefill = pending,
                    repository = lexemeLibraryRepository,
                    onCancel = { sensePrefill = null },
                    onCreated = { created ->
                        sensePrefill = null
                        createdNotice = lexemeCreationNotice(created)
                        onOpenLexeme?.invoke(created.lexemeId)
                    },
                    onPersonalAudioAttached = onPersonalAudioAttached,
                )
            }
        }
    }
}

/** Effective pronunciation, part of speech and meaning card with provenance. */
@Composable
private fun LexemeStudyControls(
    detail: LexemeStudyDetail,
    preferenceError: String?,
    canEditFamiliarity: Boolean,
    onSelectPreference: (StudyPreference) -> Unit,
    onSelectFamiliarity: (Familiarity) -> Unit,
) {
    val explanation = detail.explanation
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_study_section"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("学习偏好", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StudyChoiceChip(
                    label = "跟随分组",
                    selected = detail.preference == StudyPreference.FOLLOW,
                    onClick = { onSelectPreference(StudyPreference.FOLLOW) },
                    modifier = Modifier.testTag("lexeme_preference_follow"),
                )
                StudyChoiceChip(
                    label = "强制学习",
                    selected = detail.preference == StudyPreference.FORCE,
                    onClick = { onSelectPreference(StudyPreference.FORCE) },
                    modifier = Modifier.testTag("lexeme_preference_force"),
                )
                StudyChoiceChip(
                    label = "忽略",
                    selected = detail.preference == StudyPreference.IGNORE,
                    onClick = { onSelectPreference(StudyPreference.IGNORE) },
                    modifier = Modifier.testTag("lexeme_preference_ignore"),
                )
            }
            Text(
                text = explanation.preferenceReason,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("lexeme_preference_reason"),
            )
            if (preferenceError != null) {
                Text(
                    text = preferenceError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("lexeme_preference_error"),
                )
            }
            Text(
                text = "所属分组：" + explanation.groupBadgeText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_study_groups"),
            )
            Text("熟悉度", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                StudyChoiceChip(
                    label = "未知",
                    selected = detail.familiarity == Familiarity.UNKNOWN,
                    onClick = { onSelectFamiliarity(Familiarity.UNKNOWN) },
                    enabled = canEditFamiliarity,
                    modifier = Modifier.testTag("lexeme_study_familiarity_unknown"),
                )
                StudyChoiceChip(
                    label = "学习中",
                    selected = detail.familiarity == Familiarity.LEARNING,
                    onClick = { onSelectFamiliarity(Familiarity.LEARNING) },
                    enabled = canEditFamiliarity,
                    modifier = Modifier.testTag("lexeme_study_familiarity_learning"),
                )
                StudyChoiceChip(
                    label = "已掌握",
                    selected = detail.familiarity == Familiarity.KNOWN,
                    onClick = { onSelectFamiliarity(Familiarity.KNOWN) },
                    enabled = canEditFamiliarity,
                    modifier = Modifier.testTag("lexeme_study_familiarity_known"),
                )
            }
            Text(
                text = explanation.masteryReason,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("lexeme_mastery_reason"),
            )
            Text(
                text = "隐藏设置独立于学习偏好与熟悉度：隐藏只影响歌曲列表的显示，" +
                    "不改变学习范围、复习或掌握度。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("lexeme_study_hidden_note"),
            )
        }
    }
}

@Composable
private fun LexemeDetailSummaryCard(
    language: String,
    resolved: ResolvedLexemeFields,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SelectableSurfaceText(
                text = detailFieldText(resolved.pronunciation, "暂无读音"),
                languageTag = language,
                textModifier = Modifier.testTag("lexeme_detail_pronunciation"),
                style = MaterialTheme.typography.bodyMedium,
            )
            resolved.partOfSpeech.value?.let { partOfSpeech ->
                SelectableSurfaceText(
                    text = "词性：$partOfSpeech" +
                        resolved.partOfSpeech.origin.label
                            ?.let { " · $it" }.orEmpty(),
                    languageTag = language,
                    textModifier = Modifier.testTag("lexeme_detail_part_of_speech"),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SelectableSurfaceText(
                text = detailFieldText(resolved.meaning, "暂无释义"),
                languageTag = language,
                textModifier = Modifier.testTag("lexeme_detail_meaning"),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * Ordered alternatives from built-in, learner corrections and imported senses.
 * Ticket 06: a non-created entry offers 创建独立词条 on each dictionary sense
 * (built-in and each imported sense in `senseOrder`); corrections and created
 * snapshots never offer it.
 */
@Composable
private fun LexemeAlternativesCard(
    language: String,
    builtInMeaning: String?,
    builtInIpa: String?,
    builtInReading: String?,
    builtInPartOfSpeech: String?,
    content: LexemeUserContent?,
    imported: ImportedLexemeFields?,
    learnerCreated: Boolean = false,
    onCreateFromSense: ((DictionarySenseOption) -> Unit)? = null,
) {
    val builtInSummary = alternativeSummary(
        language = language,
        partOfSpeech = builtInPartOfSpeech,
        meaning = builtInMeaning,
        ipa = builtInIpa,
        reading = builtInReading,
    )
    val correctionSummary = alternativeSummary(
        language = language,
        partOfSpeech = null,
        meaning = content?.meaningOverride,
        ipa = content?.ipaOverride,
        reading = content?.readingOverride,
    )
    val importedSenses = if (learnerCreated) emptyList() else imported?.senses.orEmpty()
    if (builtInSummary == null && correctionSummary == null && importedSenses.isEmpty()) return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lexeme_alternatives"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "全部释义与读音",
                style = MaterialTheme.typography.titleSmall,
            )
            builtInSummary?.let { summary ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SelectableSurfaceText(
                        text = (if (learnerCreated) "自建词条：" else "内置词典：") + summary,
                        languageTag = language,
                        textModifier = Modifier.testTag("lexeme_alternative_builtin"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!learnerCreated && onCreateFromSense != null) {
                        SenseCreateButton(
                            option = DictionarySenseOption(
                                source = LexemeSenseSource.BUILT_IN,
                                index = 0,
                                partOfSpeech = presentValue(builtInPartOfSpeech),
                                meaning = presentValue(builtInMeaning),
                                ipa = presentValue(builtInIpa),
                                reading = presentValue(builtInReading),
                            ),
                            onCreateFromSense = onCreateFromSense,
                            testTag = "lexeme_sense_create_builtin",
                        )
                    }
                }
            }
            correctionSummary?.let { summary ->
                SelectableSurfaceText(
                    text = "我的纠正：$summary",
                    languageTag = language,
                    textModifier = Modifier.testTag("lexeme_alternative_correction"),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            importedSenses.forEachIndexed { index, sense ->
                val summary = alternativeSummary(
                    language = language,
                    partOfSpeech = sense.partOfSpeech,
                    meaning = sense.meaning,
                    ipa = sense.ipa,
                    reading = sense.reading,
                ) ?: "（无内容）"
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SelectableSurfaceText(
                        text = "导入词典 · 释义 ${index + 1}：$summary",
                        languageTag = language,
                        textModifier = Modifier.testTag("lexeme_alternative_imported_$index"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (onCreateFromSense != null) {
                        SenseCreateButton(
                            option = DictionarySenseOption(
                                source = LexemeSenseSource.IMPORTED,
                                index = index,
                                partOfSpeech = sense.partOfSpeech,
                                meaning = sense.meaning,
                                ipa = sense.ipa,
                                reading = sense.reading,
                            ),
                            onCreateFromSense = onCreateFromSense,
                            testTag = "lexeme_sense_create_imported_$index",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SenseCreateButton(
    option: DictionarySenseOption,
    onCreateFromSense: (DictionarySenseOption) -> Unit,
    testTag: String,
) {
    val senseLabel = when (option.source) {
        LexemeSenseSource.BUILT_IN -> "内置词典释义"
        LexemeSenseSource.IMPORTED -> "导入词典释义 ${option.index + 1}"
    }
    TextButton(
        onClick = { onCreateFromSense(option) },
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        modifier = Modifier
            .testTag(testTag)
            .semantics { contentDescription = "从${senseLabel}创建独立词条" },
    ) {
        Text("创建独立词条")
    }
}

/** Shared confirmation text for a lexeme created explicitly from a sense. */
internal fun lexemeCreationNotice(created: LexemeCreationOutcome.Created): String {
    val preferenceLabel = when (created.preference) {
        StudyPreference.FORCE -> "强制学习"
        StudyPreference.IGNORE -> "忽略"
        StudyPreference.FOLLOW -> "跟随分组"
    }
    return buildString {
        append("已独立保存 · ")
        append(preferenceLabel)
        if (created.recognitionDefault == 1) append(" · 初始默认识别词条")
    }
}

private fun alternativeSummary(
    language: String,
    partOfSpeech: String?,
    meaning: String?,
    ipa: String?,
    reading: String?,
): String? {
    val parts = buildList {
        presentValue(partOfSpeech)?.let { add(it) }
        presentValue(meaning)?.let { add(it) }
        val pronunciation = if (language == "ja") {
            presentValue(reading)?.let { "读音（假名）：$it" }
        } else {
            presentValue(ipa)?.let { "IPA：$it" }
        }
        pronunciation?.let { add(it) }
    }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

private fun presentValue(value: String?): String? =
    value?.trim()?.takeIf { it.isNotEmpty() }

/** Effective field with its source, or the explicit missing label. */
private fun detailFieldText(field: ResolvedLexemeField, missingLabel: String): String =
    when {
        field.origin == FieldOrigin.MISSING || field.value == null -> missingLabel
        else -> "${field.value} · ${field.origin.label}"
    }

private fun languageLabel(language: String): String =
    if (language == "ja") "日语" else "英语"

private fun groupLabel(groups: List<String>): String =
    groups.filter { it.isNotBlank() }.joinToString("、").ifBlank { "暂无分组" }

@Composable
private fun ExampleCard(
    example: ReviewLexemeContext,
    media: TrackMediaSourceDataSource?,
    playback: PlaybackController?,
    focused: Boolean = false,
    onPreview: () -> Unit,
    open: () -> Unit,
) {
    val source = remember(example.trackId, media) {
        media?.observeMediaSource(example.trackId)
    }?.collectAsState(null)?.value
    val uri = source?.locator?.takeIf {
        it.isNotBlank() && !source.toMediaHealthDecision().isUnavailable
    }
    val playable = playback != null && uri != null &&
        example.lineStartMs >= 0 && example.lineEndMs > example.lineStartMs
    Card(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = open)
            .then(
                if (focused) {
                    Modifier.semantics { contentDescription = "当前出现位置" }
                } else {
                    Modifier
                },
            )
            .testTag(
                if (focused) {
                    "lexeme_context_focused_${example.occurrenceId}"
                } else {
                    "lexeme_context_${example.occurrenceId}"
                },
            ),
        colors = if (focused) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
            )
        } else {
            CardDefaults.cardColors()
        },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("${example.trackTitle ?: "未命名歌曲"} · ${formatLyricTime(example.lineStartMs)} · 第 ${example.utf16Start + 1} 字")
            val exampleHighlight = MaterialTheme.colorScheme.primaryContainer
            val exampleLine = remember(
                example.lineText,
                example.utf16Start,
                example.utf16End,
                exampleHighlight,
            ) {
                buildHighlightedLine(
                    example.lineText,
                    listOf(LexemeHighlightSpan(example.utf16Start, example.utf16End)),
                    SpanStyle(background = exampleHighlight),
                )
            }
            val exampleRecognized = remember(example) {
                listOf(
                    RecognizedSelectionSpan(
                        lexemeId = example.lexemeId,
                        occurrenceId = example.occurrenceId,
                        surface = example.surface,
                        utf16Start = example.utf16Start,
                        utf16End = example.utf16End,
                        headword = example.normalizedForm.takeIf { it.isNotBlank() }
                            ?: example.displayForm,
                        reading = effectiveReading(
                            example.languageTag,
                            example.reading,
                            example.ipa,
                        ),
                    ),
                )
            }
            if (example.lineText.isBlank()) {
                Text(exampleLine)
            } else {
                SelectableSurfaceText(
                    text = exampleLine,
                    languageTag = example.languageTag,
                    recognized = exampleRecognized,
                    textModifier = Modifier.testTag("lexeme_context_line_${example.occurrenceId}"),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (example.provenance == LexemeProvenance.GENERATED.storageKey) {
                example.contextualMeaning?.let { meaning ->
                    SelectableSurfaceText(
                        text = "本句释义 · $meaning",
                        languageTag = example.languageTag,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            TextButton(
                enabled = playable,
                onClick = {
                    onPreview()
                    if (uri != null) playback?.previewLine(
                        example.trackId, uri, example.lyricLineId,
                        example.lineStartMs, example.lineEndMs, false,
                    )
                },
            ) { Text(if (playable) "试听" else "音频或时间范围不可用") }
        }
    }
}
