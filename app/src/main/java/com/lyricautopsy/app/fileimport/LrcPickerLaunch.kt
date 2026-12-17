package com.lyricautopsy.app.fileimport

import android.os.Handler
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import com.lyricautopsy.app.lyricimport.GetContentLrcDocument
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.OpenLrcDocument

/** Registers, launches and unregisters an LRC picker, returning false on launch failure. */
internal fun launchLrcPicker(
    registry: ActivityResultRegistry,
    key: String,
    useSystemPicker: Boolean,
    handler: Handler,
    onResult: (LrcSelectionResult?) -> Unit,
): Boolean {
    var launcher: ActivityResultLauncher<Unit>? = null
    return try {
        val contract: ActivityResultContract<Unit, LrcSelectionResult?> =
            if (useSystemPicker) OpenLrcDocument() else GetContentLrcDocument()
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
