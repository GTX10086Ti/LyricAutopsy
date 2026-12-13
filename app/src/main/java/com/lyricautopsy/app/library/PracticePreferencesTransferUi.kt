package com.lyricautopsy.app.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ticket 17: local SAF hand-off only. Export uses `CreateDocument`, import uses
 * `OpenDocument`; neither path asks for a storage permission nor contacts the
 * network. A cancelled picker or failed stream reports a reason and never
 * reaches the codec's apply seam.
 */
@Composable
internal fun rememberPracticePreferencesTransfer(): PracticePreferencesTransfer {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingImport by remember { mutableStateOf<((PracticePreferencesFileRead) -> Unit)?>(null) }
    var pendingExport by remember { mutableStateOf<((String?) -> Unit)?>(null) }
    // The document to write is captured here; the launcher callback itself only
    // receives the chosen URI.
    var encodedForExport by remember { mutableStateOf("") }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callback = pendingImport
        pendingImport = null
        if (uri == null) {
            callback?.invoke(PracticePreferencesFileRead.Cancelled)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val read = withContext(Dispatchers.IO) {
                try {
                    val stream = context.contentResolver.openInputStream(uri)
                        ?: error("无法打开所选文件")
                    PracticePreferencesFileRead.Text(stream.use(::readPracticePreferencesText))
                } catch (exception: Exception) {
                    PracticePreferencesFileRead.Unreadable(
                        "无法读取所选文件：${exception.message ?: "请重试"}",
                    )
                }
            }
            callback?.invoke(read)
        }
    }
    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(PRACTICE_PREFERENCES_MIME_TYPE),
    ) { uri ->
        val callback = pendingExport
        pendingExport = null
        if (uri == null) {
            callback?.invoke("已取消导出；偏好未改动。")
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                try {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    stream.use { it.write(encodedForExport.toByteArray(Charsets.UTF_8)) }
                    null
                } catch (exception: Exception) {
                    "无法导出设置：${exception.message ?: "请重试"}"
                }
            }
            callback?.invoke(failure)
        }
    }

    return remember(openLauncher, createLauncher) {
        PracticePreferencesTransfer(
            source = PracticePreferencesDocumentSource { callback ->
                pendingImport = callback
                openLauncher.launch(
                    arrayOf("application/json", "application/*+json", "text/plain"),
                )
            },
            destination = PracticePreferencesDocumentDestination { json, callback ->
                pendingExport = callback
                encodedForExport = json
                createLauncher.launch("listening-practice-settings.json")
            },
        )
    }
}
