package com.lyricautopsy.app.library

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * Ticket 14 seam: the only output of the external annotation screen. Tests can
 * replace it with an in-memory recorder; production uses the platform clipboard.
 * There is no network path and no file path in the copied text.
 */
fun interface ExternalPromptClipboard {
    fun copyPrompt(text: String)
}

internal class AndroidExternalPromptClipboard(context: Context) : ExternalPromptClipboard {
    private val clipboard = context.applicationContext
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    override fun copyPrompt(text: String) {
        clipboard.setPrimaryClip(
            ClipData.newPlainText("LyricAutopsy 外部标注提示词", text),
        )
    }
}
