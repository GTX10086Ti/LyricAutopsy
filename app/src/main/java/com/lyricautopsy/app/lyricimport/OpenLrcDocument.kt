package com.lyricautopsy.app.lyricimport

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

/** MIME types offered for LRC selection; generic provider labels stay openable. */
object LrcMimeTypes {
    val ACCEPTED: List<String> = listOf(
        "text/plain",
        "text/x-lrc",
        "application/x-lrc",
        "application/lrc",
        "application/octet-stream",
    )
}

/**
 * SAF read-only OpenDocument contract for LRC files. No persistable grant is
 * requested: lyrics are read once and only the parsed preview is kept in memory.
 */
data class LrcSelectionResult(
    val uriString: String,
    val intentFlags: Int,
)

class OpenLrcDocument : ActivityResultContract<Unit, LrcSelectionResult?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            putExtra(Intent.EXTRA_MIME_TYPES, LrcMimeTypes.ACCEPTED.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): LrcSelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return LrcSelectionResult(uri.toString(), intent.flags)
    }
}

/**
 * Openable Get Content contract for the other-app LRC route. The result is read
 * while the temporary read grant lasts; only the decoded preview stays in memory.
 */
class GetContentLrcDocument : ActivityResultContract<Unit, LrcSelectionResult?>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        val target = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            putExtra(Intent.EXTRA_MIME_TYPES, LrcMimeTypes.ACCEPTED.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val systemPicker = com.lyricautopsy.app.fileimport.SystemPickerLookup
            .components(context, "text/*")
        if (systemPicker.isNotEmpty()) {
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, systemPicker.toTypedArray())
        }
        return chooser
    }

    override fun parseResult(resultCode: Int, intent: Intent?): LrcSelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return LrcSelectionResult(uri.toString(), intent.flags)
    }
}
