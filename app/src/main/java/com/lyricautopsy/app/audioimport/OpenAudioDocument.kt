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
