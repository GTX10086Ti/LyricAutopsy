package com.lyricautopsy.app

import android.database.sqlite.SQLiteException
import androidx.activity.result.ActivityResultRegistry
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.data.VocabularyDao
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyGroupSummary
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.ReextractionBatchScreen
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.LearningScopeRepository
import com.lyricautopsy.app.study.LearningScopeScreen
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.ui.SecondaryStudyButton
import com.lyricautopsy.app.vocabulary.VocabularyCombinedImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryRemoveOutcome
import com.lyricautopsy.app.vocabulary.VocabularyGroupClearOutcome
import com.lyricautopsy.app.vocabulary.VocabularyGroupPolicy
import com.lyricautopsy.app.vocabulary.VocabularyImportInteractor
import com.lyricautopsy.app.vocabulary.VocabularyImportScreen
import com.lyricautopsy.app.vocabulary.VocabularyMembershipRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val englishPresets = VocabularyGroupPolicy.englishPresets
private val japanesePresets = VocabularyGroupPolicy.japanesePresets

@Composable
internal fun VocabularyManagementScreen(
    dao: VocabularyDao?,
    onBack: () -> Unit,
    vocabularyImportInteractor: VocabularyImportInteractor? = null,
    /** Ticket 06: dictionary-only plan/apply seam; null keeps confirmation disabled. */
    dictionaryImportRepository: VocabularyDictionaryImportRepository? = null,
    /** Ticket 08: membership-only plan/apply and clear seam; null hides clear actions. */
    membershipRepository: VocabularyMembershipRepository? = null,
    /** Ticket 09: combined dictionary + membership plan/apply seam; null keeps combined confirmation disabled. */
    combinedImportRepository: VocabularyCombinedImportRepository? = null,
    importRoutePreferencesStore: ImportRoutePreferencesStore? = null,
    pickerRouteResolver: PickerRouteResolver? = null,
    vocabularyRegistryProvider: (() -> ActivityResultRegistry?)? = null,
    /** Ticket 13: opens the shared learning-scope editor for the current language. */
    scopeRepository: LearningScopeRepository? = null,
    /** Ticket 20: multi-Song re-extraction preview and confirmation seam. */
    reextractionPreviewSource: ReextractionPreviewSource? = null,
    /** Ticket 11: local import route from 发音库 opens this language directly. */
    initialLanguage: String = "en",
    /** Ticket 11: local import route from 发音库 starts on the import preview. */
    startWithImport: Boolean = false,
    /** Ticket 04: explicit creation write seam; null hides 新建词条. */
    lexemeLibraryRepository: LexemeLibraryRepository? = null,
    /** Ticket 04: opens the saved detail of a newly created lexeme. */
    onOpenLexeme: ((Long) -> Unit)? = null,
    onPersonalAudioAttached: () -> Unit = {},
) {
    var language by rememberSaveable { mutableStateOf(initialLanguage) }
    var importOpen by rememberSaveable { mutableStateOf(startWithImport) }
    var scopeLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    var reextractionOpen by rememberSaveable { mutableStateOf(false) }
    var reextractionNotice by remember { mutableStateOf<String?>(null) }
    var newLexemeOpen by rememberSaveable { mutableStateOf(false) }
    var newLexemeNotice by remember { mutableStateOf<String?>(null) }
    Dialog(
        onDismissRequest = {
            when {
                newLexemeOpen -> newLexemeOpen = false
                reextractionOpen -> reextractionOpen = false
                importOpen -> importOpen = false
                else -> onBack()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            val openScope = scopeLanguage
            val reextractionSource = reextractionPreviewSource
            val creationRepository = lexemeLibraryRepository
            if (newLexemeOpen && creationRepository != null) {
                NewLexemeForm(
                    initialLanguage = language,
                    repository = creationRepository,
                    onPersonalAudioAttached = onPersonalAudioAttached,
                    onCancel = { newLexemeOpen = false },
                    onCreated = { created ->
                        newLexemeOpen = false
                        val preferenceLabel = when (created.preference) {
                            StudyPreference.FORCE -> "强制学习"
                            StudyPreference.IGNORE -> "忽略"
                            StudyPreference.FOLLOW -> "跟随分组"
                        }
                        newLexemeNotice = buildString {
                            append("已独立保存 · ")
                            append(preferenceLabel)
                            if (created.recognitionDefault == 1) {
                                append(" · 初始默认识别词条")
                            }
                        }
                        onOpenLexeme?.invoke(created.lexemeId)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (reextractionOpen && reextractionSource != null) {
                ReextractionBatchScreen(
                    source = reextractionSource,
                    initialLanguage = language,
                    onBack = { reextractionOpen = false },
                    onApplied = { applied ->
                        reextractionNotice = appliedNotice(applied)
                        reextractionOpen = false
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (openScope != null && scopeRepository != null) {
                LearningScopeScreen(
                    repository = scopeRepository,
                    initialLanguage = openScope,
                    onBack = { scopeLanguage = null },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (importOpen) {
                val interactor = vocabularyImportInteractor
                if (interactor == null) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("导入预览", style = MaterialTheme.typography.titleLarge)
                        Text("无法打开导入预览：文件读取组件不可用。")
                        TextButton(
                            onClick = { importOpen = false },
                            modifier = Modifier.testTag("vocabulary_import_unavailable_back"),
                        ) { Text("返回") }
                    }
                } else {
                    VocabularyImportScreen(
                        interactor = interactor,
                        dictionaryImportRepository = dictionaryImportRepository,
                        membershipImportRepository = membershipRepository,
                        combinedImportRepository = combinedImportRepository,
                        initialLanguage = if (language == "ja") {
                            SupportedLanguage.JAPANESE
                        } else {
                            SupportedLanguage.ENGLISH
                        },
                        onBack = { importOpen = false },
                        importRoutePreferencesStore = importRoutePreferencesStore,
                        pickerRouteResolver = pickerRouteResolver,
                        registryProvider = vocabularyRegistryProvider,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                Column(Modifier.fillMaxSize().padding(20.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "词库管理",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onBack, modifier = Modifier.testTag("vocabulary_back")) {
                            Text("返回")
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = language == "en",
                            onClick = { language = "en" },
                            label = { Text("英语") },
                            modifier = Modifier.testTag("vocabulary_english"),
                        )
                        FilterChip(
                            selected = language == "ja",
                            onClick = { language = "ja" },
                            label = { Text("日语") },
                            modifier = Modifier.testTag("vocabulary_japanese"),
                        )
                    }
                    if (creationRepository != null) {
                        SecondaryStudyButton(
                            onClick = {
                                newLexemeNotice = null
                                newLexemeOpen = true
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_new_lexeme"),
                        ) { Text("新建词条") }
                    }
                    SecondaryStudyButton(
                        onClick = { importOpen = true },
                        enabled = vocabularyImportInteractor != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_vocabulary_import"),
                    ) { Text("预览导入") }
                    if (scopeRepository != null) {
                        SecondaryStudyButton(
                            onClick = { scopeLanguage = language },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_learning_scope"),
                        ) { Text("学习范围") }
                    }
                    SecondaryStudyButton(
                        onClick = {
                            reextractionNotice = null
                            reextractionOpen = true
                        },
                        enabled = reextractionPreviewSource != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_reextraction_batch"),
                    ) { Text("重新提取词条") }
                    reextractionNotice?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("reextraction_notice"),
                        )
                    }
                    newLexemeNotice?.let { notice ->
                        Text(
                            text = notice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("new_lexeme_notice"),
                        )
                    }
                    if (dao == null) {
                        CircularProgressIndicator()
                    } else {
                        key(dao, language) {
                            VocabularyCatalog(
                                dao = dao,
                                language = language,
                                membershipRepository = membershipRepository,
                                dictionaryImportRepository = dictionaryImportRepository,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VocabularyCatalog(
    dao: VocabularyDao,
    language: String,
    membershipRepository: VocabularyMembershipRepository?,
    dictionaryImportRepository: VocabularyDictionaryImportRepository?,
) {
    val groups by remember { dao.observeGroups(language) }.collectAsState(initial = emptyList())
    val entries by remember { dao.observeEntryCount(language) }.collectAsState(initial = 0)
    val selectedScope by remember { dao.observeSelectedScope(language) }.collectAsState(initial = false)
    val presets = if (language == "en") englishPresets else japanesePresets
    val presetNames = remember { presets.associateBy { VocabularyGroupPolicy.normalizeKey(it) } }
    val byKey = remember(groups) { groups.associateBy { it.groupKey } }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var clearingGroup by remember { mutableStateOf<VocabularyGroupSummary?>(null) }
    var clearNotice by remember { mutableStateOf<String?>(null) }
    var removingDictionary by remember { mutableStateOf(false) }
    var removeNotice by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (entries == 0) "词典为空" else "词典词头：$entries",
                modifier = Modifier.weight(1f),
            )
            if (dictionaryImportRepository != null && entries > 0) {
                TextButton(
                    onClick = {
                        removeNotice = null
                        removingDictionary = true
                    },
                    modifier = Modifier.testTag("remove_dictionary"),
                ) { Text("移除") }
            }
        }
        val scope = if (selectedScope) "已选分组（${groups.count { it.selected }}）" else "全部词条"
        Text("范围：$scope · 分组成员：${groups.sumOf { it.memberCount }}")
        removeNotice?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("vocabulary_remove_notice"),
            )
        }
        clearNotice?.let { notice ->
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("vocabulary_clear_notice"),
            )
        }
        Text("考试分组", style = MaterialTheme.typography.titleMedium)
        presetNames.forEach { (key, name) ->
            val group = byKey[key]
            GroupRow(
                name = name,
                group = group,
                canClear = membershipRepository != null && group != null,
                onClear = { group?.let { clearingGroup = it } },
            )
        }
        Text("自定义分组", style = MaterialTheme.typography.titleMedium)
        groups.forEach { group ->
            if (group.groupKey !in presetNames) {
                GroupRow(
                    name = group.displayName,
                    group = group,
                    canClear = membershipRepository != null,
                    onClear = { clearingGroup = group },
                )
            }
        }
        Button(
            onClick = { showCreate = true },
            modifier = Modifier.testTag("create_vocabulary_group"),
        ) {
            Text("新建分组")
        }
    }
    if (showCreate) {
        CreateGroupDialog(dao, language, presetNames.keys) { showCreate = false }
    }
    clearingGroup?.let { group ->
        val repository = membershipRepository
        if (repository != null) {
            ClearGroupDialog(
                group = group,
                language = language,
                repository = repository,
                onDismiss = { clearingGroup = null },
                onCleared = { removed ->
                    clearNotice = "已清空「${group.displayName}」的 $removed 个成员"
                    clearingGroup = null
                },
            )
        }
    }
    if (removingDictionary) {
        val repository = dictionaryImportRepository
        if (repository != null) {
            RemoveDictionaryDialog(
                language = language,
                entryCount = entries,
                repository = repository,
                onDismiss = { removingDictionary = false },
                onRemoved = { removed ->
                    removeNotice = "已移除${languageDisplayName(language)}导入词典（${removed.removedEntries} 个词头）；其他数据保持不变"
                    removingDictionary = false
                },
            )
        }
    }
}

private fun languageDisplayName(language: String): String =
    if (language == "en") "英语" else "日语"

private fun appliedNotice(applied: ReextractionApplyOutcome.Applied): String =
    "已应用重新提取：${applied.songCount} 首歌曲，${applied.changeCount} 处更改；" +
        "未更改的歌词、练习片段与学习记录保持原样。"

@Composable
private fun RemoveDictionaryDialog(
    language: String,
    entryCount: Int,
    repository: VocabularyDictionaryImportRepository,
    onDismiss: () -> Unit,
    onRemoved: (VocabularyDictionaryRemoveOutcome.Removed) -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val languageName = languageDisplayName(language)

    fun remove() {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { repository.remove(language) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                VocabularyDictionaryRemoveOutcome.Failed(
                    "移除词典失败，未修改任何内容：${
                        exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    }",
                )
            }
            when (outcome) {
                is VocabularyDictionaryRemoveOutcome.Removed -> onRemoved(outcome)
                is VocabularyDictionaryRemoveOutcome.Failed -> {
                    error = outcome.reason.ifBlank { "移除词典失败，未修改任何内容。" }
                    saving = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        modifier = Modifier.testTag("remove_dictionary_dialog"),
        title = { Text("移除导入词典") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "确认移除${languageName}导入词典的 $entryCount 个词头？",
                    modifier = Modifier.testTag("remove_dictionary_dialog_name"),
                )
                Text(
                    text = "移除后将失去${languageName}的导入查词数据和后续识别候选；内置词典、所有分组成员、其他语言，以及已有的歌词位置、练习片段、纠正、笔记、标签、学习偏好、评分和复习计划都会保留。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("remove_dictionary_consequences"),
                )
                error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("remove_dictionary_error"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { remove() },
                enabled = !saving,
                modifier = Modifier.testTag("remove_dictionary_confirm"),
            ) { Text(if (saving) "正在移除…" else "确认移除") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !saving,
                modifier = Modifier.testTag("remove_dictionary_cancel"),
            ) { Text("取消") }
        },
    )
}

@Composable
private fun GroupRow(
    name: String,
    group: VocabularyGroupSummary?,
    canClear: Boolean = false,
    onClear: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$name · ${group?.memberCount ?: 0} 词", Modifier.weight(1f))
        if (group?.selected == true) Text("已选", color = MaterialTheme.colorScheme.primary)
        if (canClear && group != null) {
            TextButton(
                onClick = onClear,
                modifier = Modifier
                    .testTag("clear_group_${group.groupKey}")
                    .semantics { contentDescription = "清空分组 $name" },
            ) { Text("清空分组") }
        }
    }
}

@Composable
private fun ClearGroupDialog(
    group: VocabularyGroupSummary,
    language: String,
    repository: VocabularyMembershipRepository,
    onDismiss: () -> Unit,
    onCleared: (Int) -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun clear() {
        if (saving) return
        saving = true
        error = null
        scope.launch {
            val outcome = try {
                withContext(Dispatchers.IO) { repository.clearGroup(language, group.groupKey) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                VocabularyGroupClearOutcome.Failed(
                    "清空分组失败，未修改任何成员：${
                        exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                    }",
                )
            }
            when (outcome) {
                is VocabularyGroupClearOutcome.Cleared -> onCleared(outcome.removedMembers)
                is VocabularyGroupClearOutcome.Failed -> {
                    error = outcome.reason.ifBlank { "清空分组失败，未修改任何成员。" }
                    saving = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        modifier = Modifier.testTag("clear_group_dialog"),
        title = { Text("清空分组") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "确认清空分组「${group.displayName}」的 ${group.memberCount} 个成员？",
                    modifier = Modifier.testTag("clear_group_dialog_name"),
                )
                Text(
                    text = "分组定义会保留；其他分组、词典词条、个人标签、笔记、评分和复习计划保持不变。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                error?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("clear_group_error"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { clear() },
                enabled = !saving,
                modifier = Modifier.testTag("clear_group_confirm"),
            ) { Text(if (saving) "正在清空…" else "确认清空") }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !saving,
                modifier = Modifier.testTag("clear_group_cancel"),
            ) { Text("取消") }
        },
    )
}

@Composable
private fun CreateGroupDialog(
    dao: VocabularyDao,
    language: String,
    presetKeys: Set<String>,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun create() {
        if (saving) return
        val display = VocabularyGroupPolicy.displayName(name)
        val key = VocabularyGroupPolicy.normalizeKey(name)
        when {
            display.isBlank() -> error = "请输入分组名称"
            key in presetKeys -> error = "已有同名分组"
            else -> {
                saving = true
                scope.launch {
                    try {
                        val id = dao.insertGroup(VocabularyGroupEntity(language, key, display))
                        if (id == -1L) error = "已有同名分组" else onDismiss()
                    } catch (_: SQLiteException) {
                        error = "分组创建失败，请重试"
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("新建自定义分组") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    enabled = !saving,
                    singleLine = true,
                    label = { Text("分组名称") },
                    isError = error != null,
                    modifier = Modifier.testTag("vocabulary_group_name"),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { create() }, enabled = !saving) { Text("创建") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") }
        },
    )
}
