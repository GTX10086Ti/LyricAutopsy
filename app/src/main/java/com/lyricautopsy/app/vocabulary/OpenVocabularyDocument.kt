package com.lyricautopsy.app.vocabulary

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import com.lyricautopsy.app.fileimport.SystemPickerLookup

/** MIME types offered for CSV/TSV vocabulary selection. */
object VocabularyMimeTypes {
    val ACCEPTED: List<String> = listOf(
        "text/csv",
        "text/tab-separated-values",
        "text/plain",
        "application/csv",
        "application/vnd.ms-excel",
        "application/octet-stream",
    )
}

/** SAF read-only selection result; content is read during the read grant. */
data class VocabularySelectionResult(
    val uriString: String,
    val intentFlags: Int,
)

class OpenVocabularyDocument : ActivityResultContract<Unit, VocabularySelectionResult?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            putExtra(Intent.EXTRA_MIME_TYPES, VocabularyMimeTypes.ACCEPTED.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): VocabularySelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return VocabularySelectionResult(uri.toString(), intent.flags)
    }
}

/**
 * Openable Get Content contract for the other-app vocabulary route. The result
 * is read while the temporary read grant lasts; only the text stays in memory.
 */
class GetContentVocabularyDocument : ActivityResultContract<Unit, VocabularySelectionResult?>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        val target = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/*"
            putExtra(Intent.EXTRA_MIME_TYPES, VocabularyMimeTypes.ACCEPTED.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(target, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val systemPicker = SystemPickerLookup.components(context, "text/*")
        if (systemPicker.isNotEmpty()) {
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, systemPicker.toTypedArray())
        }
        return chooser
    }

    override fun parseResult(resultCode: Int, intent: Intent?): VocabularySelectionResult? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return VocabularySelectionResult(uri.toString(), intent.flags)
    }
}

/** Registers, launches and unregisters a vocabulary picker; false on launch failure. */
internal fun launchVocabularyDocumentPicker(
    registry: ActivityResultRegistry,
    key: String,
    useSystemPicker: Boolean,
    handler: Handler,
    onResult: (VocabularySelectionResult?) -> Unit,
): Boolean {
    var launcher: ActivityResultLauncher<Unit>? = null
    return try {
        val contract: ActivityResultContract<Unit, VocabularySelectionResult?> =
            if (useSystemPicker) OpenVocabularyDocument() else GetContentVocabularyDocument()
        launcher = registry.register(key, contract) { result ->
            onResult(result)
            launcher?.let { registered -> handler.post { registered.unregister() } }
        }
        launcher.launch(Unit)
        true
    } catch (_: RuntimeException) {
        runCatching { launcher?.unregister() }
        false
    }
}
