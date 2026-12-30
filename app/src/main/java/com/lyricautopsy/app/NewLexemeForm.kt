package com.lyricautopsy.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.audioimport.AudioSelectionResult
import com.lyricautopsy.app.library.LexemeCreationOutcome
import com.lyricautopsy.app.library.LexemeCreationPolicy
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
import com.lyricautopsy.app.library.NewLexemePrefill
import com.lyricautopsy.app.library.NewLexemeValidation
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.OpenPersonalAudioDocuments
import com.lyricautopsy.app.pronunciation.PersonalAudioPreviewer
import com.lyricautopsy.app.pronunciation.PersonalAudioUriPreview
import com.lyricautopsy.app.ui.PrimaryStudyButton
import kotlinx.coroutines.launch

/**
 * Ticket 04 · Spec "Selection and creation" 2–3 · Storyboard A scene 3.
 *
 * The 新建词条 form. Only language and headword are required; meaning, part of
 * speech, the written reading (kana or IPA) and 区分提示 stay optional. 加入学习范围
 * is checked initially and maps to FORCE when checked, IGNORE when unchecked,
 * for this new entry alone. Cancelling writes nothing and consumes no UUID; an
 * explicit save always creates a fresh identity, even for an exact duplicate.
 */
@Composable
internal fun NewLexemeForm(
    initialLanguage: String,
    repository: LexemeLibraryRepository?,
    onCancel: () -> Unit,
    onCreated: (LexemeCreationOutcome.Created) -> Unit,
    modifier: Modifier = Modifier,
    /** Ticket 05: literal-selection prefill; null keeps management creation blank. */
    prefill: NewLexemePrefill? = null,
    /** Ticket 27: file chosen before opening the form (pending-request binding). */
    prefillPersonalAudio: NewLexemePersonalAudio? = null,
    resolveUriDisplayName: ((String) -> String)? = null,
    onPersonalAudioAttached: () -> Unit = {},
    /** Test seam for the SAF result; production leaves null and opens the document picker. */
    pickPersonalAudioResults: (() -> List<AudioSelectionResult>)? = null,
    audioPreviewer: PersonalAudioPreviewer? = null,
    playback: PlaybackController? = null,
) {
    val context = LocalContext.current
    val displayNameResolver = resolveUriDisplayName
        ?: remember(context) { { uri: String -> AndroidPronunciationPackEnvironment(context).resolveDisplayName(uri) } }
    val prefilledLanguage = prefill?.language?.let { SupportedLanguage.fromTag(it)?.tag }
        ?: SupportedLanguage.fromTag(initialLanguage)?.tag
        ?: ""
    // Ticket 06: distinct senses of one headword must reset every field, so the
    // remembered drafts key on all prefilled values, not only language/headword.
    val prefillLanguage = prefill?.language
    val prefillHeadword = prefill?.headword
    val prefillReading = prefill?.writtenReading
    val prefillMeaning = prefill?.meaning
    val prefillPartOfSpeech = prefill?.partOfSpeech
    val prefillRecallCue = prefill?.recallCue
    var language by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefilledLanguage) }
    var headword by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefill?.headword.orEmpty()) }
    var reading by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefill?.writtenReading.orEmpty()) }
    var meaning by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefill?.meaning.orEmpty()) }
    var partOfSpeech by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefill?.partOfSpeech.orEmpty()) }
    var recallCue by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(prefill?.recallCue.orEmpty()) }
    var includeInStudyScope by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
    ) { mutableStateOf(true) }
    var validation by remember { mutableStateOf(NewLexemeValidation()) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val prefillAudioUri = prefillPersonalAudio?.uriString
    val prefillAudioLabel = prefillPersonalAudio?.displayName
    var pendingAudioUri by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
        prefillAudioUri,
        prefillAudioLabel,
    ) { mutableStateOf(prefillAudioUri) }
    var pendingAudioLabel by rememberSaveable(
        prefillLanguage,
        prefillHeadword,
        prefillReading,
        prefillMeaning,
        prefillPartOfSpeech,
        prefillRecallCue,
        prefillAudioUri,
        prefillAudioLabel,
    ) { mutableStateOf(prefillAudioLabel) }
    var personalAudioStatus by remember { mutableStateOf<String?>(null) }
    var personalAudioPreviewing by remember { mutableStateOf(false) }
    val uriPreview: PersonalAudioPreviewer = remember(context, audioPreviewer, playback) {
        audioPreviewer ?: PersonalAudioUriPreview(context, playback)
    }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()

    fun stopPreview() {
        uriPreview.stop()
        personalAudioPreviewing = false
    }

    fun handlePickedAudio(results: List<AudioSelectionResult>) {
        val pick = results.firstOrNull() ?: return
        stopPreview()
        pendingAudioUri = pick.uriString
        pendingAudioLabel = displayNameResolver(pick.uriString)
        personalAudioStatus = null
        saveError = null
    }

    val audioPicker = rememberLauncherForActivityResult(OpenPersonalAudioDocuments()) { results ->
        handlePickedAudio(results)
    }

    DisposableEffect(uriPreview) {
        onDispose { uriPreview.stop() }
    }

    LaunchedEffect(saveError, personalAudioStatus) {
        if (saveError != null || personalAudioStatus != null) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    fun submit() {
        if (saving) return
        stopPreview()
        val draft = NewLexemeDraft(
            language = language,
            headword = headword,
            meaning = meaning,
            partOfSpeech = partOfSpeech,
            writtenReading = reading,
            recallCue = recallCue,
            includeInStudyScope = includeInStudyScope,
        )
        val local = LexemeCreationPolicy.validate(draft)
        if (!local.isValid) {
            validation = local
            saveError = null
            return
        }
        validation = NewLexemeValidation()
        saveError = null
        val target = repository
        if (target == null) {
            saveError = "保存词条功能不可用。"
            return
        }
        saving = true
        val personalAudio = pendingAudioUri?.let { uri ->
            NewLexemePersonalAudio(
                uriString = uri,
                displayName = pendingAudioLabel ?: displayNameResolver(uri),
            )
        }
        scope.launch {
            when (val outcome = target.create(draft, personalAudio)) {
                is LexemeCreationOutcome.Created -> {
                    stopPreview()
                    saving = false
                    if (outcome.personalAudioAttached) {
                        onPersonalAudioAttached()
                    }
                    onCreated(outcome)
                }
                is LexemeCreationOutcome.Invalid -> {
                    saving = false
                    validation = outcome.validation
                }
                is LexemeCreationOutcome.Failed -> {
                    saving = false
                    saveError = outcome.reason
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "新建词条",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        stopPreview()
                        onCancel()
                    },
                    enabled = !saving,
                    modifier = Modifier.testTag("new_lexeme_cancel"),
                ) { Text("取消") }
            }
            Text("语言", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = language == "ja",
                    onClick = {
                        language = if (language == "ja") "" else "ja"
                        validation = validation.copy(languageError = null)
                        saveError = null
                    },
                    enabled = !saving,
                    label = { Text("日语") },
                    modifier = Modifier.testTag("new_lexeme_language_ja"),
                )
                FilterChip(
                    selected = language == "en",
                    onClick = {
                        language = if (language == "en") "" else "en"
                        validation = validation.copy(languageError = null)
                        saveError = null
                    },
                    enabled = !saving,
                    label = { Text("英语") },
                    modifier = Modifier.testTag("new_lexeme_language_en"),
                )
            }
            validation.languageError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("new_lexeme_language_error"),
                )
            }
            OutlinedTextField(
                value = headword,
                onValueChange = {
                    headword = it
                    validation = validation.copy(headwordError = null)
                    saveError = null
                },
                enabled = !saving,
                singleLine = true,
                label = { Text("词头 *") },
                placeholder = { Text("必填") },
                isError = validation.headwordError != null,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("new_lexeme_headword"),
            )
            validation.headwordError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("new_lexeme_headword_error"),
                )
            }
            OutlinedTextField(
                value = reading,
                onValueChange = {
                    reading = it
                    saveError = null
                },
                enabled = !saving,
                singleLine = true,
                label = { Text("默认读音") },
                placeholder = { Text("可稍后补充") },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("new_lexeme_reading"),
            )
            OutlinedTextField(
                value = meaning,
                onValueChange = {
                    meaning = it
                    saveError = null
                },
                enabled = !saving,
                singleLine = true,
                label = { Text("释义") },
                placeholder = { Text("可稍后补充") },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("new_lexeme_meaning"),
            )
            OutlinedTextField(
                value = partOfSpeech,
                onValueChange = {
                    partOfSpeech = it
                    saveError = null
                },
                enabled = !saving,
                singleLine = true,
                label = { Text("词性") },
                placeholder = { Text("可稍后补充") },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("new_lexeme_part_of_speech"),
            )
            OutlinedTextField(
                value = recallCue,
                onValueChange = {
                    recallCue = it
                    saveError = null
                },
                enabled = !saving,
                singleLine = true,
                label = { Text("区分提示") },
                placeholder = { Text("仅用于区分同名词条") },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("new_lexeme_recall_cue"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(enabled = !saving) {
                        val injected = pickPersonalAudioResults
                        if (injected != null) handlePickedAudio(injected()) else audioPicker.launch(Unit)
                    }
                    .testTag("new_lexeme_pick_audio")
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (pendingAudioLabel != null) {
                            "已选 · ${pendingAudioLabel.orEmpty()}"
                        } else {
                            "选择发音文件"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "样例文件 · 可选",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (pendingAudioUri != null) {
                    TextButton(
                        onClick = {
                            if (personalAudioPreviewing) {
                                stopPreview()
                            } else {
                                val uri = pendingAudioUri ?: return@TextButton
                                stopPreview()
                                uriPreview.preview(
                                    uriString = uri,
                                    onSpeaking = { personalAudioPreviewing = true },
                                    onFinished = { personalAudioPreviewing = false },
                                    onFailed = { reason ->
                                        personalAudioPreviewing = false
                                        personalAudioStatus = reason
                                    },
                                )
                            }
                        },
                        enabled = !saving,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("new_lexeme_preview_audio"),
                    ) {
                        Text(
                            text = if (personalAudioPreviewing) "停止试听" else "试听",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    TextButton(
                        onClick = {
                            stopPreview()
                            pendingAudioUri = null
                            pendingAudioLabel = null
                            personalAudioStatus = null
                            saveError = null
                        },
                        enabled = !saving,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.testTag("new_lexeme_clear_audio"),
                    ) { Text("移除", maxLines = 1, softWrap = false) }
                }
            }
            personalAudioStatus?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("new_lexeme_audio_status"),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = includeInStudyScope,
                        enabled = !saving,
                        role = Role.Checkbox,
                        onValueChange = {
                            includeInStudyScope = it
                            saveError = null
                        },
                    )
                    .testTag("new_lexeme_join_scope"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = includeInStudyScope,
                    onCheckedChange = null,
                    enabled = !saving,
                )
                Text("加入学习范围", style = MaterialTheme.typography.bodyLarge)
            }
            Text(
                text = "同名词条将独立保存，互不覆盖。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            saveError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("new_lexeme_error"),
                )
            }
        }
        PrimaryStudyButton(
            onClick = { submit() },
            enabled = !saving,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("new_lexeme_save"),
        ) {
            Text(if (saving) "正在保存…" else "保存词条")
        }
    }
}

