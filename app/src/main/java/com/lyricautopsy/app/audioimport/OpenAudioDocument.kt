package com.lyricautopsy.app.audioimport

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

/** SAF OpenDocument contract that preserves grant flags needed for persistence checks. */
data class AudioSelectionResult(
    val uriString: String,
    val intentFlags: Int,
)

class OpenAudioDocument : ActivityResultContract<Array<String>, AudioSelectionResult?>() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_MIME_TYPES, input)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): AudioSelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return AudioSelectionResult(uri.toString(), intent.flags)
    }
}

/**
 * Openable Get Content contract for the other-app audio route. The result's
 * grant flags decide persistable vs temporary access; audio is never copied.
 */
class GetContentAudioDocument : ActivityResultContract<Array<String>, AudioSelectionResult?>() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val target = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_MIME_TYPES, input)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val systemPicker = com.lyricautopsy.app.fileimport.SystemPickerLookup
            .components(context, "audio/*")
        if (systemPicker.isNotEmpty()) {
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, systemPicker.toTypedArray())
        }
        return chooser
    }

    override fun parseResult(resultCode: Int, intent: Intent?): AudioSelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return AudioSelectionResult(uri.toString(), intent.flags)
    }
}
