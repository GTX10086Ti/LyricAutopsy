package com.lyricautopsy.app.pronunciation

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContract
import com.lyricautopsy.app.audioimport.AudioImportMimeTypes
import com.lyricautopsy.app.audioimport.AudioSelectionResult

/**
 * Ticket 21: pick one or many decodable personal audio files. Cancellation returns
 * null without touching managed storage.
 */
class OpenPersonalAudioDocuments : ActivityResultContract<Unit, List<AudioSelectionResult>>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "audio/*"
            putExtra(Intent.EXTRA_MIME_TYPES, AudioImportMimeTypes.ACCEPTED.toTypedArray())
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): List<AudioSelectionResult> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        val clip = intent.clipData
        if (clip != null) {
            return buildList {
                for (index in 0 until clip.itemCount) {
                    val uri = clip.getItemAt(index).uri
                    add(AudioSelectionResult(uri.toString(), intent.flags))
                }
            }
        }
        val uri = intent.data ?: return emptyList()
        return listOf(AudioSelectionResult(uri.toString(), intent.flags))
    }
}