package com.lyricautopsy.app

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lyricautopsy.app.data.VocabularyDao
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyGroupSummary
import kotlinx.coroutines.launch
import java.util.Locale

private val englishPresets = listOf("IELTS", "CET-4", "CET-6", "TOEFL")
private val japanesePresets = listOf("N5", "N4", "N3", "N2", "N1")

@Composable
internal fun VocabularyManagementScreen(dao: VocabularyDao?, onBack: () -> Unit) {
    var language by rememberSaveable { mutableStateOf("en") }
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("词库管理", style = MaterialTheme.typography.titleLarge)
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
                if (dao == null) {
                    CircularProgressIndicator()
                } else {
                    key(dao, language) { VocabularyCatalog(dao, language) }
                }
            }
        }
    }
}

@Composable
private fun VocabularyCatalog(dao: VocabularyDao, language: String) {
    val groups by remember { dao.observeGroups(language) }.collectAsState(initial = emptyList())
    val entries by remember { dao.observeEntryCount(language) }.collectAsState(initial = 0)
    val selectedScope by remember { dao.observeSelectedScope(language) }.collectAsState(initial = false)
    val presets = if (language == "en") englishPresets else japanesePresets
    val presetNames = remember { presets.associateBy { it.lowercase(Locale.ROOT) } }
    val byKey = remember(groups) { groups.associateBy { it.groupKey } }
    var showCreate by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (entries == 0) "词典为空" else "词典词头：$entries")
        val scope = if (selectedScope) "已选分组（${groups.count { it.selected }}）" else "全部词条"
        Text("范围：$scope · 分组成员：${groups.sumOf { it.memberCount }}")
        Text("考试分组", style = MaterialTheme.typography.titleMedium)
        presetNames.forEach { (key, name) -> GroupRow(name, byKey[key]) }
        Text("自定义分组", style = MaterialTheme.typography.titleMedium)
        groups.forEach { group ->
            if (group.groupKey !in presetNames) GroupRow(group.displayName, group)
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
}

@Composable
private fun GroupRow(name: String, group: VocabularyGroupSummary?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("$name · ${group?.memberCount ?: 0} 词", Modifier.weight(1f))
        if (group?.selected == true) Text("已选", color = MaterialTheme.colorScheme.primary)
    }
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
        val display = name.trim().replace(Regex("[\\s\\p{Z}]+"), " ")
        val key = display.lowercase(Locale.ROOT)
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