/**
 * Full-screen 新建词条 overlay shared by selection, dictionary-sense and
 * vocabulary-management creation. Cancelling only dismisses the overlay; the
 * repository is called on explicit save.
 */
@Composable
internal fun NewLexemeDialog(
    initialLanguage: String,
    prefill: NewLexemePrefill?,
    repository: LexemeLibraryRepository?,
    onCancel: () -> Unit,
    onCreated: (LexemeCreationOutcome.Created) -> Unit,
    prefillPersonalAudio: NewLexemePersonalAudio? = null,
    resolveUriDisplayName: ((String) -> String)? = null,
    onPersonalAudioAttached: () -> Unit = {},
    pickPersonalAudioResults: (() -> List<AudioSelectionResult>)? = null,
    audioPreviewer: PersonalAudioPreviewer? = null,
    playback: PlaybackController? = null,
) {
    Dialog(
        onDismissRequest = {
            onCancel()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize().padding(bottom = 24.dp)) {
            NewLexemeForm(
                initialLanguage = initialLanguage,
                prefill = prefill,
                repository = repository,
                onCancel = onCancel,
                onCreated = onCreated,
                prefillPersonalAudio = prefillPersonalAudio,
                resolveUriDisplayName = resolveUriDisplayName,
                onPersonalAudioAttached = onPersonalAudioAttached,
                pickPersonalAudioResults = pickPersonalAudioResults,
                audioPreviewer = audioPreviewer,
                playback = playback,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
