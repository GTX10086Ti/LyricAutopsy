package com.lyricautopsy.app.audioimport

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import javax.inject.Inject

/** Performs the real SAF/ContentResolver work for the import draft. */
class AndroidAudioImportEnvironment @Inject constructor(
    @ApplicationContext private val context: Context,
) : AudioImportEnvironment {
    override fun openAudioStream(uriString: String): InputStream? {
        return try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") File(uri.path ?: return null).inputStream()
            else context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }
    }

    override fun resolveDisplayName(uriString: String): String {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            return File(uri.path ?: return "未知文件名").name.ifBlank { "未知文件名" }
        }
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
        } ?: "未知文件名"
    }

    override fun resolveMimeType(uriString: String): String? =
        context.contentResolver.getType(Uri.parse(uriString))

    override fun canRead(uriString: String): Boolean = try {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return false)
            file.isFile && file.canRead() && file.inputStream().use { it.read() != -1 }
        } else {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.read() != -1
            } ?: false
        }
    } catch (_: Exception) {
        false
    }

    override fun containsAudioTrack(uriString: String): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = Uri.parse(uriString)
            if (uri.scheme == "file") {
                retriever.setDataSource(uri.path ?: return false)
            } else {
                retriever.setDataSource(context, uri)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        } catch (_: Exception) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun isAppPrivateFile(uriString: String): Boolean {
        val uri = Uri.parse(uriString)
        if (uri.scheme != "file") return false
        val path = uri.path ?: return false
        return try {
            val privateRoot = context.filesDir.canonicalFile
            val file = File(path).canonicalFile
            file == privateRoot || file.path.startsWith(privateRoot.path + File.separator)
        } catch (_: Exception) {
            false
        }
    }

    override fun resolveDurationMs(uriString: String): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, Uri.parse(uriString))
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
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
