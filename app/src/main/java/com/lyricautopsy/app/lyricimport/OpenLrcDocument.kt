package com.lyricautopsy.app.lyricimport

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract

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
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "text/plain",
                    "text/x-lrc",
                    "application/x-lrc",
                    "application/lrc",
                    "application/octet-stream",
                ),
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): LrcSelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return LrcSelectionResult(uri.toString(), intent.flags)
    }
}
