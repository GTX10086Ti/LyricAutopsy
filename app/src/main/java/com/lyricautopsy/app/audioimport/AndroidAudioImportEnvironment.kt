package com.lyricautopsy.app.audioimport

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Performs the real SAF/ContentResolver work for the import draft. */
class AndroidAudioImportEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioImportEnvironment {
    override fun resolveDisplayName(uriString: String): String {
        val uri = Uri.parse(uriString)
        val cursor = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )
        return cursor?.use { result ->
            val column = result.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && result.moveToFirst()) {
                result.getString(column).takeIf { it.isNotBlank() }
            } else {
                null
            }
        } ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "未知文件名"
    }

    override fun persistReadPermission(uriString: String) {
        context.contentResolver.takePersistableUriPermission(
            Uri.parse(uriString),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }

    override fun hasPersistedReadPermission(uriString: String): Boolean {
        val uri = Uri.parse(uriString)
        return context.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isReadPermission
        }
    }
}
